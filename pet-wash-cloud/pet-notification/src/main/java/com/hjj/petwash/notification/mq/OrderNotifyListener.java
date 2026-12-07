package com.hjj.petwash.notification.mq;

import com.hjj.petwash.notification.dto.OrderMessage;
import com.hjj.petwash.notification.mapper.MqConsumeLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

/**
 * 消费组一：发送下单通知+ 消费幂等+ 失败重试验证。
 *
 * ## 幂等为什么必须和业务在同一个事务里
 * onMessage 上加了 @Transactional，所以「写幂等记录」和「发通知」同生共死：
 *   - 业务成功 → 事务提交 → 幂等记录留下 → 下次重复消息被跳过
 *   - 业务失败 → 事务回滚 → **幂等记录也跟着撤销** → 重试时能重新处理
 *
 * 如果幂等记录单独提交，一旦业务失败，记录已经写死了，
 * 重试会被自己挡住 —— 消息永远处理不了。这是实现幂等最容易踩的坑。
 *
 * ## maxReconsumeTimes = 3
 * 默认 16 次、间隔递增（最长要等两小时）。演示等不起，压到 3 次，
 * 超了直接进死信队列（%DLQ%pet-wash-notification-group）。
 */
@Slf4j
@Service
@RocketMQMessageListener(
        topic = "pet-wash-order-topic",
        consumerGroup = "pet-wash-notification-group",
        selectorExpression = "ORDER_CREATED",
        maxReconsumeTimes = 3
)
public class OrderNotifyListener implements RocketMQListener<OrderMessage> {

    private static final String GROUP = "pet-wash-notification-group";

    @Resource
    private MqConsumeLogMapper consumeLogMapper;

    /**
     * 模拟消费失败开关。
     * 打开后每条消息都抛异常，用来观察「重试 → 死信」的全过程。
     * 通过 --pet.notification.mock-fail=true 启动参数开启，生产必须为 false。
     */
    @Value("${pet.notification.mock-fail:false}")
    private boolean mockFail;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void onMessage(OrderMessage msg) {
        if (msg == null) {
            log.warn("收到空消息，忽略");
            return;
        }

        // ① 幂等闸门：靠数据库唯一索引裁决，返回 0 说明这个订单已经被本组处理过
        if (consumeLogMapper.tryInsert(msg.getOrderNo(), GROUP, "NOTIFY") == 0) {
            log.warn("【重复消息已跳过】orderNo={} group={}", msg.getOrderNo(), GROUP);
            return;
        }

        // ② 模拟失败（实验用）
        if (mockFail) {
            log.warn("【模拟失败】orderNo={} 本次消费抛异常，触发重试", msg.getOrderNo());
            throw new RuntimeException("模拟通知发送失败");
        }

        log.info("【消费-通知】订单号={} 用户={} 金额={} 事件={}",
                msg.getOrderNo(), msg.getUserId(), msg.getAmount(), msg.getEventType());

        // 这里以后替换成 WebSocket 推送给门店端 / 短信通知用户
        log.info("【模拟通知】已向用户 {} 推送：您的订单 {} 创建成功，金额 {} 元",
                msg.getUserId(), msg.getOrderNo(), msg.getAmount());
    }
}
