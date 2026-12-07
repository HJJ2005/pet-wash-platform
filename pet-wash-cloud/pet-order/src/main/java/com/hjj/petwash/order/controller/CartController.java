package com.hjj.petwash.order.controller;

import com.hjj.petwash.order.entity.Cart;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.service.CartService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 购物车接口。
 *
 * 路径前缀 /order/cart 配合网关 /api/order/** + StripPrefix=1。
 * 身份取 X-User-Id，不接受前端传。
 */
@Slf4j
@RestController
@RequestMapping("/order/cart")
public class CartController {

    @Resource
    private CartService cartService;

    /**
     * POST /order/cart?dishId=1&quantity=2 —— 加购
     *
     * 已存在则数量累加（依赖 uk_user_dish 唯一索引 + ON DUPLICATE KEY）。
     */
    @PostMapping
    public Cart add(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                    @RequestParam("dishId") Long dishId,
                    @RequestParam(value = "quantity", defaultValue = "1") Integer quantity) {
        return cartService.add(currentUser(loginUserId), dishId, quantity);
    }

    /**
     * GET /order/cart/list —— 我的购物车
     *
     * 返回条目 + 实时商品信息 + 勾选合计金额。
     */
    @GetMapping("/list")
    public Map<String, Object> list(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        return cartService.list(currentUser(loginUserId));
    }

    /** PUT /order/cart/{id}?quantity=3 —— 改数量（传最终值，不是增量） */
    @PutMapping("/{id}")
    public Map<String, Object> updateQuantity(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                              @PathVariable("id") Long id,
                                              @RequestParam("quantity") Integer quantity) {
        cartService.updateQuantity(currentUser(loginUserId), id, quantity);
        return ok();
    }

    /** PUT /order/cart/{id}/checked?checked=1 —— 勾选/取消勾选 */
    @PutMapping("/{id}/checked")
    public Map<String, Object> updateChecked(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                             @PathVariable("id") Long id,
                                             @RequestParam(value = "checked", defaultValue = "1") Integer checked) {
        cartService.updateChecked(currentUser(loginUserId), id, checked);
        return ok();
    }

    /** PUT /order/cart/check-all?checked=1 —— 全选/全不选 */
    @PutMapping("/check-all")
    public Map<String, Object> checkAll(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                        @RequestParam(value = "checked", defaultValue = "1") Integer checked) {
        cartService.checkAll(currentUser(loginUserId), checked);
        return ok();
    }

    /** DELETE /order/cart/{id} —— 删除条目 */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                      @PathVariable("id") Long id) {
        cartService.delete(currentUser(loginUserId), id);
        return ok();
    }

    /**
     * DELETE /order/cart/dish/{dishId} —— 按商品清空
     *
     * 下单成功后前端调一次，把刚买的商品从购物车移除。
     * 放在下单之后而不是订单服务内部，是为了不动下单主链路 ——
     * 清购物车失败不该影响订单，用户刷新一下再删就行。
     */
    @DeleteMapping("/dish/{dishId}")
    public Map<String, Object> removeByDish(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                            @PathVariable("dishId") Long dishId) {
        cartService.removeByDish(currentUser(loginUserId), dishId);
        return ok();
    }

    private Map<String, Object> ok() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        return result;
    }

    private Long currentUser(Long loginUserId) {
        if (loginUserId == null || loginUserId <= 0) {
            throw new BusinessException(401, "登录状态已失效，请重新登录");
        }
        return loginUserId;
    }
}
