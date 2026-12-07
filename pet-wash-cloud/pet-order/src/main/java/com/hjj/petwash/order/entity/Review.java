package com.hjj.petwash.order.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商品评价。
 *
 * userName 是下单时冗余进来的收货人昵称，不是实时查用户服务 ——
 * 评价列表是高频读，为了显示一个昵称多打一次 Feign 不划算。
 */
@Data
public class Review {

    private Long id;

    private Long dishId;

    private Long userId;

    private Long orderId;

    private String orderNumber;

    private String userName;

    /** 1-5 星 */
    private Integer rating;

    private String content;

    /** 1 匿名 0 实名 */
    private Integer anonymous;

    private LocalDateTime createTime;
}
