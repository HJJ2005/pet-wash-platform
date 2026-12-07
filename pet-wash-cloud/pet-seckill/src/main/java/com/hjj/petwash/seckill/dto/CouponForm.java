package com.hjj.petwash.seckill.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 优惠券新增 / 修改入参（管理端用）。
 *
 * 时间用 String 接收而不是 LocalDateTime：
 *   前端的 datetime-local 控件提交的是 "2026-10-19T20:00"，
 *   直接绑 LocalDateTime 会因为缺秒而解析失败，不同浏览器格式也不统一。
 *   统一在 Service 里归一化，错误信息也能给出人话。
 */
@Data
public class CouponForm {

    private String title;

    /** 减免金额 */
    private BigDecimal discountAmount;

    /** 使用门槛 */
    private BigDecimal threshold;

    /** 购买价：抢券要先付多少，0 或空表示免费领取 */
    private BigDecimal price;

    /** 总库存 */
    private Integer totalStock;

    /** yyyy-MM-dd HH:mm 或 yyyy-MM-ddTHH:mm */
    private String startTime;

    private String endTime;

    /** 1=上架 0=下架 */
    private Integer status;
}
