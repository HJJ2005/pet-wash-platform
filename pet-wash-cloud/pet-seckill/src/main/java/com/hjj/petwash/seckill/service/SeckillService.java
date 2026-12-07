package com.hjj.petwash.seckill.service;

import com.hjj.petwash.seckill.dto.CouponForm;
import com.hjj.petwash.seckill.dto.SeckillOrderMessage;
import com.hjj.petwash.seckill.entity.Coupon;
import com.hjj.petwash.seckill.entity.UserCoupon;
import com.hjj.petwash.seckill.exception.SeckillException;
import com.hjj.petwash.seckill.mapper.CouponMapper;
import com.hjj.petwash.seckill.mapper.MqConsumeLogMapper;
import com.hjj.petwash.seckill.mapper.UserCouponMapper;
import com.hjj.petwash.seckill.mq.SeckillOrderProducer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 秒杀核心业务。
 *
 * 抢购链路一共六道闸门，成本从低到高：
 *
 *   ① 用户级频控（Redis INCR）        —— 挡脚本刷，一次内网往返
 *   ② 活动状态 + ③ 时间窗口
 *   ④ 库存是否预热
 *   ⑤ 一人一单
 *   ⑥ 原子扣减
 *   ── ②③④⑤⑥ 全部在同一个 Lua 脚本里，只花一次 Redis 往返 ──
 *
 * 全程不碰数据库：
 *   券信息、库存、购买记录都在 Redis。数据库只在 MQ 消费端被写，
 *   所以瞬时几千 QPS 打到这个接口，MySQL 一点压力都没有。
 */
@Slf4j
@Service
public class SeckillService {

    private static final String STOCK_PREFIX = "seckill:stock:";
    private static final String USER_SET_PREFIX = "seckill:order:";
    private static final String INFO_PREFIX = "seckill:coupon:";
    private static final String RATE_PREFIX = "seckill:rate:";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** Bean 名要和 RedisConfig 里注册的一致 */
    @Resource(name = "seckillScript")
    private DefaultRedisScript<Long> seckillScript;

    @Resource
    private CouponMapper couponMapper;

    @Resource
    private UserCouponMapper userCouponMapper;

    @Resource
    private MqConsumeLogMapper consumeLogMapper;

    @Resource
    private SeckillOrderProducer producer;

    /** 单用户每秒最多几次，0 表示不限 */
    @Value("${pet.seckill.user-qps-limit:5}")
    private int userQpsLimit;

    // ==========================================================
    // 预热
    // ==========================================================

    /**
     * 把券信息 + 剩余库存加载进 Redis。
     *
     * 剩余库存算的是 `总库存 - 已售出`，而不是直接用总库存。
     * 原因：Redis 可能重启丢数据，重新预热时如果直接写 totalStock，
     * 已经发出去的 30 张券就被"复活"了，最终会超发。
     *
     * 注意：这个方法不能清空 seckill:order:{id} 这个用户集合，
     * 因为用户券记录还在库里，清了会让老用户能重复抢。
     */
    public Map<String, Object> preheat(Long couponId) {
        Coupon coupon = couponMapper.selectById(couponId);
        if (coupon == null) {
            throw new SeckillException(404, "优惠券不存在: " + couponId);
        }

        int sold = couponMapper.countSold(couponId);
        int remaining = Math.max(coupon.getTotalStock() - sold, 0);

        Map<String, String> info = new HashMap<>();
        info.put("startTime", String.valueOf(toMillis(coupon.getStartTime())));
        info.put("endTime", String.valueOf(toMillis(coupon.getEndTime())));
        info.put("status", String.valueOf(coupon.getStatus()));
        info.put("title", coupon.getTitle());
        info.put("discountAmount", coupon.getDiscountAmount().toPlainString());
        info.put("threshold", coupon.getThreshold().toPlainString());
        info.put("price", coupon.getPrice() == null ? "0" : coupon.getPrice().toPlainString());
        stringRedisTemplate.opsForHash().putAll(INFO_PREFIX + couponId, info);

        // 已预热的余量可能含尚未落库的 MQ 预留，重复预热不能按已落库数量覆盖它。
        stringRedisTemplate.opsForValue().setIfAbsent(STOCK_PREFIX + couponId, String.valueOf(remaining));
        String currentStock = stringRedisTemplate.opsForValue().get(STOCK_PREFIX + couponId);
        remaining = currentStock == null ? 0 : Integer.parseInt(currentStock);

        log.info("【预热完成】couponId={} 总库存={} 已售={} Redis余量={} 窗口={} ~ {}",
                couponId, coupon.getTotalStock(), sold, remaining,
                coupon.getStartTime(), coupon.getEndTime());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("couponId", couponId);
        result.put("totalStock", coupon.getTotalStock());
        result.put("sold", sold);
        result.put("redisStock", remaining);
        result.put("startTime", coupon.getStartTime().toString());
        result.put("endTime", coupon.getEndTime().toString());
        return result;
    }

