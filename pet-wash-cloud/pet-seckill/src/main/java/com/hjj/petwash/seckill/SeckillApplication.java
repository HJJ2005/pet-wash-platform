package com.hjj.petwash.seckill;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 宠物商城 - 秒杀服务（pet-seckill）。
 *
 * 为什么单独一个服务，而不是塞进 pet-catalog 或 pet-order：
 *   1. 流量特征完全不同 —— 秒杀是瞬时脉冲（几千 QPS 抢 100 张券），
 *      正常商品查询是平稳流量。放一起，秒杀会把商品查询拖慢。
 *   2. 独立降级 —— 秒杀扛不住时，可以只把秒杀服务摘掉（Nacos 下线），
 *      主站下单不受任何影响。
 *   3. 独立库 —— pet_seckill，和订单库物理隔离，秒杀写的压力不会传到订单库。
 *
 * 抢券继续走 Redis 和异步消息。随订单发生的数据库券核销和释放
 * 会加入调用方的 Seata 事务。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 秒杀服务",
        version = "1.0",
        description = "优惠券抢购、Lua 原子扣减、对账"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableScheduling
public class SeckillApplication {

    public static void main(String[] args) {
        SpringApplication.run(SeckillApplication.class, args);
    }
}
