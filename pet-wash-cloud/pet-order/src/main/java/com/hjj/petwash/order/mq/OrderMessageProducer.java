package com.hjj.petwash.order.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hjj.petwash.order.dto.OrderMessage;
import com.hjj.petwash.order.entity.MqSendLog;
import com.hjj.petwash.order.mapper.MqSendLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.annotation.Resource;

/**
 * 订单消息生产者（建立，加延迟消息，加本地消息表）。
 *
 * ## 消息的一生（之后）
 *   业务事务内 → 落表 status=0（和订单数据同库同事务）
 *   事务提交   → afterCommit 真正发送
 *       成功 → status=1
 *       失败 → status=2，交给 MessageResendTask 定时补发
 *
 * 这样就补上了 留下的窟窿：以前发送失败只记一行 error 日志，消息就永久丢了；
 * 现在至少能在表里看到它，并且会被自动重试。
 *
 * ## 为什么落表必须在业务事务里
 * 如果落表在事务提交后（比如也放进 afterCommit），业务回滚时表里会多一条
 * 指向不存在订单的记录，定时任务还会一直重试它。
 * 放在事务里，业务回滚 → 记录一起消失，天然干净。
 *
 * ## 延迟消息没有落表
 * 延迟消息丢了顶多是「这单不会自动关」，不会产生错误数据，且重新补发会让
 * 关单时间点漂移。取舍结果是：只给 ORDER_CREATED 做本地消息表。
 */
@Slf4j
@Component
public class OrderMessageProducer {

    /** 订单主题：下单成功、超时关单等事件都走这里 */
    public static final String ORDER_TOPIC = "pet-wash-order-topic";

    /**
     * 起用 Tag 区分消息类型。
     * 消费者用 selectorExpression 只订阅自己关心的那类，省一次无谓投递。
     */
    public static final String TAG_CREATED = "ORDER_CREATED";
    public static final String TAG_CLOSE_CHECK = "ORDER_CLOSE_CHECK";

    @Resource
    private RocketMQTemplate rocketMQTemplate;

    @Resource
    private MqSendLogMapper sendLogMapper;

    @Resource
    private ObjectMapper objectMapper;

    /**
     * 事务提交后发订单创建消息，并落本地消息表。
     */
    public void sendAfterCommit(OrderMessage message) {
        // ① 先在当前事务里落表。调用方此刻事务还开着，
        //    所以这条记录和订单数据同生共死。
        String payload = toJson(message);
        sendLogMapper.upsert(message.getOrderNo(), ORDER_TOPIC, TAG_CREATED, payload);

        // ② 再登记「提交后发送」
        runAfterCommit("orderNo=" + message.getOrderNo() + " tag=" + TAG_CREATED,
                () -> doSendAndMark(message, payload));
    }

    /**
     * 发送延迟关单消息。
     * 同样在 afterCommit 之后发，但**不落表**（原因见类注释）。
     */
    public void sendDelayClose(OrderMessage message, long delaySeconds) {
        runAfterCommit("orderNo=" + message.getOrderNo() + " tag=" + TAG_CLOSE_CHECK
                        + " 延迟=" + delaySeconds + "秒",
                () -> doSendDelayClose(message, delaySeconds));
    }

    /** 不关心事务、不落表，立即发（连通性测试接口用） */
    public SendResult sendNow(OrderMessage message) {
        return rocketMQTemplate.syncSend(ORDER_TOPIC + ":" + TAG_CREATED, message);
    }

    /**
     * 定时任务调用的补发入口。
     * 直接发 payload 原文，不再走对象序列化 —— 保证补发的内容和原始消息完全一致。
     */
    public void resend(MqSendLog record) {
        int attempt = (record.getRetryCount() == null ? 0 : record.getRetryCount()) + 1;
        try {
            rocketMQTemplate.syncSend(record.getTopic() + ":" + record.getTag(), record.getPayload());
            sendLogMapper.markSuccess(record.getBizKey(), record.getTopic(), record.getTag());
            log.info("【补发成功】orderNo={} 第 {} 次尝试", record.getBizKey(), attempt);
        } catch (Exception e) {
            sendLogMapper.markFailed(record.getBizKey(), record.getTopic(), record.getTag(), truncate(e.getMessage()));
            log.error("【补发失败】orderNo={} 第 {} 次尝试", record.getBizKey(), attempt, e);
        }
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /** 有事务就挂到提交后执行，没有事务就立刻执行 */
    private void runAfterCommit(String desc, Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }

                /**
                 * 事务结束时一定会走到这里，无论提交还是回滚。
                 *
                 * 这段日志是补 留下的排查黑洞：
                 * 回滚时 afterCommit 不执行，消息被静默丢弃，日志里一条痕迹都没有。
                 * 线上遇到「这单为什么没给用户发通知」，只能靠猜。
                 * 记一行 warn 之后，至少能直接回答「是事务回滚了，不是消息丢了」。
                 */
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        log.warn("事务未提交（status={}），消息按设计不发送：{}", status, desc);
                    }
                }
            });
        } else {
            action.run();
        }
    }

    private void doSendAndMark(OrderMessage message, String payload) {
        try {
            SendResult result = rocketMQTemplate.syncSend(ORDER_TOPIC + ":" + TAG_CREATED, message);
            sendLogMapper.markSuccess(message.getOrderNo(), ORDER_TOPIC, TAG_CREATED);
            log.info("订单消息已发送 orderNo={} msgId={} status={}",
                    message.getOrderNo(), result.getMsgId(), result.getSendStatus());
        } catch (Exception e) {
            // 这里绝不能往外抛：订单已经提交了，抛异常只会让调用方误以为下单失败。
            // 记录标记为失败，交给定时任务补发。
            sendLogMapper.markFailed(message.getOrderNo(), ORDER_TOPIC, TAG_CREATED, truncate(e.getMessage()));
            log.error("订单消息发送失败，已落表等待补发 orderNo={}", message.getOrderNo(), e);
        }
    }

    private void doSendDelayClose(OrderMessage message, long delaySeconds) {
        try {
            SendResult result = rocketMQTemplate.syncSendDelayTimeSeconds(
                    ORDER_TOPIC + ":" + TAG_CLOSE_CHECK, message, delaySeconds);
            log.info("延迟关单消息已发送 orderNo={} 延迟={}秒 msgId={}",
                    message.getOrderNo(), delaySeconds, result.getMsgId());
        } catch (Exception e) {
            log.error("延迟关单消息发送失败，这单可能不会自动关闭 orderNo={}",
                    message.getOrderNo(), e);
        }
    }

    private String toJson(OrderMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            // 序列化失败属于编码缺陷，直接抛：宁可这单失败，也不要静默丢消息
            throw new IllegalStateException("订单消息序列化失败 orderNo=" + message.getOrderNo(), e);
        }
    }

    /** error_msg 字段是 varchar(255)，截断防止写入失败把补发也拖垮 */
    private String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > 250 ? s.substring(0, 250) : s;
    }
}
