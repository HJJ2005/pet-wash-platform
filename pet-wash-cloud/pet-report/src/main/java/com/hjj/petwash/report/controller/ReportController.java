package com.hjj.petwash.report.controller;

import com.hjj.petwash.report.client.OrderReportClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** 面向门店工作台的营业与预约报表。 */
@RestController
@RequestMapping("/report")
public class ReportController {

    @Resource
    private OrderReportClient orderReportClient;

    /** GET /report/overview */
    @GetMapping("/overview")
    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("domain", "pet-service-operations");
        result.put("generatedAt", System.currentTimeMillis());
        result.put("orders", orderReportClient.stats());
        return result;
    }

    /** GET /report/appointments?date=2026-11-19 */
    @GetMapping("/appointments")
    public Map<String, Object> appointments(
            @RequestParam(value = "date", required = false) String date) {
        String target = date == null || date.trim().isEmpty()
                ? LocalDate.now().toString() : date.trim();
        return orderReportClient.appointments(target);
    }
}
