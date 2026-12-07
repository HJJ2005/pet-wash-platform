package com.hjj.petwash.report.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

/** 报表服务读取订单域聚合数据的内部客户端。 */
@FeignClient(name = "pet-order", path = "/order")
public interface OrderReportClient {

    @GetMapping("/stats")
    Map<String, Object> stats();

    @GetMapping("/admin/appointments")
    Map<String, Object> appointments(@RequestParam("date") String date);
}
