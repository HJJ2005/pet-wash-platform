package com.hjj.petwash.order.mq;

import com.hjj.petwash.order.entity.MqSendLog;
import com.hjj.petwash.order.mapper.MqSendLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.List;

/**
 * 本地消息表补发任务。
 *
 * ## 它是「最终一致」的最后一道保险
 * 消息发送失败的三种情况它都能兜：
 *   1. Broker 短暂不可用（网络抖动、重启）
 *   2. 应用在「落表之后、发送之前」被 kill（事务已提交，消息没发）
 *   3. 发送超时，实际上没到 Broker
 *
 * 只要记录还在表里（status=0 或 2），迟早会被捞出来重发。
 *
 * ## 三个参数的含义
 *   interval-ms    扫描间隔，默认 30 秒一次
 *   delay-seconds  只补发「上次更新超过 60 秒」的记录，给正常发送留出时间
 *   max-retry      最多重试 5 次，超过就不再自动重试（避免无限刷）
 *
 * ## 超过 max-retry 之后怎么办
 * 现在只留在表里（status=2、retry_count>=5），需要人工看。
 * 生产环境应该：
 *   - 加监控告警（`SELECT COUNT(*) FROM mq_send_log WHERE status=2 AND retry_count>=5`）
 *   - 或者推到一个「死信管理后台」让人工重推
 * 自动重试不能无限，否则一条坏消息会把整个任务拖住。
 */
@Slf4j
@Component
public class MessageResendTask {

    @Resource
    private MqSendLogMapper sendLogMapper;

    @Resource
    private OrderMessageProducer messageProducer;

    @Value("${pet.order.resend.max-retry:5}")
    private int maxRetry;

    @Value("${pet.order.resend.delay-seconds:60}")
    private int delaySeconds;

    /**
     * 上一次统计到的「超限未发出去」条数。
     * 只用来判断数量是否变化，避免同一个告警每 30 秒刷一遍。
     * volatile 是因为补发任务和可能的运维接口可能在不同线程读它。
     */
    private volatile int lastExceededCount = 0;

    @Scheduled(fixedDelayString = "${pet.order.resend.interval-ms:30000}")
    public void resendFailedMessages() {
        List<MqSendLog> pending = sendLogMapper.selectPending(maxRetry, delaySeconds);
        if (!pending.isEmpty()) {
            log.info("【补发任务】发现 {} 条待补发消息", pending.size());
            for (MqSendLog record : pending) {
                messageProducer.resend(record);
            }
        }
        alertExceededMessages();
    }

    /**
     * 把「重试到上限仍然是失败状态」的记录报出来。
     *
     * 原实现到这里就断了：超过 maxRetry 的记录不再被 selectPending 捞出，
     * 也没有任何提示，表里静静躺着一条永远发不出去的消息。
     * 订单通知丢了、订单日志缺失，全靠事后用户投诉才会发现。
     *
     * 现在每轮补发顺带统计一次：
     *   - 有超限记录就 error 级别报警（日志采集系统可以直接按这个关键字配告警规则）
     *   - 只在数量发生变化时打，避免每 30 秒刷一条一模一样的告警，
     *     反而让别人把这个日志当噪音屏蔽掉
     */
    private void alertExceededMessages() {
        try {
            int exceeded = sendLogMapper.countExceeded(maxRetry);
            if (exceeded <= 0) {
                lastExceededCount = 0;
                return;
            }
            if (exceeded != lastExceededCount) {
                log.error("【需要人工处理】有 {} 条消息重试 {} 次仍发送失败，已停止自动补发。" +
                                "排查：SELECT * FROM mq_send_log WHERE status = 2 AND retry_count >= {};" +
                                "处理后把 status 重置为 0 即可重新进入补发队列。",
                        exceeded, maxRetry, maxRetry);
                lastExceededCount = exceeded;
            }
        } catch (Exception e) {
            // 统计失败不能影响补发主流程
            log.warn("统计超限消息数量失败", e);
        }
    }
}
