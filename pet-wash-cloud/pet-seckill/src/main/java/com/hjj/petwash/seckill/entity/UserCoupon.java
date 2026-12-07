package com.hjj.petwash.seckill.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户持有的券（对应 pet_seckill.user_coupon）。
 *
 * 这张表是「抢购结果」，是热点写入点。
 * 但它是**异步写入**的：抢购接口只扣 Redis 就返回，
 * 真正的 INSERT 发生在 MQ 消费端，所以数据库不会被瞬时流量打死。
 */
@Data
public class UserCoupon {

    private Long id;

    private Long userId;

    private Long couponId;

    /** 券码，抢购时生成，作为 MQ 消息的业务键，也用于消费端幂等 */
    private String couponNo;

    /** 1=未使用 2=已使用 3=已过期 */
    private Integer status;

    /**
     * 0=待支付 1=已支付。
     *
     * 券是花钱买的，抢到只是拿到购买资格，付款后才算真正持有。
     * 免费券（price=0）在落库时直接置 1。
     */
    private Integer payStatus;

    private LocalDateTime payTime;

    private LocalDateTime createTime;
}
