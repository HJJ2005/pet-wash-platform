package com.hjj.petwash.order.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 购物车条目。
 *
 * 只存「买了什么、几个」，不存商品名和价格 ——
 * 商品名可能改、价格会变，冗余进来就会出现「购物车显示旧价、
 * 结算按新价」的情况，用户会觉得被骗。展示时实时查 catalog。
 */
@Data
public class Cart {

    private Long id;

    private Long userId;

    private Long dishId;

    private Integer quantity;

    /** 1 勾选 0 未勾选 */
    private Integer checked;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
