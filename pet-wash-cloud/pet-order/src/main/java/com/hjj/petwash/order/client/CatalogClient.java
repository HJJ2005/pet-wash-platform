package com.hjj.petwash.order.client;

import com.hjj.petwash.order.client.fallback.CatalogClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.Map;

/**
 * 商品 / 服务项目服务 Feign 客户端。
 *
 * 为什么下单必须查这里：价格是商品服务的数据，订单服务不能自己存一份。
 * 之前用硬编码 UNIT_PRICE=128，只有一个项目时看不出来，
 * 加到 10 个不同价位后，买 38 元的项目也扣 128 —— 属于重大资金错误。
 *
 * 同时也不能信任前端传价格：客户端传什么就是什么，等于把定价权交给了用户。
 */
@FeignClient(name = "pet-catalog", fallbackFactory = CatalogClientFallbackFactory.class)
public interface CatalogClient {

    /**
     * 查服务项目详情。
     *
     * 路径注意：catalog 服务内部是 /catalog/{id}（网关转发时才去掉 /api 前缀），
     * Feign 直连服务，所以这里要带 /catalog。
     */
    @GetMapping("/catalog/{id}")
    Map<String, Object> getDish(@PathVariable("id") Long id);
}
