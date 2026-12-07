package com.hjj.petwash.notification.mq;

import com.hjj.petwash.notification.dto.OrderMessage;
import com.hjj.petwash.notification.mapper.MqConsumeLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

/**
 * 消费组二：记录订单流水日志+ 消费幂等。
 *
 * 和 OrderNotifyListener 是**两个独立的消费组**，幂等记录也各算各的：
 * 唯一键是 (biz_key, consumer_group)，所以同一个订单在
 * pet-wash-notification-group 里处理过一次，不会影响
 * pet-wash-orderlog-group 也要处理一次。
 *
 * 这两个组互不影响：
 *   - 通知挂了（会演示重试到死信）
 *   - 流水照样正常记录
 */
@Slf4j
@Service
@RocketMQMessageListener(
        topic = "pet-wash-order-topic",
        consumerGroup = "pet-wash-orderlog-group",
        selectorExpression = "ORDER_CREATED",
        maxReconsumeTimes = 3
)
public class OrderLogListener implements RocketMQListener<OrderMessage> {

    private static final String GROUP = "pet-wash-orderlog-group";

    @Resource
    private MqConsumeLogMapper consumeLogMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void onMessage(OrderMessage msg) {
        if (msg == null) {
            log.warn("收到空消息，忽略");
            return;
        }

        if (consumeLogMapper.tryInsert(msg.getOrderNo(), GROUP, "LOG") == 0) {
            log.warn("【重复消息已跳过】orderNo={} group={}", msg.getOrderNo(), GROUP);
            return;
        }

        // 真实场景这里写 order_log 表或推给报表服务
        log.info("【消费-流水】orderNo={} orderId={} dishId={} count={} amount={} time={}",
                msg.getOrderNo(), msg.getOrderId(), msg.getDishId(),
                msg.getCount(), msg.getAmount(), msg.getOrderTime());
    }
}
