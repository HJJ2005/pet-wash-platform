package com.hjj.petwash.seckill.mq;

import com.hjj.petwash.seckill.dto.SeckillOrderMessage;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;

/**
 * 抢购成功后的消息生产者。
 *
 * 为什么用 asyncSend 而不是 syncSend：
 *   秒杀接口的响应时间是核心指标。syncSend 每条消息都要等 Broker 的 ACK
 *   （本机约 1ms，跨机房可能 10ms+），在几千 QPS 下会直接成为瓶颈。
 *   asyncSend 把消息扔进本地发送缓冲区就返回，吞吐量高一个数量级。
 *
 * 代价是「发送失败时接口已经返回成功」—— 这就是秒杀的取舍：
 *   宁可少卖（用户抢到了但券没落库，可以人工补），也不能超卖（资损）。
 *   失败会在日志里留 error，配合 user_coupon 的计数能对出来少卖了哪些。
 */
@Slf4j
@Component
public class SeckillOrderProducer {

    /** 秒杀专用 Topic，和订单主链路的 pet-wash-order-topic 完全隔离 */
    public static final String TOPIC = "pet-wash-seckill-topic";

    /** 发券事件 */
    public static final String TAG_GRANTED = "COUPON_GRANTED";

    @Resource
    private RocketMQTemplate rocketMQTemplate;

    public void sendGrantMessage(SeckillOrderMessage message) {
        String destination = TOPIC + ":" + TAG_GRANTED;
        rocketMQTemplate.asyncSend(destination, message, new SendCallback() {
            @Override
            public void onSuccess(SendResult result) {
                log.info("【发券消息已发送】couponNo={} userId={} msgId={}",
                        message.getCouponNo(), message.getUserId(), result.getMsgId());
            }

            @Override
            public void onException(Throwable e) {
                // 这里只能记日志：接口早已返回，用户已经看到「抢购成功」。
                // 生产环境应该落一张本地消息表做补偿，本项目用日志 + 定时核对兜底。
                log.error("【发券消息发送失败】couponNo={} userId={} —— 会出现少卖，需人工补发",
                        message.getCouponNo(), message.getUserId(), e);
            }
        });
    }
}
