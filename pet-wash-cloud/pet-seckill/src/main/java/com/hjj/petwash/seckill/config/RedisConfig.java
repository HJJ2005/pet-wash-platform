package com.hjj.petwash.seckill.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;

/**
 * Redis 相关配置。
 *
 * 这里只注册一个 Lua 脚本 Bean，把它做成单例：
 *   - Spring 启动时加载一次 .lua 文件
 *   - 第一次执行时用 EVAL 发给 Redis，之后走 EVALSHA（只传 40 字节的 sha1）
 *
 * 如果每次请求都 new 一个 DefaultRedisScript，就会退化成每次 EVAL，
 * 把整个脚本正文（约 1KB）都传给 Redis —— 秒杀场景下这点开销会被放大几万倍。
 */
@Configuration
public class RedisConfig {

    @Bean("seckillScript")
    public DefaultRedisScript<Long> seckillScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(new ClassPathResource("lua/seckill.lua")));
        script.setResultType(Long.class);
        return script;
    }
}
