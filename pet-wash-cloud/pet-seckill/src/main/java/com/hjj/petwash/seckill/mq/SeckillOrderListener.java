package com.hjj.petwash.seckill.mq;

import com.hjj.petwash.seckill.dto.SeckillOrderMessage;
import com.hjj.petwash.seckill.entity.Coupon;
import com.hjj.petwash.seckill.entity.UserCoupon;
import com.hjj.petwash.seckill.mapper.CouponMapper;
import com.hjj.petwash.seckill.mapper.MqConsumeLogMapper;
import com.hjj.petwash.seckill.mapper.UserCouponMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

/**
 * 发券消费者：真正把券写进数据库的地方。
 *
 * 这里是整个秒杀链路的「削峰池」：
 *   抢购接口在 Redis 里扣完就返回，几千 QPS 的瞬时压力到这里被拉平成
 *   几十个串行消费，MySQL 因此完全感知不到秒杀的存在。
 *
 * 两层幂等：
 *   1. mq_consume_log 的 (couponNo, group) 唯一索引 —— 挡住重复投递
 *   2. user_coupon 的 (userId, couponId) 唯一索引 —— 兜住「一人一单」的最后一道
 *
 * 为什么必须幂等：
 *   RocketMQ 只保证 at-least-once。同一条消息可能投两次，
 *   不幂等的话用户会拿到两张券，或者唯一索引报错后消息无限重试。
 */
@Slf4j
@Service
@RocketMQMessageListener(
        topic = SeckillOrderProducer.TOPIC,
        selectorExpression = SeckillOrderProducer.TAG_GRANTED,
        consumerGroup = "pet-wash-seckill-grant-group",
        // 重试 3 次仍失败就进死信，不在主队列里堵着
        maxReconsumeTimes = 3
)
public class SeckillOrderListener implements RocketMQListener<SeckillOrderMessage> {

    private static final String GROUP = "pet-wash-seckill-grant-group";

    @Resource
    private MqConsumeLogMapper consumeLogMapper;

    @Resource
    private UserCouponMapper userCouponMapper;

    @Resource
    private CouponMapper couponMapper;

    /** 免费券（price=0）抢到即生效；收费券要先付款 */
    private boolean isFreeCoupon(Long couponId) {
        try {
            Coupon coupon = couponMapper.selectById(couponId);
            return coupon == null
                    || coupon.getPrice() == null
                    || coupon.getPrice().compareTo(java.math.BigDecimal.ZERO) <= 0;
        } catch (Exception e) {
            // 查不到价格时按免费处理：宁可让用户多用一张券，
            // 也别因为一次查询抖动把免费活动变成「待支付」
            log.warn("查询券价格失败，按免费处理 couponId={}", couponId, e);
            return true;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void onMessage(SeckillOrderMessage message) {
        // ① 幂等闸门：插得进去才是第一次处理
        int inserted = consumeLogMapper.tryInsert(message.getCouponNo(), GROUP, "GRANT");
        if (inserted == 0) {
            log.info("【重复消息已跳过】couponNo={} userId={}",
                    message.getCouponNo(), message.getUserId());
            return;
        }

        // ② 落库
        UserCoupon uc = new UserCoupon();
        uc.setUserId(message.getUserId());
        uc.setCouponId(message.getCouponId());
        uc.setCouponNo(message.getCouponNo());
        uc.setStatus(1);

        // 券要收费：抢到只是拿资格，pay_status=0 表示待支付。
        // 免费券（price=0）直接算已支付，否则用户会看到一张永远待支付的免费券。
        uc.setPayStatus(isFreeCoupon(message.getCouponId()) ? 1 : 0);

        try {
            userCouponMapper.insert(uc);
            log.info("【发券成功】userId={} couponId={} couponNo={}",
                    message.getUserId(), message.getCouponId(), message.getCouponNo());
        } catch (DuplicateKeyException e) {
            // 走到这里说明「一人一单」的唯一索引生效了。
            // 可能是 Redis 数据丢失后用户重新抢了一次，也可能是极端并发漏网。
            // 不能往外抛：抛出去消息会重试，重试还是会撞唯一索引，白白重试到死信。
            log.warn("【一人一单兜底】数据库已存在该用户的券，跳过 userId={} couponId={} couponNo={}",
                    message.getUserId(), message.getCouponId(), message.getCouponNo());
        }
    }
}
