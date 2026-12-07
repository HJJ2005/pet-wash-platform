package com.hjj.petwash.order.mq;

import com.hjj.petwash.order.dto.OrderMessage;
import com.hjj.petwash.order.mapper.OrderMapper;
import com.hjj.petwash.order.service.OrderService;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

/**
 * 延迟关单消费者。
 *
 * ## 消息从哪来
 * 下单成功时 OrderMessageProducer.sendDelayClose() 发了一条延迟消息，
 * 默认 30 分钟后才被投递到这里。它不会提前到，也不会因为 broker 重启丢掉
 * （消息落在 CommitLog 里，重启后按投递时间继续）。
 *
 * ## 为什么消费者放在 order 服务
 * 关单是订单自己的业务动作：改 orders.status，再通知库存退回。
 * 让 notification 去调 order 的接口也能做，但多一跳网络、多一个故障点。
 * **谁的数据谁负责改** —— 这是微服务里划分消费者归属的基本原则。
 *
 * ## selectorExpression 的作用
 * 同一个 Topic 里有两种消息：ORDER_CREATED 和 ORDER_CLOSE_CHECK。
 * 这个消费者只订阅后者，下单消息压根不会投给它，省一次空转。
 *
 * ## 失败会怎样
 * onMessage 抛异常 → RocketMQ 认为消费失败 → 按重试策略重投（默认最多 16 次）。
 * 因为 closeOrder 是状态机幂等的，重试不会把库存退两次。
 * 超过重试次数进死信队列（会专门做这个实验）。
 */
@Slf4j
@Service
@RocketMQMessageListener(
        topic = OrderMessageProducer.ORDER_TOPIC,
        consumerGroup = "pet-wash-order-close-group",
        selectorExpression = OrderMessageProducer.TAG_CLOSE_CHECK
)
public class OrderCloseListener implements RocketMQListener<OrderMessage> {

    @Resource
    private OrderService orderService;

    @Resource
    private OrderMapper orderMapper;

    @Override
    public void onMessage(OrderMessage message) {
        log.info("【延迟消息到期】检查订单是否需要关闭 orderNo={} 下单时间={}",
                message.getOrderNo(), message.getOrderTime());
        Long orderId = orderMapper.selectIdByNumber(message.getOrderNo());
        if (orderId != null) {
            orderService.closeOrder(orderId);
        }
    }
}
