package com.hjj.petwash.seckill.task;

import com.hjj.petwash.seckill.service.ReconcileService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;

/**
 * 对账定时任务。
 *
 * 为什么放凌晨 3 点：
 *   对账要全量查券和用户券表，白天跑会和秒杀、下单抢数据库连接。
 *
 * 为什么用 @Scheduled 而不是 XXL-JOB：
 *   单机跑一次够用。如果以后要多节点分片（按 couponId 取模），
 *   再换成 XXL-JOB —— 那时需要考虑「同一时间只有一台在跑」的问题。
 *
 * 任务本身要能重跑：重跑靠 reconcile_diff 的唯一索引挡住重复记录。
 */
@Slf4j
@Component
public class ReconcileJob {

    @Resource
    private ReconcileService reconcileService;

    /** 每天凌晨 3:00 执行 */
    @Scheduled(cron = "0 0 3 * * ?")
    public void run() {
        long start = System.currentTimeMillis();
        log.info("【对账任务】开始");
        try {
            reconcileService.reconcileCouponStock();
        } catch (Exception e) {
            // 对账失败不能影响别的任务，也不能让异常抛出去把调度线程搞挂
            log.error("【对账任务】执行失败", e);
        }
        log.info("【对账任务】结束，耗时 {} ms", System.currentTimeMillis() - start);
    }
}