    // ==========================================================
    // 抢购
    // ==========================================================

    public Map<String, Object> seckill(Long userId, Long couponId) {
        if (userId == null || userId <= 0) {
            throw new SeckillException(400, "userId 非法");
        }
        if (couponId == null || couponId <= 0) {
            throw new SeckillException(400, "couponId 非法");
        }

        // ① 用户级频控：挡住脚本刷和连点
        checkUserRate(userId);

        // ②~⑥ 一次 Lua 完成：活动状态、时间窗口、库存、一人一单、扣减
        List<String> keys = Arrays.asList(
                STOCK_PREFIX + couponId,
                USER_SET_PREFIX + couponId,
                INFO_PREFIX + couponId);

        Long result = stringRedisTemplate.execute(
                seckillScript,
                keys,
                String.valueOf(userId),
                String.valueOf(System.currentTimeMillis()));

        int code = result == null ? -2 : result.intValue();
        if (code != 1) {
            throw translate(code);
        }

        // ⑥ 扣减成功 -> 生成券码 -> 异步发 MQ
        //    此刻库存已经扣了，但券还没落库，用户看到的是「排队中」
        String couponNo = generateCouponNo(couponId, userId);

        SeckillOrderMessage message = new SeckillOrderMessage();
        message.setUserId(userId);
        message.setCouponId(couponId);
        message.setCouponNo(couponNo);
        message.setSeckillTime(System.currentTimeMillis());
        producer.sendGrantMessage(message);

        log.info("【抢购成功】userId={} couponId={} couponNo={}", userId, couponId, couponNo);

        // 券不是白送的：抢到只是拿到购买资格，要付款后才真正可用。
        // 价格从库里查（抢购成功的请求数很少，这点开销可以接受，
        // 而且比读 Redis 更不容易拿到过期的活动配置）。
        BigDecimal price = BigDecimal.ZERO;
        Coupon coupon = couponMapper.selectById(couponId);
        if (coupon != null && coupon.getPrice() != null) {
            price = coupon.getPrice();
        }
        boolean needPay = price.compareTo(BigDecimal.ZERO) > 0;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("couponNo", couponNo);
        body.put("status", "QUEUED");
        body.put("price", price);
        body.put("needPay", needPay);
        body.put("message", needPay
                ? "抢购成功，请支付 " + price.toPlainString() + " 元后券才会到账"
                : "抢购成功，优惠券正在发放，稍后可查询");
        return body;
    }

    // ==========================================================
    // 查询
    // ==========================================================

