package com.hjj.petwash.order.job;

import org.springframework.beans.factory.annotation.Value;
import com.hjj.petwash.order.mapper.OrderMapper;
import com.hjj.petwash.order.service.OrderService;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 订单相关定时任务。
 *
 * ## 和延迟消息的分工
 * 用延迟消息做超时关单，那是**主路径**：精确到秒、每单一个闹钟。
 * 这里是**兜底路径**：每 5 分钟扫一次库，把「延迟消息丢了」的单子捞回来。
 *
 * 两条路径同时存在不是重复设计，而是分层：
 *   消息可靠 ≠ 100%，任何依赖 MQ 的定时动作都需要一个「扫库兜底」。
 * 而且两边都走 closeOrder（状态机 WHERE status=1），重复执行不会出问题。
 *
 * ## @XxlJob 的返回值规则
 * 方法正常结束 = 任务成功；抛异常 = 任务失败（调度中心会按失败重试策略处理）。
 * 想让调度日志里有可读的结果，用 XxlJobHelper.log() + handleSuccess()。
 */
@Slf4j
@Component
public class OrderJobHandler {

    @Resource
    private OrderMapper orderMapper;

    @Resource
    private OrderService orderService;

    @Value("${pet.order.close-delay-seconds:1800}")
    private long closeDelaySeconds;

    /**
     * 任务一：关闭超时未支付订单（兜底）。
     * 调度建议：每 5 分钟一次，Cron `0 0/5 * * * ?`
     */
    @XxlJob("closeTimeoutOrderJob")
    public void closeTimeoutOrder() {
        List<Long> list = orderMapper.selectTimeoutPending(LocalDateTime.now().minusSeconds(closeDelaySeconds), 50);
        XxlJobHelper.log("扫描到 {} 笔超过 {} 秒未支付的订单", list.size(), closeDelaySeconds);

        int ok = 0;
        int fail = 0;
        for (Long orderId : list) {
            try {
                if (orderService.closeOrder(orderId)) {
                    ok++;
                }
            } catch (Exception e) {
                fail++;
                log.error("[XXL-JOB] 关闭超时订单失败 orderId={}", orderId, e);
                XxlJobHelper.log("失败 orderId={} {}", orderId, e.getMessage());
            }
        }

        String result = "扫描 " + list.size() + " 笔，关闭 " + ok + "，跳过 "
                + (list.size() - ok - fail) + "，失败 " + fail;
        XxlJobHelper.log(result);
        if (fail > 0) {
            XxlJobHelper.handleFail(result);
        } else {
            XxlJobHelper.handleSuccess(result);
        }
    }

    /**
     * 任务二：每日营业统计。
     * 调度建议：每天 01:00，Cron `0 0 1 * * ?`
     *
     * 任务参数可选，格式 yyyy-MM-dd；不传则统计昨天。
     */
    @XxlJob("dailyReportJob")
    public void dailyReport() {
        String param = XxlJobHelper.getJobParam();
        LocalDate date;
        try {
            date = param == null || param.trim().isEmpty()
                    ? LocalDate.now().minusDays(1) : LocalDate.parse(param.trim());
        } catch (DateTimeParseException e) {
            XxlJobHelper.handleFail("日期参数格式应为 yyyy-MM-dd");
            return;
        }
        LocalDateTime start = date.atStartOfDay();
        LocalDateTime end = date.plusDays(1).atStartOfDay();
        int count = orderMapper.countPaidOrders(start, end);
        BigDecimal paid = orderMapper.sumPaidAmount(start, end);
        BigDecimal refunded = orderMapper.sumRefundedAmount(start, end);
        String result = String.format("%s 支付 %d 笔，收款 %s 元，退款 %s 元，净额 %s 元",
                date, count, paid, refunded, paid.subtract(refunded));
        log.info("[XXL-JOB] 营业统计 {}", result);
        XxlJobHelper.log(result);
        XxlJobHelper.handleSuccess(result);
    }
}
