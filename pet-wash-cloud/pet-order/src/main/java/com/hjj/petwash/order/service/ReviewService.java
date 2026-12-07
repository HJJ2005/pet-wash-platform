package com.hjj.petwash.order.service;

import com.hjj.petwash.order.entity.Review;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderMapper;
import com.hjj.petwash.order.mapper.ReviewMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商品评价。
 *
 * 三条业务规则：
 *   ① 只能评价自己的订单
 *   ② 只有「已完成」的订单能评价
 *   ③ 一笔订单只能评一次（靠唯一索引，不靠先查后插）
 */
@Slf4j
@Service
public class ReviewService {

    private static final int MAX_CONTENT = 500;

    /** 订单已完成 */
    private static final int STATUS_COMPLETED = 5;

    @Resource
    private ReviewMapper reviewMapper;

    @Resource
    private OrderMapper orderMapper;

    /**
     * 提交评价。
     *
     * 校验顺序和下单一致：先查归属（越权直接 403），再查状态，
     * 最后才落库 —— 前面的都失败了，不需要回滚任何东西。
     */
    public Review submit(Long userId, Long orderId, Integer rating, String content, Integer anonymous) {
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(400, "订单号不能为空");
        }
        if (rating == null || rating < 1 || rating > 5) {
            throw new BusinessException(400, "评分需要在 1-5 之间");
        }
        if (content != null && content.length() > MAX_CONTENT) {
            throw new BusinessException(400, "评价内容最多 " + MAX_CONTENT + " 字");
        }

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在");
        }
        Object ownerId = order.get("userId");
        if (ownerId == null || !String.valueOf(userId).equals(String.valueOf(ownerId))) {
            throw new BusinessException(403, "只能评价自己的订单");
        }
        int status = toInt(order.get("status"));
        if (status != STATUS_COMPLETED) {
            throw new BusinessException(409, "只有已完成的订单可以评价");
        }

        // 订单上没存 dishId，从明细里取（当前一单一商品，取第一条）
        List<Map<String, Object>> details = orderMapper.selectDetailForRefund(orderId);
        if (details == null || details.isEmpty()) {
            throw new BusinessException(409, "订单明细缺失，无法评价");
        }
        Long dishId = Long.valueOf(String.valueOf(details.get(0).get("dishId")));

        Review review = new Review();
        review.setDishId(dishId);
        review.setUserId(userId);
        review.setOrderId(orderId);
        review.setOrderNumber((String) order.get("number"));
        review.setUserName((String) order.get("contactName"));
        review.setRating(rating);
        review.setContent(content == null ? "" : content.trim());
        review.setAnonymous(anonymous != null && anonymous == 1 ? 1 : 0);

        try {
            reviewMapper.insert(review);
        } catch (DuplicateKeyException e) {
            // 唯一索引 uk_order_dish 兜底：并发或重复提交都会落到这里
            throw new BusinessException(409, "这笔订单已经评价过了");
        }

        log.info("【评价】提交成功 userId={} orderId={} dishId={} rating={}",
                userId, orderId, dishId, rating);
        return review;
    }

    /**
     * 商品评价列表 + 统计。
     *
     * 统计和列表一次返回，详情页只发一个请求。
     */
    public Map<String, Object> listByDish(Long dishId, Integer page, Integer size) {
        int p = (page == null || page < 1) ? 1 : page;
        int s = (size == null || size < 1 || size > 50) ? 10 : size;

        Map<String, Object> sum = reviewMapper.summary(dishId);
        int total = sum == null ? 0 : toInt(sum.get("total"));

        List<Review> rows = total == 0
                ? new ArrayList<>()
                : reviewMapper.selectByDish(dishId, (p - 1) * s, s);

        // 匿名的不返回昵称
        for (Review r : rows) {
            if (r.getAnonymous() != null && r.getAnonymous() == 1) {
                r.setUserName("匿名用户");
            }
        }

        Map<String, Object> distribution = new LinkedHashMap<>();
        distribution.put("5", sum == null ? 0 : toInt(sum.get("r5")));
        distribution.put("4", sum == null ? 0 : toInt(sum.get("r4")));
        distribution.put("3", sum == null ? 0 : toInt(sum.get("r3")));
        distribution.put("2", sum == null ? 0 : toInt(sum.get("r2")));
        distribution.put("1", sum == null ? 0 : toInt(sum.get("r1")));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("avgRating", sum == null ? 0 : sum.get("avgRating"));
        result.put("distribution", distribution);
        result.put("records", rows);
        result.put("page", p);
        result.put("size", s);
        return result;
    }

    /**
     * 这笔订单能不能评价（订单详情页决定要不要显示「去评价」按钮）。
     */
    public Map<String, Object> check(Long userId, Long orderId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("canReview", false);

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            result.put("reason", "订单不存在");
            return result;
        }
        if (!String.valueOf(userId).equals(String.valueOf(order.get("userId")))) {
            result.put("reason", "只能评价自己的订单");
            return result;
        }
        if (toInt(order.get("status")) != STATUS_COMPLETED) {
            result.put("reason", "订单完成后才能评价");
            return result;
        }
        if (!reviewMapper.selectByOrder(orderId).isEmpty()) {
            result.put("reason", "这笔订单已经评价过了");
            return result;
        }
        result.put("canReview", true);
        return result;
    }

    private int toInt(Object v) {
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }
}