    /** Redis 里的实时余量（压测时用来看是否真的扣到 0，且没有负数） */
    public Map<String, Object> stock(Long couponId) {
        String value = stringRedisTemplate.opsForValue().get(STOCK_PREFIX + couponId);
        Long userCount = stringRedisTemplate.opsForSet().size(USER_SET_PREFIX + couponId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("couponId", couponId);
        result.put("redisStock", value == null ? null : Integer.parseInt(value));
        result.put("claimedUsers", userCount);
        return result;
    }

    /**
     * 我抢到的券。
     *
     * 起返回券的完整信息（券名、减免、门槛、有效期、核销状态），
     * 个人中心的「我的优惠券」直接用这个接口。
     * 旧的 count / coupons 字段保留，避免已经有调用方的地方挂掉。
     */
    public Map<String, Object> myCoupons(Long userId) {
        List<Map<String, Object>> list = userCouponMapper.selectDetailByUserId(userId);

        int available = 0;
        int used = 0;
        int expired = 0;
        int pending = 0;
        for (Map<String, Object> item : list) {
            String state = String.valueOf(item.get("state"));
            if ("AVAILABLE".equals(state)) {
                available++;
            } else if ("USED".equals(state)) {
                used++;
            } else if ("PENDING".equals(state)) {
                pending++;
            } else {
                expired++;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", userId);
        result.put("count", list.size());
        result.put("availableCount", available);
        result.put("usedCount", used);
        result.put("expiredCount", expired);
        result.put("pendingCount", pending);
        result.put("coupons", list);
        return result;
    }

    // ==========================================================
    // 下单抵扣：券的查询 / 核销 / 回滚
    //
    // 调用方是 order 服务（Feign），不经过网关。
    // ==========================================================

    /** 该用户在当前订单金额下可用的券 */
    public List<Map<String, Object>> availableUserCoupons(Long userId, BigDecimal amount) {
        if (userId == null || userId <= 0) {
            throw new SeckillException(400, "userId 非法");
        }
        return userCouponMapper.selectAvailable(userId, amount == null ? BigDecimal.ZERO : amount);
    }

    /**
     * 支付购券款（模拟支付）。
     *
     * 券是花钱买的：抢券只是拿到购买资格，付款后 pay_status 才变 1，
     * 之后才能用于下单抵扣。免费券（price=0）落库时就已标记支付，这里直接返回。
     *
     * 用券码而不是 id 做入参：抢券走异步落库，接口返回时 user_coupon 的行
     * 可能还不存在，前端手上只有 couponNo。
     */
    public Map<String, Object> payUserCoupon(String couponNo, Long userId) {
        if (couponNo == null || couponNo.trim().isEmpty()) {
            throw new SeckillException(400, "couponNo 不能为空");
        }

        Map<String, Object> uc = userCouponMapper.selectByCouponNo(couponNo);
        if (uc == null) {
            // 425 Too Early：消息还没被消费，券还没落库
            throw new SeckillException(425, "券还在发放中，请稍等 1~2 秒再试");
        }
        if (userId != null && toInt(uc.get("userId")) != userId.intValue()) {
            throw new SeckillException(403, "这张券不属于当前用户");
        }

        Long id = uc.get("id") instanceof Number ? ((Number) uc.get("id")).longValue() : null;
        if (id == null) {
            throw new SeckillException(500, "券数据异常，缺少 id");
        }

        if (toInt(uc.get("payStatus")) == 1) {
            return buildCouponPayResult(uc, "已支付，无需重复支付");
        }

        BigDecimal price = toDecimal(uc.get("price"));
        // 免费券：抢到即生效，不用走支付
        if (price.compareTo(BigDecimal.ZERO) <= 0) {
            userCouponMapper.markPaid(id);
            log.info("【免费券自动生效】couponNo={}", couponNo);
            return buildCouponPayResult(userCouponMapper.selectByCouponNo(couponNo), "免费券，已自动生效");
        }

        int updated = userCouponMapper.markPaid(id);
        Map<String, Object> latest = userCouponMapper.selectByCouponNo(couponNo);
        log.info("【购券支付成功】couponNo={} userId={} 金额={} 影响行数={}",
                couponNo, userId, price, updated);

        return buildCouponPayResult(latest, updated > 0 ? "支付成功" : "已支付，无需重复支付");
    }

    private Map<String, Object> buildCouponPayResult(Map<String, Object> uc, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (uc == null) {
            result.put("message", message);
            return result;
        }
        result.put("couponNo", uc.get("couponNo"));
        result.put("userCouponId", uc.get("id"));
        result.put("title", uc.get("title"));
        result.put("price", uc.get("price"));
        result.put("payStatus", uc.get("payStatus"));
        result.put("payTime", uc.get("payTime"));
        result.put("message", message);
        return result;
    }

    /**
     * 核销一张券，返回抵扣金额。
     *
     * 幂等约定：同一张券 + 同一个订单号重复调用视为成功。
     * 否则 order 侧网络重试时，第二次会撞上「已被使用」，
     * 明明是自己刚核销的，却被判成冲突。
     */
    public Map<String, Object> useUserCoupon(Long userCouponId, Long userId, String orderNo,
                                             BigDecimal orderAmount) {
        if (userCouponId == null || userCouponId <= 0) {
            throw new SeckillException(400, "userCouponId 非法");
        }
        if (orderNo == null || orderNo.trim().isEmpty()) {
            throw new SeckillException(400, "orderNo 不能为空");
        }

        Map<String, Object> info = userCouponMapper.selectDetailById(userCouponId);
        if (info == null) {
            throw new SeckillException(404, "优惠券不存在: " + userCouponId);
        }
        // 归属校验：不校验的话，任何人拿别人的 userCouponId 就能把别人的券用掉
        if (userId != null && toInt(info.get("userId")) != userId.intValue()) {
            throw new SeckillException(403, "这张券不属于当前用户");
        }
        if (toInt(info.get("couponStatus")) != 1) {
            throw new SeckillException(403, "该优惠券活动已下架");
        }
        // 券是花钱买的：没付款的券不能用
        if (toInt(info.get("payStatus")) != 1) {
            throw new SeckillException(402, "该券尚未支付，付款后才能使用");
        }

        Object endTime = info.get("endTime");
        if (endTime instanceof LocalDateTime && ((LocalDateTime) endTime).isBefore(LocalDateTime.now())) {
            throw new SeckillException(409, "该优惠券已过期");
        }

        BigDecimal threshold = toDecimal(info.get("threshold"));
        BigDecimal discount = toDecimal(info.get("discountAmount"));
        BigDecimal amount = orderAmount == null ? BigDecimal.ZERO : orderAmount;

        if (amount.compareTo(threshold) < 0) {
            throw new SeckillException(409,
                    "订单金额未满 " + threshold.stripTrailingZeros().toPlainString() + " 元，不能使用该券");
        }

        int updated = userCouponMapper.markUsed(userCouponId, orderNo);
        if (updated == 0) {
            Map<String, Object> now = userCouponMapper.selectDetailById(userCouponId);
            boolean sameOrder = now != null
                    && toInt(now.get("status")) == 2
                    && orderNo.equals(String.valueOf(now.get("orderNo")));
            if (!sameOrder) {
                throw new SeckillException(409, "该优惠券已被使用");
            }
        }

        // 抵扣金额不能超过订单金额，否则会出现负数订单
        if (discount.compareTo(amount) > 0) {
            discount = amount;
        }

        log.info("【券核销】userCouponId={} orderNo={} 抵扣={}", userCouponId, orderNo, discount);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userCouponId", userCouponId);
        result.put("couponId", info.get("couponId"));
        result.put("title", info.get("title"));
        result.put("discountAmount", discount);
        result.put("used", true);
        return result;
    }

    /**
     * 撤销核销（下单后续步骤失败时补偿）。
     *
     * 只撤销 order_no 匹配的那一条，不会误放别人已经付过款的券。
     */
    public Map<String, Object> releaseUserCoupon(Long userCouponId, String orderNo) {
        int n = userCouponMapper.release(userCouponId, orderNo);
        log.info("【券回滚】userCouponId={} orderNo={} 影响行数={}", userCouponId, orderNo, n);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userCouponId", userCouponId);
        result.put("released", n > 0);
        return result;
    }

    private int toInt(Object value) {
        return value == null ? 0 : Integer.parseInt(String.valueOf(value));
    }

    private BigDecimal toDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        return value instanceof BigDecimal ? (BigDecimal) value : new BigDecimal(String.valueOf(value));
    }

    /** 活动详情（券定义 + Redis 余量，给前端展示用） */
    public Map<String, Object> detail(Long couponId) {
        Coupon coupon = couponMapper.selectById(couponId);
        if (coupon == null) {
            throw new SeckillException(404, "优惠券不存在: " + couponId);
        }
        String stock = stringRedisTemplate.opsForValue().get(STOCK_PREFIX + couponId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("couponId", coupon.getId());
        result.put("title", coupon.getTitle());
        result.put("discountAmount", coupon.getDiscountAmount());
        result.put("threshold", coupon.getThreshold());
        result.put("totalStock", coupon.getTotalStock());
        result.put("redisStock", stock == null ? -1 : Integer.parseInt(stock));
        result.put("startTime", coupon.getStartTime().toString());
        result.put("endTime", coupon.getEndTime().toString());
        result.put("status", coupon.getStatus());
        return result;
    }

    /**
     * C 端秒杀列表：所有上架券 + 实时库存 + 抢购进度。
     *
     * 返回里带 phase（UPCOMING/ONGOING/ENDED）、startsIn/endsIn（相对秒数），
     * 前端据此做倒计时和按钮状态。库存取 Redis（抢购的真实来源），
     * 没预热时回落到 totalStock - 已发放条数。
     */
    public List<Map<String, Object>> saleCoupons() {
        List<Map<String, Object>> rows = couponMapper.selectOnShelf();
        List<Map<String, Object>> result = new ArrayList<>(rows.size());

        for (Map<String, Object> row : rows) {
            Long couponId = row.get("id") instanceof Number
                    ? ((Number) row.get("id")).longValue() : null;
            if (couponId == null) {
                continue;
            }
            int totalStock = row.get("totalStock") instanceof Number
                    ? ((Number) row.get("totalStock")).intValue() : 0;

            String stock = stringRedisTemplate.opsForValue().get(STOCK_PREFIX + couponId);
            boolean preheated = stock != null;
            int remaining = preheated
                    ? Integer.parseInt(stock)
                    : Math.max(0, totalStock - couponMapper.countSold(couponId));

            Long claimed = stringRedisTemplate.opsForSet().size(USER_SET_PREFIX + couponId);
            int sold = Math.max(0, totalStock - remaining);
            int percent = totalStock <= 0 ? 100 : (int) Math.round(sold * 100.0 / totalStock);

            Map<String, Object> item = new LinkedHashMap<>(row);
            item.put("remaining", remaining);
            item.put("soldCount", sold);
            item.put("soldPercent", Math.min(100, percent));
            item.put("preheated", preheated);
            item.put("claimedUsers", claimed == null ? 0L : claimed);
            result.add(item);
        }
        return result;
    }

    /**
     * C 端：当前可领取的券列表（公开接口，未登录也能看）。
     *
     * 与 pageCoupons（管理端）的区别：
     *   1. 只返回上架且在有效期内的券
     *   2. 附带实时余量，用户端要展示「还剩几张」
     *   3. 不需要 token
     *
     * 余量取值顺序：Redis 优先（它才是抢购的真实来源），
     * 没预热时回落到 totalStock - 已发放条数，避免显示成「售罄」。
     */
    public List<Map<String, Object>> activeCoupons() {
        List<Coupon> coupons = couponMapper.selectActive(LocalDateTime.now());
        List<Map<String, Object>> result = new ArrayList<>(coupons.size());

        for (Coupon coupon : coupons) {
            String stock = stringRedisTemplate.opsForValue().get(STOCK_PREFIX + coupon.getId());

            int remaining;
            boolean preheated = stock != null;
            if (preheated) {
                remaining = Integer.parseInt(stock);
            } else {
                int sold = couponMapper.countSold(coupon.getId());
                remaining = Math.max(0, coupon.getTotalStock() - sold);
            }

            Long claimed = stringRedisTemplate.opsForSet().size(USER_SET_PREFIX + coupon.getId());

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", coupon.getId());
            item.put("title", coupon.getTitle());
            item.put("discountAmount", coupon.getDiscountAmount());
            item.put("threshold", coupon.getThreshold());
            item.put("price", coupon.getPrice() == null ? BigDecimal.ZERO : coupon.getPrice());
            item.put("totalStock", coupon.getTotalStock());
            item.put("remaining", remaining);
            item.put("preheated", preheated);
            item.put("claimedUsers", claimed == null ? 0L : claimed);
            item.put("startTime", coupon.getStartTime().toString());
            item.put("endTime", coupon.getEndTime().toString());
            result.add(item);
        }
        return result;
    }

    // ==========================================================
    // 本地压测重置（仅 dev 打开开关时可用）
    // ==========================================================

    /**
     * 把一张券恢复成「未开抢」状态：清券记录、清幂等日志、清 Redis，再重新预热。
     *
     * 这是**学习场景专用**的危险接口：
     * 生产环境券是用户资产，删记录等于没收资产，绝不能暴露。
     * 所以加了 pet.seckill.reset-enabled 开关，默认 false。
     *
     * 另外这里用了 keys 命令扫 seckill:rate:*，生产同样禁用
     * （keys 会阻塞 Redis，应改用 scan）。
     */
    public Map<String, Object> reset(Long couponId) {
        int coupons = userCouponMapper.deleteByCoupon(couponId);
        int logs = consumeLogMapper.deleteByCoupon(couponId);

        stringRedisTemplate.delete(Arrays.asList(
                STOCK_PREFIX + couponId,
                USER_SET_PREFIX + couponId,
                INFO_PREFIX + couponId));

        Set<String> rateKeys = stringRedisTemplate.keys(RATE_PREFIX + "*");
        if (rateKeys != null && !rateKeys.isEmpty()) {
            stringRedisTemplate.delete(rateKeys);
        }

        log.warn("【压测重置】couponId={} 删除券记录 {} 条、幂等记录 {} 条，Redis 已清空",
                couponId, coupons, logs);

        Map<String, Object> result = new LinkedHashMap<>(preheat(couponId));
        result.put("deletedCoupons", coupons);
        result.put("deletedLogs", logs);
        return result;
    }

    // ==========================================================
    // 内部方法
    // ==========================================================

    /**
     * 用户级频控：同一用户每秒最多 userQpsLimit 次。
     *
     * 用 INCR + EXPIRE 而不是滑动窗口，因为它只需要一次往返、内存占用极低。
     * 已知瑕疵：INCR 和 EXPIRE 不是原子的，极端情况下（INCR 后进程崩溃）
     * key 会没有过期时间。影响很小（下一秒计数会被继续累加，误伤该用户），
     * 真要严谨可以也写成 Lua。
     */
    private void checkUserRate(Long userId) {
        if (userQpsLimit <= 0) {
            return;
        }
        String key = RATE_PREFIX + userId;
        Long count = stringRedisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L) {
            stringRedisTemplate.expire(key, 1, TimeUnit.SECONDS);
        }
        if (count != null && count > userQpsLimit) {
            throw new SeckillException(429, "请求过于频繁，每秒最多 " + userQpsLimit + " 次");
        }
    }

    /** 把 Lua 的返回码翻译成带语义的异常 */
    private SeckillException translate(int code) {
        switch (code) {
            case 0:
                return new SeckillException(409, "已售罄，下次早点来");
            case -1:
                return new SeckillException(409, "每人限抢一张，你已经抢过了");
            case -2:
                return new SeckillException(503, "活动不存在或尚未开始（未预热）");
            case -3:
                return new SeckillException(403, "活动已下架");
            case -4:
                return new SeckillException(403, "活动尚未开始");
            case -5:
                return new SeckillException(403, "活动已结束");
            default:
                return new SeckillException(500, "秒杀失败，未知返回码: " + code);
        }
    }

    /**
     * 券码：SE + 券ID + 用户ID + 时间戳 + 4 位随机数。
     *
     * 加随机数是为了防止「同一用户在同一毫秒内重复抢」产生相同券码
     * （虽然一人一单已经挡住了，但券码唯一索引 uk_coupon_no 不能被轻易撞到）。
     */
    private String generateCouponNo(Long couponId, Long userId) {
        return "SE" + couponId + "-" + userId + "-" + System.currentTimeMillis()
                + "-" + ThreadLocalRandom.current().nextInt(1000, 10000);
    }

    private long toMillis(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    // ==================================================================
    // 管理端：优惠券配置的增删改查
    // ==================================================================

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 分页查询券配置（管理端列表） */
    public Map<String, Object> pageCoupons(String keyword, Integer page, Integer size) {
        int p = (page == null || page < 1) ? 1 : page;
        int s = (size == null || size < 1 || size > 100) ? 10 : size;
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;

        long total = couponMapper.countByKeyword(kw);
        List<Coupon> rows = couponMapper.selectPage(kw, (p - 1) * s, s);

        List<Map<String, Object>> records = new ArrayList<>(rows.size());
        for (Coupon c : rows) {
            records.add(couponToMap(c));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", p);
        result.put("size", s);
        result.put("records", records);
        return result;
    }

    /**
     * 新增券并立即预热。
     *
     * 为什么创建后就预热：没有预热的话 Redis 里没有库存键，
     * Lua 会返回 -2（未预热），用户点抢券直接 503。
     * 管理端建完券就应该能立刻被抢，不需要再手动点一次「预热」。
     */
    public Map<String, Object> createCoupon(CouponForm form) {
        validateCoupon(form, true);

        Coupon coupon = new Coupon();
        coupon.setTitle(form.getTitle().trim());
        coupon.setDiscountAmount(form.getDiscountAmount());
        coupon.setThreshold(form.getThreshold());
        coupon.setPrice(form.getPrice() == null ? BigDecimal.ZERO : form.getPrice());
        coupon.setTotalStock(form.getTotalStock());
        coupon.setStartTime(parseTime(form.getStartTime(), "开始时间"));
        coupon.setEndTime(parseTime(form.getEndTime(), "结束时间"));
        coupon.setStatus(form.getStatus() == null ? 1 : form.getStatus());

        if (!coupon.getEndTime().isAfter(coupon.getStartTime())) {
            throw new SeckillException(400, "结束时间必须晚于开始时间");
        }

        couponMapper.insert(coupon);
        log.info("【新增优惠券】id={} title={} totalStock={}",
                coupon.getId(), coupon.getTitle(), coupon.getTotalStock());

        Map<String, Object> result = new LinkedHashMap<>(couponToMap(coupon));
        result.put("preheat", preheat(coupon.getId()));
        return result;
    }

    /**
     * 修改券配置并重新预热。
     *
     * 注意改总库存的语义：剩余量 = 新总库存 - 已售数量，
     * 已售数量从 user_coupon 实时统计，所以调小总库存不会把已发的券算错。
     */
    public Map<String, Object> updateCoupon(Long id, CouponForm form) {
        Coupon exists = couponMapper.selectById(id);
        if (exists == null) {
            throw new SeckillException(404, "优惠券不存在: " + id);
        }
        validateCoupon(form, false);

        Coupon patch = new Coupon();
        patch.setId(id);
        patch.setTitle(StringUtils.hasText(form.getTitle()) ? form.getTitle().trim() : null);
        patch.setDiscountAmount(form.getDiscountAmount());
        patch.setThreshold(form.getThreshold());
        patch.setPrice(form.getPrice());
        patch.setTotalStock(form.getTotalStock());
        patch.setStatus(form.getStatus());
        if (StringUtils.hasText(form.getStartTime())) {
            patch.setStartTime(parseTime(form.getStartTime(), "开始时间"));
        }
        if (StringUtils.hasText(form.getEndTime())) {
            patch.setEndTime(parseTime(form.getEndTime(), "结束时间"));
        }

        boolean nothing = patch.getTitle() == null && patch.getDiscountAmount() == null
                && patch.getThreshold() == null && patch.getPrice() == null
                && patch.getTotalStock() == null
                && patch.getStatus() == null && patch.getStartTime() == null
                && patch.getEndTime() == null;
        if (nothing) {
            throw new SeckillException(400, "没有需要修改的字段");
        }

        couponMapper.update(patch);

        // 时间窗口 / 库存可能变了，必须重新预热，否则 Redis 里还是旧的
        Map<String, Object> result = new LinkedHashMap<>(couponToMap(couponMapper.selectById(id)));
        result.put("preheat", preheat(id));
        log.info("【修改优惠券】id={}", id);
        return result;
    }

    /**
     * 删除券配置。
     *
     * 已经发出去的券（user_coupon）不会被删 —— 那是用户的资产。
     * 但只要有领取记录就不允许删活动，否则后台会出现「券还在、活动没了」的孤儿数据，
     * 这种情况应该用「下架」（status=0）。
     */
    public void deleteCoupon(Long id) {
        Coupon exists = couponMapper.selectById(id);
        if (exists == null) {
            throw new SeckillException(404, "优惠券不存在: " + id);
        }

        // 抢券成功到 user_coupon 落库之间有一段窗口（要经过 MQ），
        // 只查数据库会漏掉「刚抢到、尚未消费」的券，于是允许删除并留下孤儿数据。
        // Redis 的已抢集合是 Lua 里同步写的，两个来源取最大值才准确。
        int soldInDb = couponMapper.countSold(id);
        Long soldInRedis = stringRedisTemplate.opsForSet().size(USER_SET_PREFIX + id);
        int sold = Math.max(soldInDb, soldInRedis == null ? 0 : soldInRedis.intValue());

        if (sold > 0) {
            throw new SeckillException(409,
                    "该券已发放 " + sold + " 张，不能删除；请改为下架（status=0）");
        }

        couponMapper.deleteById(id);
        stringRedisTemplate.delete(Arrays.asList(
                STOCK_PREFIX + id,
                USER_SET_PREFIX + id,
                INFO_PREFIX + id));
        log.info("【删除优惠券】id={} title={}", id, exists.getTitle());
    }

    private Map<String, Object> couponToMap(Coupon c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("title", c.getTitle());
        m.put("discountAmount", c.getDiscountAmount());
        m.put("threshold", c.getThreshold());
        m.put("totalStock", c.getTotalStock());
        m.put("startTime", c.getStartTime() == null ? null : c.getStartTime().toString());
        m.put("endTime", c.getEndTime() == null ? null : c.getEndTime().toString());
        m.put("status", c.getStatus());
        return m;
    }

    /**
     * 前端 datetime-local 提交的是 "2026-10-19T20:00"（没有秒），
     * 这里统一归一化成 "yyyy-MM-dd HH:mm:ss"，避免不同浏览器格式差异把校验打穿。
     */
    private LocalDateTime parseTime(String raw, String field) {
        if (!StringUtils.hasText(raw)) {
            throw new SeckillException(400, field + "不能为空");
        }
        String v = raw.trim().replace('T', ' ');
        if (v.length() == 16) {
            v = v + ":00";
        }
        try {
            return LocalDateTime.parse(v, TIME_FMT);
        } catch (Exception e) {
            throw new SeckillException(400, field + "格式不正确，应为 yyyy-MM-dd HH:mm");
        }
    }

    private void validateCoupon(CouponForm form, boolean creating) {
        if (form == null) {
            throw new SeckillException(400, "请求体不能为空");
        }
        if (creating && !StringUtils.hasText(form.getTitle())) {
            throw new SeckillException(400, "券名称不能为空");
        }
        if (StringUtils.hasText(form.getTitle()) && form.getTitle().trim().length() > 64) {
            throw new SeckillException(400, "券名称不能超过 64 个字符");
        }
        if (creating && form.getDiscountAmount() == null) {
            throw new SeckillException(400, "减免金额不能为空");
        }
        if (form.getDiscountAmount() != null
                && form.getDiscountAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new SeckillException(400, "减免金额必须大于 0");
        }
        if (form.getThreshold() != null
                && form.getThreshold().compareTo(BigDecimal.ZERO) < 0) {
            throw new SeckillException(400, "使用门槛不能为负数");
        }
        if (creating && form.getTotalStock() == null) {
            throw new SeckillException(400, "总库存不能为空");
        }
        if (form.getTotalStock() != null && form.getTotalStock() <= 0) {
            throw new SeckillException(400, "总库存必须大于 0");
        }
        if (form.getStatus() != null && form.getStatus() != 0 && form.getStatus() != 1) {
            throw new SeckillException(400, "状态只能是 0（下架）或 1（上架）");
        }
    }
}
