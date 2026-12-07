package com.hjj.petwash.report;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * 宠物门店 - 报表服务启动类。
 *
 * 职责：营业数据统计、预约日历和门店工作台看板。
 * 当前通过 Feign 聚合 pet-order 的订单与预约数据。
 */
@OpenAPIDefinition(info = @Info(
        title = "宠物洗护 - 报表服务",
        version = "1.0",
        description = "营业统计、预约日历"
))
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients
public class ReportApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReportApplication.class, args);
    }
}
