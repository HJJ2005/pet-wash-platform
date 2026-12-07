package com.hjj.petwash.catalog.controller;

import com.hjj.petwash.catalog.dto.DishForm;
import com.hjj.petwash.catalog.service.CatalogService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务项目（商品目录）对外接口。
 *
 * 从 mock 数据改成「查库 + Redis 缓存」。
 * 本次：补全 CRUD —— 列表 / 新增 / 修改 / 删除，写操作会主动让缓存失效。
 *
 * 返回值用 ResponseEntity：
 * 不存在的 id 要返回 404，而不是 200 + 空对象 —— 否则前端分不清
 * 「这个东西不存在」和「这个东西存在但字段为空」。
 *
 * 路径匹配提醒：/list 和 /{id} 同时存在时，Spring 会优先匹配字面量 /list，
 * 不会尝试把 "list" 解析成 Long，所以两条路由不冲突。
 */
@RestController
@RequestMapping("/catalog")
public class CatalogController {

    @Resource
    private CatalogService catalogService;

    /**
     * 分页列表。
     *
     * GET /catalog/list?page=1&size=10&keyword=Pet
     */
    @GetMapping("/list")
    public Map<String, Object> list(@RequestParam(value = "page", defaultValue = "1") Integer page,
                                    @RequestParam(value = "size", defaultValue = "10") Integer size,
                                    @RequestParam(value = "keyword", required = false) String keyword) {
        return catalogService.page(keyword, page, size);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> getById(@PathVariable("id") Long id) {
        Map<String, Object> item = catalogService.getById(id);

        if (item == null) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", 404);
            body.put("message", "服务项目不存在 id=" + id);
            return ResponseEntity.status(404).body(body);
        }
        return ResponseEntity.ok(item);
    }

    /**
     * 新增服务项目。
     *
     * POST /catalog
     * {"name":"宠物药浴","price":158.00,"durationMinutes":60,"status":"ON_SALE"}
     */
    @PostMapping
    public Map<String, Object> create(@RequestBody DishForm form) {
        return catalogService.create(form);
    }

    /**
     * 修改服务项目（局部更新，只改传了的字段）。
     *
     * PUT /catalog/{id}
     * {"price":138.00}                     // 只改价格
     * {"status":"OFF_SHELF"}               // 下架
     */
    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable("id") Long id, @RequestBody DishForm form) {
        return catalogService.update(id, form);
    }

    /**
     * 删除服务项目。
     *
     * DELETE /catalog/{id}
     *
     * 提示：如果这个项目已经有历史订单，建议用 PUT 改 status=OFF_SHELF 下架，
     * 而不是删除 —— 订单详情里的 dish_id 会变成查不到的孤儿数据。
     */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable("id") Long id) {
        catalogService.delete(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("message", "服务项目已删除 id=" + id);
        return result;
    }
}
