package com.hjj.petwash.catalog.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 通用缓存组件。
 *
 * ## 一个 get 同时挡住三种经典问题
 *
 * | 问题 | 现象 | 这里的解法 |
 * |---|---|---|
 * | **穿透** | 查一个根本不存在的 id，每次都打到 DB | 查不到就缓存一个 `__NULL__` 占位（短 TTL），下次直接返回 null |
 * | **击穿** | 热点 key 刚好过期，N 个请求同时去查 DB | Redis 互斥锁，只放一个线程重建，其余等待 |
 * | **雪崩** | 大批 key 同一时刻集体过期 | 过期时间加随机抖动（±60 秒），把过期时间打散 |
 *
 * ## 为什么锁要存 token
 * 释放锁时如果直接 `DEL`，可能删掉别人刚加的锁：
 *   A 的锁 10 秒后自动过期 → B 拿到锁 → A 醒来执行 DEL → 把 B 的锁删了。
 * 所以加锁时写入一个随机 token，释放前比对，只删自己的。
 *
 * 这其实就是 Redisson 看门狗要解决的那类问题的手工版（会换成 Redisson）。
 */
@Slf4j
@Component
public class CacheService {

    /** 空值占位符：和真实数据区分开，避免把 "null" 字符串当成业务值 */
    private static final String NULL_HOLDER = "__NULL__";

    private static final String LOCK_PREFIX = "cache:lock:";

    /** 锁的持有时间（秒）。重建逻辑执行时间必须远小于它，否则锁会提前释放 */
    private static final long LOCK_SECONDS = 10;

    /**
     * 字段名必须叫 stringRedisTemplate。
     *
     * @Resource 默认「先按字段名找 bean，找不到再按类型找」，
     * 如果这里写 redisTemplate，会命中 Spring 自动配置的那个
     * RedisTemplate<Object,Object>，类型对不上直接启动失败：
     *   BeanNotOfRequiredTypeException: expected StringRedisTemplate but was RedisTemplate
     */
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ObjectMapper objectMapper;

    /**
     * 读取缓存，未命中时用 loader 回源并写回。
     *
     * @param key        缓存键
     * @param type       返回类型（用于反序列化）
     * @param loader     回源方法，返回 null 表示数据不存在
     * @param ttlSeconds 基础过期时间（会加随机抖动）
     */
    public <T> T get(String key, Class<T> type, Supplier<T> loader, long ttlSeconds) {

        // ① 先查缓存
        String cached = stringRedisTemplate.opsForValue().get(key);
        if (cached != null) {
            if (NULL_HOLDER.equals(cached)) {
                // 命中空值占位：直接返回 null，不打扰数据库
                log.info("【缓存命中·空值】key={}", key);
                return null;
            }
            log.info("【缓存命中】key={}", key);
            return deserialize(cached, type);
        }

        // ② 未命中：抢锁，只让一个线程去重建
        String lockKey = LOCK_PREFIX + key;
        String token = UUID.randomUUID().toString();
        Boolean locked = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, token, LOCK_SECONDS, TimeUnit.SECONDS);

        if (!Boolean.TRUE.equals(locked)) {
            // 没抢到锁：说明别人正在重建。稍等一下再读一次缓存
            sleepQuietly(80);
            String retry = stringRedisTemplate.opsForValue().get(key);
            if (retry != null) {
                log.info("【缓存命中·等待后】key={}", key);
                return NULL_HOLDER.equals(retry) ? null : deserialize(retry, type);
            }
            // 还没填好 → 降级直接查库，不让用户干等（这一步牺牲了一点保护，换来可用性）
            log.warn("【降级直查】等锁超时，本次跳过锁保护 key={}", key);
            return loader.get();
        }

        try {
            // ③ 双重检查：可能上个线程刚写完就释放了锁
            String again = stringRedisTemplate.opsForValue().get(key);
            if (again != null) {
                log.info("【缓存命中·双重检查】key={}", key);
                return NULL_HOLDER.equals(again) ? null : deserialize(again, type);
            }

            // ④ 真正回源
            T value = loader.get();

            if (value == null) {
                // 防穿透：不存在也缓存一个占位，TTL 短一些，数据补齐后能较快恢复
                long nullTtl = 60 + ThreadLocalRandom.current().nextInt(30);
                stringRedisTemplate.opsForValue()
                        .set(key, NULL_HOLDER, nullTtl, TimeUnit.SECONDS);
                log.info("【回源·不存在】写入空值占位 key={} ttl={}s", key, nullTtl);
                return null;
            }

            // 防雪崩：加 0~60 秒随机抖动，避免同批 key 同时过期
            long finalTtl = ttlSeconds + ThreadLocalRandom.current().nextInt(60);
            stringRedisTemplate.opsForValue()
                    .set(key, serialize(value), finalTtl, TimeUnit.SECONDS);
            log.info("【回源·写入缓存】key={} ttl={}s", key, finalTtl);
            return value;

        } finally {
            // ⑤ 只删自己的锁
            if (token.equals(stringRedisTemplate.opsForValue().get(lockKey))) {
                stringRedisTemplate.delete(lockKey);
            }
        }
    }

    /** 主动失效：数据变更时调用，避免读到旧值 */
    public void evict(String key) {
        stringRedisTemplate.delete(key);
        log.info("【缓存失效】key={}", key);
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("缓存序列化失败", e);
        }
    }

    private <T> T deserialize(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("缓存反序列化失败 json=" + json, e);
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
