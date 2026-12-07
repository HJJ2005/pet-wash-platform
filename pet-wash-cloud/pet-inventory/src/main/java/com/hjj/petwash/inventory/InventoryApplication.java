package com.hjj.petwash.inventory;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 宠物商城 - 库存服务启动类。
 *
 * 职责：商品库存、服务时段、美容师排班占用。
 * 该服务是原单体中没有的模块，属于本次微服务化新增。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 库存服务",
        version = "1.0",
        description = "库存分桶扣减、预约时段容量"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients
public class InventoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(InventoryApplication.class, args);
    }
}
