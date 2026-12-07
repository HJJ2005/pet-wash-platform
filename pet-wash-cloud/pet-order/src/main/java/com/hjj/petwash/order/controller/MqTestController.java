package com.hjj.petwash.order.controller;

import com.hjj.petwash.order.dto.OrderMessage;
import com.hjj.petwash.order.mq.OrderMessageProducer;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MQ 连通性测试接口。
 *
 * 发一条纯字符串，验证 Producer → Broker → Consumer 通道。
 * 消息体统一成 OrderMessage 对象，因为消费者那边已经按对象反序列化，
 *         再发纯文本会因为字段对不上而抛异常。
 *
 * 正常下单不会再走这个接口，消息由 OrderService 在事务提交后自动发出。
 * 这个接口留着，方便单独验证「MQ 本身通不通」，把问题范围缩小。
 *
 * ## 为什么要加开关
 * 这是个**写操作**接口：谁都能调它往 Topic 里灌任意订单消息，
 * 消费者会当成真实事件去发通知、记流水。给 fail 参数加了开关，
 * 这个接口当时漏了。
 * 现在用 @ConditionalOnProperty 控制：不配 pet.order.mq-test-enabled=true，
 * 这个 Controller 根本不会被注册，访问到的是 404 而不是 200。
 */
@Slf4j
@RestController
@RequestMapping("/mq")
@ConditionalOnProperty(name = "pet.order.mq-test-enabled", havingValue = "true")
public class MqTestController {

    /**
     * 注意字段名是 producer，而容器里的 bean 名是 orderMessageProducer。
     * @Resource 的查找顺序是「先按字段名当 bean 名找，找不到再按类型找」，
     * 所以这里会走到第二步，按类型命中唯一的 OrderMessageProducer 实现。
     */
    @Resource
    private OrderMessageProducer producer;

    /**
     * GET /mq/send?orderId=9999&userId=1
     *
     * 构造一条假订单消息直接发，同步返回 SendResult。
     */
    @GetMapping("/send")
    public Map<String, Object> send(@RequestParam(value = "orderId", defaultValue = "9999") Long orderId,
                                    @RequestParam(value = "userId", defaultValue = "1") Long userId) {
        OrderMessage msg = new OrderMessage();
        msg.setEventType("ORDER_CREATED");
        msg.setOrderNo("MQTEST" + System.currentTimeMillis());
        msg.setOrderId(orderId);
        msg.setUserId(userId);
        msg.setDishId(1L);
        msg.setCount(1);
        msg.setAmount(new BigDecimal("128.00"));
        msg.setOrderTime(System.currentTimeMillis());

        SendResult result = producer.sendNow(msg);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("topic", OrderMessageProducer.ORDER_TOPIC);
        resp.put("orderNo", msg.getOrderNo());
        resp.put("msgId", result.getMsgId());
        resp.put("sendStatus", result.getSendStatus().name());
        resp.put("queue", result.getMessageQueue() == null ? null : result.getMessageQueue().getQueueId());
        resp.put("offset", result.getQueueOffset());
        return resp;
    }
}
