package com.hjj.petwash.order.lock;

import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.concurrent.TimeUnit;

/**
 * 订单分布式锁。
 *
 * ## 它和 requestId 幂等不是一回事
 *   requestId + 唯一索引：**事后**挡住重复数据（第二次请求插入时冲突）
 *   分布式锁：**事前**串行化（连查库、扣库存都不让并发进去）
 *
 * 秒杀场景下两者的差别很明显：一万个请求同时进来，
 * 幂等只能保证「只生成一单」，但前面 9999 个还是会走到扣库存那一步；
 * 加锁之后，同一用户/同一商品的请求直接被挡在门外。
 *
 * ## 看门狗（watchdog）
 * `tryLock(waitTime, unit)` 不传 leaseTime 时，Redisson 会给锁加一个
 * **默认 30 秒**的过期时间，并在后台每 10 秒（leaseTime/3）续期一次，
 * 一直续到业务执行完主动 unlock。
 *
 * 这解决的是「业务执行时间不确定」的问题：
 *   - 如果写死 leaseTime=10，业务跑了 15 秒，锁会在第 10 秒自动释放，
 *     别人进来，锁形同虚设
 *   - 如果用看门狗，只要进程还活着就会一直续，业务跑多久锁就持有多久
 *
 * 反面：进程被 kill 时看门狗也停了，锁会在 30 秒后自动释放 —— 这正是我们想要的
 * （不会因为宕机导致锁永久不释放）。
 *
 * ## 为什么 unlock 要判断 isHeldByCurrentThread
 * Redisson 的锁是可重入的，内部按「线程」记账。
 * 直接 unlock 一个不属于当前线程的锁会抛 IllegalMonitorStateException。
 */
@Slf4j
@Component
public class OrderLock {

    private static final String PREFIX = "lock:order:";

    @Resource
    private RedissonClient redissonClient;

    /**
     * 尝试加锁，**不等待**（waitTime = 0）。
     *
     * ⚠️ leaseSeconds 会**关闭看门狗**，这是 Redisson 的硬规则：
     *    - leaseSeconds &lt;= 0 → tryLock(0, unit)，leaseTime 由看门狗托管，
     *      默认 30 秒并每 10 秒续期一次，业务跑多久锁就持有多久（推荐）
     *    - leaseSeconds &gt; 0  → tryLock(0, leaseSeconds, unit)，硬租约，
     *      到点无条件释放，**业务没跑完锁也会没**
     *
     * 项目里所有业务调用点（下单、支付、流转、取消、退款）传的都是 0，
     * 也就是全部走看门狗；只有 /order/lock-demo 会传正数，用来演示「硬租约会提前释放」。
     * 新增调用点请默认传 0，除非你明确需要「到点必须释放」的语义。
     *
     * @param bizKey       业务键（推荐 userId 或 orderId）
     * @param leaseSeconds 租约时间；&lt;=0 表示启用看门狗（推荐）
     * @return 是否抢到
     */
    public boolean tryLock(String bizKey, long leaseSeconds) {
        RLock lock = redissonClient.getLock(PREFIX + bizKey);
        try {
            if (leaseSeconds > 0) {
                // 显式传 leaseTime = 关闭看门狗。这里留一条日志，
                // 免得以后有人以为"传了租约也有续期"，出问题查不到原因。
                if (log.isDebugEnabled()) {
                    log.debug("使用固定租约加锁，看门狗不生效 bizKey={} leaseSeconds={}", bizKey, leaseSeconds);
                }
                return lock.tryLock(0, leaseSeconds, TimeUnit.SECONDS);
            }
            return lock.tryLock(0, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("加锁被中断 bizKey={}", bizKey);
            return false;
        }
    }

    public void unlock(String bizKey) {
        RLock lock = redissonClient.getLock(PREFIX + bizKey);
        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }
}
