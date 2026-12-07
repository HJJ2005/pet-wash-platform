package com.hjj.petwash.user;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 宠物商城 - 用户服务启动类。
 *
 * 职责：员工管理、C 端用户、地址簿、登录鉴权。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 用户服务",
        version = "1.0",
        description = "登录、用户资料、地址簿"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients
public class UserApplication {

    public static void main(String[] args) {
        SpringApplication.run(UserApplication.class, args);
    }
}
