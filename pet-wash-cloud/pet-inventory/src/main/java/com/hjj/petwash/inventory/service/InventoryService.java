package com.hjj.petwash.inventory.service;

import com.hjj.petwash.inventory.mapper.StockMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 库存业务层。
 *
 * 把 @Transactional 从 Controller 挪到这里。
 * 把「单行库存」改成「分桶库存」，解决 Seata 全局锁在热点行上的排队问题。
 *
 * ## 分桶扣减的流程
 *   1. 随机选一个起始桶（ThreadLocalRandom，比 Random 少一次 CAS，高并发更划算）
 *   2. 从该桶开始环形尝试，命中余量足够的桶就扣
 *   3. 全部桶都不够 → 真的没库存
 *
 * 为什么要随机而不是固定从 0 开始：固定起点会让所有请求先抢 bucket 0，
 * 热点只是从「一行」变成「一个桶」，等于没解决。随机起点能把流量摊平。
 *
 * ## 这个方法是 Seata 全局事务的分支
 *   全局提交 → 本地提交
 *   全局回滚 → Seata 依据 undo_log 把对应桶的 quantity 改回去
 */
@Slf4j
@Service
public class InventoryService {

    private final StockMapper stockMapper;

    /**
     * 桶数量，默认 10。改这个值要同步改库里的桶数据，
     * 否则会去尝试不存在的桶（无害，只是多几次无效 UPDATE）。
     */
    @Value("${pet.inventory.bucket-count:10}")
    private int bucketCount;

    public InventoryService(StockMapper stockMapper) {
        this.stockMapper = stockMapper;
    }

    /**
     * 扣减库存。
     *
     * 用带条件的 UPDATE 而不是「先查后改」：影响行数 = 0 即该桶不足，
     * 并发下也不会扣成负数（先查再改有竞态窗口）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> deduct(Long dishId, Integer count) {
        Map<String, Object> result = new LinkedHashMap<>();

        // 对外接口不能信任调用方：order 那边校验过了，但直调 /inventory/deduct 可以绕过。
        // 不拦 count <= 0 会出真事故 —— SQL 是 quantity = quantity - #{count}，
        // 传 -100 就是库存凭空多 100，且 WHERE quantity >= -100 恒成立，一条数据都挡不住。
        if (dishId == null || count == null || count <= 0) {
            log.warn("扣库存参数非法 dishId={} count={}", dishId, count);
            result.put("success", false);
            result.put("code", 400);
            result.put("message", "扣减数量必须大于 0");
            return result;
        }

        // 随机起点 + 环形遍历：请求被摊到不同桶上，全局锁从 1 把变成 N 把
        int start = ThreadLocalRandom.current().nextInt(bucketCount);
        for (int i = 0; i < bucketCount; i++) {
            int bucketNo = (start + i) % bucketCount;
            if (stockMapper.deductBucket(dishId, bucketNo, count) > 0) {
                int remaining = stockMapper.sumQuantity(dishId);
                result.put("success", true);
                result.put("dishId", dishId);
                result.put("deducted", count);
                result.put("bucketNo", bucketNo);
                result.put("remaining", remaining);
                // 成功路径改成 debug：秒杀/高并发下每个成功请求打一条 info，
                // 日志量会和 QPS 线性相关，把真正要看的异常日志挤没了
                if (log.isDebugEnabled()) {
                    log.debug("扣库存成功 dishId={} count={} 命中桶={} 总剩余={}", dishId, count, bucketNo, remaining);
                }
                return result;
            }
        }

        // 所有桶都试过仍然扣不动。这里要区分两种情况，不能一律说「售罄」：
        //   总库存够，但没有哪个单桶装得下 count 件 —— 碎片化
        //   总库存本来就不够 —— 真的没货
        int remaining = stockMapper.sumQuantity(dishId);
        int maxBucket = stockMapper.maxBucketQuantity(dishId);
        // 这里不抛异常，用 success=false 表达：库存不足是「正常的业务结果」，
        // 不是服务故障。若抛异常，Feign 会收到非 2xx 抛 FeignException，
        // order 侧看到的就成了 500「服务内部错误」，语义全错。
        result.put("success", false);
        result.put("code", 409);
        result.put("dishId", dishId);
        result.put("remaining", remaining);
        result.put("maxBucket", maxBucket);

        if (remaining <= 0) {
            result.put("message", "商品已售罄");
            result.put("reason", "SOLD_OUT");
            log.warn("扣库存失败 dishId={} count={} 库存已售罄", dishId, count);
            return result;
        }

        if (maxBucket < count) {
            // 碎片化：总数够但单桶装不下。
            // 给调用方一个明确的可买上限，前端可以直接提示「单次最多买 N 件」，
            // 而不是让用户对着「还有 8 件」的页面反复点下单然后失败。
            result.put("message", String.format(
                    "库存分散在多个仓位，单次最多可购买 %d 件（当前总剩余 %d 件）", maxBucket, remaining));
            result.put("reason", "FRAGMENTED");
            log.warn("扣库存失败，库存碎片化 dishId={} count={} 总剩余={} 单桶最大={}",
                    dishId, count, remaining, maxBucket);
            return result;
        }

        result.put("message", String.format("库存不足，剩余 %d 件", remaining));
        result.put("reason", "INSUFFICIENT");
        log.warn("扣库存失败 dishId={} count={} 总剩余={}（已试过全部 {} 个桶）",
                dishId, count, remaining, bucketCount);
        return result;
    }

    /** 查询当前库存（所有桶之和），用于验证扣减 / 回滚是否真的生效 */
    public Map<String, Object> query(Long dishId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dishId", dishId);
        result.put("remaining", stockMapper.sumQuantity(dishId));
        return result;
    }

