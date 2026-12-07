package com.hjj.petwash.order;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 宠物商城 - 订单服务启动类。
 *
 * 职责：购物车、下单、支付回调、订单状态流转。
 * 起加了 @EnableScheduling：本地消息表的补发任务需要定时器。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 订单服务",
        version = "1.0",
        description = "预约下单、支付、退款、购物车、优惠券"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients
@EnableScheduling
public class OrderApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }
}
