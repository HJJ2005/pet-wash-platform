package com.hjj.petwash.user.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/config")
@RefreshScope                      // ← 没有这个注解，配置改了也不会刷新
public class ConfigController {

    @Value("${pet.jwt.admin-secret-key:未配置}")
    private String adminSecretKey;

    @Value("${pet.datasource.database:未配置}")
    private String database;

    @GetMapping
    public Map<String, Object> get() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("adminSecretKey", adminSecretKey);
        m.put("database", database);
        return m;
    }
}