    /**
     * 批量查库存（管理端列表页用）。
     *
     * 列表页要显示每一行的库存，如果逐行调 /query，10 个项目就是 10 个请求。
     * 这里一次返回整页的库存，列表渲染不用等 N 次往返。
     *
     * @param dishIds 逗号分隔，如 "1,2,3"
     */
    public Map<String, Object> queryBatch(String dishIds) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> stocks = new LinkedHashMap<>();

        if (dishIds == null || dishIds.trim().isEmpty()) {
            result.put("success", true);
            result.put("stocks", stocks);
            return result;
        }

        String[] ids = dishIds.split(",");
        for (String raw : ids) {
            String t = raw.trim();
            if (t.isEmpty()) {
                continue;
            }
            try {
                long id = Long.parseLong(t);
                stocks.put(String.valueOf(id), stockMapper.sumQuantity(id));
            } catch (NumberFormatException e) {
                // 一个 id 格式不对不该让整页都失败，跳过即可
                log.warn("批量查库存跳过非法 id: {}", t);
            }
        }

        result.put("success", true);
        result.put("stocks", stocks);
        return result;
    }

    /**
     * 补货（管理端用）。
     *
     * 把 count 件均分到已有的各个桶。
     *
     * ## 和 restore 的区别
     *   restore：业务回滚专用（关单、退款），钱已经付过了，必须精确还回去，
     *           数量必须和当初扣的一致，不能多也不能少。
     *   replenish：运营动作，上架新批次或者卖完了再补，
     *           数量是管理员随便填的，甚至可以在商品没下架时就调。
     *
     * 两者混用会导致库存对不上账，所以接口分开，不做成一个带模式开关的。
     */
    public Map<String, Object> replenish(Long dishId, Integer count) {
        Map<String, Object> result = new LinkedHashMap<>();

        if (dishId == null || count == null || count <= 0) {
            result.put("success", false);
            result.put("code", 400);
            result.put("message", "补货数量必须大于 0");
            return result;
        }

        int buckets = stockMapper.bucketCount(dishId);
        if (buckets <= 0) {
            result.put("success", false);
            result.put("code", 404);
            result.put("message", "该服务项目还没有库存记录，无法补货");
            return result;
        }

        // 上限保护：一次补太多多半是手滑，不该让它真的执行
        if (count > 100000) {
            result.put("success", false);
            result.put("code", 400);
            result.put("message", "单次补货不能超过 10 万件");
            return result;
        }

        int before = stockMapper.sumQuantity(dishId);

        // 均分：前 (count % buckets) 个桶各多 1 件，剩下的均分
        stockMapper.replenishSmallRemainder(dishId, count, buckets);
        stockMapper.replenishMainPart(dishId, count, buckets);

        int after = stockMapper.sumQuantity(dishId);
        log.info("【补货】dishId={} 补货 {} 件 库存 {} -> {} （{} 个桶）",
                dishId, count, before, after, buckets);

        result.put("success", true);
        result.put("dishId", dishId);
        result.put("replenished", count);
        result.put("remaining", after);
        result.put("buckets", buckets);
        return result;
    }

    /**
     * 恢复库存（关单退款场景）。
     *
     * 这是「扣减」的逆操作，两者必须对称：
     *   deduct  用 `quantity >= count` 保证不扣成负数
     *   restore 直接把数量加回去
     *
     * 注意：这个方法本身**不幂等**，同一单恢复两次库存就多两次。
     * 幂等由调用方保证 —— 订单那边用状态机 `WHERE status = 1` 挡住了重复关单，
     * 只有真正改成功的那一次才会走到这里。
     *
     * 这里的 @Transactional 让它能作为 Seata 分支参与全局事务，
     * 关单失败时库存能跟着回滚。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> restore(Long dishId, Integer count) {
        Map<String, Object> result = new LinkedHashMap<>();

        if (dishId == null || count == null || count <= 0) {
            log.warn("恢复库存参数非法 dishId={} count={}", dishId, count);
            result.put("success", false);
            result.put("code", 400);
            result.put("message", "恢复数量必须大于 0");
            return result;
        }

        Integer bucketNo = stockMapper.selectRestoreBucket(dishId);
        if (bucketNo == null) {
            // 商品在 stock_bucket 里没有任何桶，说明 dishId 不存在
            log.warn("恢复库存失败，商品不存在 dishId={}", dishId);
            result.put("success", false);
            result.put("code", 404);
            result.put("message", "商品不存在");
            return result;
        }
        int affected = stockMapper.restoreBucket(dishId, bucketNo, count);
        if (affected == 0) {
            log.warn("恢复库存失败，库存桶已不存在 dishId={} bucketNo={}", dishId, bucketNo);
            result.put("success", false);
            result.put("code", 404);
            result.put("message", "商品库存记录不存在");
            return result;
        }

        int remaining = stockMapper.sumQuantity(dishId);
        result.put("success", true);
        result.put("dishId", dishId);
        result.put("restored", count);
        result.put("remaining", remaining);
        log.info("恢复库存成功 dishId={} count={} 总剩余={}", dishId, count, remaining);
        return result;
    }
}
