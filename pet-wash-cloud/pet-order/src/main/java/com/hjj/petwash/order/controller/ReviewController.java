package com.hjj.petwash.order.controller;

import com.hjj.petwash.order.entity.Review;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.service.ReviewService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.Map;

/**
 * 商品评价接口。
 *
 * 路径前缀 /order/review，配合网关 /api/order/** + StripPrefix=1。
 * 挂在本服务而不是商品服务，是因为提交前要校验订单状态和归属，
 * 数据和校验都在 order 库，本地查询最快。
 */
@Slf4j
@RestController
@RequestMapping("/order/review")
public class ReviewController {

    @Resource
    private ReviewService reviewService;

    /**
     * POST /order/review —— 提交评价
     *
     * body: { "orderId": 123, "rating": 5, "content": "...", "anonymous": 0 }
     */
    @PostMapping
    public Review submit(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                         @RequestBody Map<String, Object> body) {
        Long userId = currentUser(loginUserId);
        Long orderId = toLong(body.get("orderId"));
        Integer rating = body.get("rating") == null ? null : ((Number) body.get("rating")).intValue();
        String content = body.get("content") == null ? null : String.valueOf(body.get("content"));
        Integer anonymous = body.get("anonymous") == null ? 0 : ((Number) body.get("anonymous")).intValue();
        return reviewService.submit(userId, orderId, rating, content, anonymous);
    }

    /**
     * GET /order/review/dish/{dishId} —— 商品评价列表 + 评分统计
     *
     * 详情页和商品页共用，不需要登录。
     */
    @GetMapping("/dish/{dishId}")
    public Map<String, Object> listByDish(@PathVariable("dishId") Long dishId,
                                          @RequestParam(value = "page", defaultValue = "1") Integer page,
                                          @RequestParam(value = "size", defaultValue = "5") Integer size) {
        return reviewService.listByDish(dishId, page, size);
    }

    /**
     * GET /order/review/check?orderId=123 —— 能不能评价
     *
     * 订单详情页用它决定是否显示「去评价」按钮。
     */
    @GetMapping("/check")
    public Map<String, Object> check(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                     @RequestParam("orderId") Long orderId) {
        return reviewService.check(currentUser(loginUserId), orderId);
    }

    private Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Long currentUser(Long loginUserId) {
        if (loginUserId == null || loginUserId <= 0) {
            throw new BusinessException(401, "登录状态已失效，请重新登录");
        }
        return loginUserId;
    }
}
