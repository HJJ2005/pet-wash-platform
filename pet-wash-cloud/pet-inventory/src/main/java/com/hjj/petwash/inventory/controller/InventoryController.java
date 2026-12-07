package com.hjj.petwash.inventory.controller;

import com.hjj.petwash.inventory.service.InventoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 库存服务对外接口。
 *
 * 库存从内存 Map 改为真实数据库表（pet_inventory.stock）。
 * 原因：Seata AT 管的是数据库事务，内存里的 Map 它完全看不到，
 * 也就谈不上「分支事务」和「undo_log」。
 *
 * 事务和业务判断全部下移到 InventoryService，
 * 这里只剩下参数接收和响应透传 —— Controller 不该知道事务的存在。
 */
@RestController
@RequestMapping("/inventory")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @PostMapping("/deduct")
    public Map<String, Object> deduct(@RequestParam("dishId") Long dishId,
                                      @RequestParam("count") Integer count) {
        return inventoryService.deduct(dishId, count);
    }

    @GetMapping("/query")
    public Map<String, Object> query(@RequestParam("dishId") Long dishId) {
        return inventoryService.query(dishId);
    }

    /** 关单时恢复库存（deduct 的逆操作） */
    /** 批量查库存：POST /inventory/query-batch?dishIds=1,2,3 */
    @PostMapping("/query-batch")
    public Map<String, Object> queryBatch(@RequestParam("dishIds") String dishIds) {
        return inventoryService.queryBatch(dishIds);
    }

    /**
     * 补货（管理端）。
     *
     * POST /inventory/replenish?dishId=1&count=50
     *
     * 和 /restore 的区别：restore 是业务回滚（关单/退款要精确还），
     * replenish 是运营补货（数量随便填）。
     */
    @PostMapping("/replenish")
    public Map<String, Object> replenish(@RequestParam("dishId") Long dishId,
                                         @RequestParam("count") Integer count) {
        return inventoryService.replenish(dishId, count);
    }

    @PostMapping("/restore")
    public Map<String, Object> restore(@RequestParam("dishId") Long dishId,
                                       @RequestParam("count") Integer count) {
        return inventoryService.restore(dishId, count);
    }
}
