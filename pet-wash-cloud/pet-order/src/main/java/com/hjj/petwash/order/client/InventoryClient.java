package com.hjj.petwash.order.client;

import com.hjj.petwash.order.client.fallback.InventoryClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

/**
 * 库存服务 Feign 客户端 —— 产出的第二个 Feign 接口。
 *
 * 这条调用是后面做分布式事务（Seata）的起点：
 * order 库和 inventory 库是两个独立的库，扣库存一旦跨库，
 * 本地 @Transactional 就管不住了，届时需要全局事务来保证一致性。
 */
@FeignClient(name = "pet-inventory", fallbackFactory = InventoryClientFallbackFactory.class)
public interface InventoryClient {

    /**
     * 扣减库存。
     *
     * @param dishId 商品 / 服务项目 id
     * @param count  扣减数量
     * @return 扣减结果，含 success、remaining 等字段
     */
    @PostMapping("/inventory/deduct")
    Map<String, Object> deduct(@RequestParam("dishId") Long dishId,
                               @RequestParam("count") Integer count);

    /**
     * 恢复库存（超时未支付关单时退回去）。
     *
     * 和 deduct 一样是全局事务的一个分支 —— 关单要同时改订单状态和库存，
     * 只要有一个失败，两边的改动都要撤掉。
     */
    @PostMapping("/inventory/restore")
    Map<String, Object> restore(@RequestParam("dishId") Long dishId,
                                @RequestParam("count") Integer count);
}
