package com.hjj.petwash.seckill.entity;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 优惠券定义（对应 pet_seckill.coupon）。
 *
 * 这张表是「活动配置」，不是热点：
 *   抢购时不会查它（券信息从 Redis 读），只在预热时读一次。
 */
@Data
public class Coupon {

    private Long id;

    private String title;

    /** 减免金额，例如 30.00 表示满 threshold 减 30 */
    private BigDecimal discountAmount;

    /** 使用门槛，例如 128.00 表示满 128 可用 */
    private BigDecimal threshold;

    /**
     * 购买价：抢这张券要先付多少钱，0 表示免费领取。
     *
     * 为什么券要收费：券本身是有成本的营销资产（满 128 减 30 就是 30 元补贴），
     * 完全免费的话会被批量刷号薅走。定价后既过滤了羊毛党，也构成一笔收入。
     */
    private BigDecimal price;

    /** 总库存，只在预热时用来初始化 Redis 的计数器 */
    private Integer totalStock;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    /** 1=上架 0=下架 */
    private Integer status;
}
