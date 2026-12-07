package com.hjj.petwash.catalog;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 宠物商城 - 商品目录服务启动类。
 *
 * 职责：分类、商品、套餐、店铺状态。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 服务目录",
        version = "1.0",
        description = "洗护项目、分类、详情缓存"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients
public class CatalogApplication {

    public static void main(String[] args) {
        SpringApplication.run(CatalogApplication.class, args);
    }
}
