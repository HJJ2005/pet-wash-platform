package com.hjj.petwash.seckill.service;

import com.hjj.petwash.seckill.entity.Coupon;
import com.hjj.petwash.seckill.entity.ReconcileDiff;
import com.hjj.petwash.seckill.mapper.CouponMapper;
import com.hjj.petwash.seckill.mapper.ReconcileDiffMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.time.LocalDate;
import java.util.Set;

/**
 * 券库存对账。
 *
 * <h3>为什么需要它</h3>
 * 秒杀链路是：Redis 扣减 → 发 MQ → 消费端落库。
 * 中间任何一环断掉（MQ 丢消息、消费异常、服务挂了），都会出现
 * 「Redis 扣了，但数据库没发券」—— 库存虚少、用户没拿到券。
 * 实时链路只能「尽力保证」，对账是最后一道网：事后再比一次，把漏的补上。
 *
 * <h3>对账口径</h3>
 * 理论剩余 = 券总库存 - 数据库已发券数
 * 实际剩余 = Redis 里的库存
 * 差异 = 实际 - 理论（正数 = Redis 多，负数 = Redis 少）
 *
 * <h3>处理策略</h3>
 * 只记录差异并告警，不自动增加 Redis 余量。
 * 数据库未发券也可能是 MQ 消息仍在排队，不能把它直接认定为丢失并补库存。
 *
 * <h3>为什么扫 Redis key 而不是扫 coupon 表</h3>
 * 只有「预热过」的券才有 Redis 库存，也只有它们需要核对。
 * 扫 Redis key 天然只覆盖这批券，不用把整张 coupon 表捞出来过滤。
 * （生产环境券的 key 数量很少，keys 命令可以接受；如果 key 很多应改用 scan。）
 */
@Slf4j
@Service
public class ReconcileService {

    private static final String STOCK_PREFIX = "seckill:stock:";

    @Resource
    private CouponMapper couponMapper;
    @Resource
    private ReconcileDiffMapper reconcileDiffMapper;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    public void reconcileCouponStock() {
        Set<String> keys = stringRedisTemplate.keys(STOCK_PREFIX + "*");
        if (keys == null || keys.isEmpty()) {
            log.info("【对账】没有预热中的券，跳过");
            return;
        }

        int checked = 0, manual = 0;

        for (String key : keys) {
            Long couponId;
            try {
                couponId = Long.parseLong(key.substring(STOCK_PREFIX.length()));
            } catch (NumberFormatException e) {
                continue;
            }

            Coupon coupon = couponMapper.selectById(couponId);
            if (coupon == null || coupon.getTotalStock() == null) {
                continue;
            }

            String cached = stringRedisTemplate.opsForValue().get(key);
            if (cached == null) {
                continue;
            }

            int sold = couponMapper.countSold(couponId);
            int theory = coupon.getTotalStock() - sold;
            int actual = Integer.parseInt(cached);
            checked++;

            if (theory == actual) {
                continue;
            }

            int diff = actual - theory;
            ReconcileDiff record = new ReconcileDiff();
            record.setBizType("COUPON_STOCK");
            record.setBizKey(String.valueOf(couponId));
            record.setExpectValue(theory);
            record.setActualValue(actual);
            record.setDiff(diff);
            record.setBizDate(LocalDate.now());

            record.setStatus(2);
            record.setRemark("可能含 MQ 在途发券；先核查消息与用户券，禁止自动补库存");
            manual++;
            log.error("【对账】couponId={} theory={} actual={}，需核查在途消息，未修改库存",
                    couponId, theory, actual);

            try {
                reconcileDiffMapper.insert(record);
            } catch (DuplicateKeyException e) {
                // 唯一索引挡住：今天已经记过这笔了（任务重跑或重复触发）
                log.info("【对账】couponId={} 今日已记录，跳过", couponId);
            }
        }

        log.info("【对账完成】检查 {} 张券，转人工 {}，未自动修改库存", checked, manual);
    }
}
