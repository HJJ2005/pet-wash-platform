package com.hjj.petwash.notification;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 宠物商城 - 通知服务启动类。
 *
 * 职责：WebSocket 来单提醒、定时任务、订阅消息推送。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 通知服务",
        version = "1.0",
        description = "MQ 消费、通知日志、消费幂等"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients
public class NotificationApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationApplication.class, args);
    }
}
