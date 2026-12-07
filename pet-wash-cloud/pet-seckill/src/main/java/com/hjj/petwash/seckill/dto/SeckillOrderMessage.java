package com.hjj.petwash.seckill.dto;

import lombok.Data;

import java.io.Serializable;

/**
 * 抢购成功的消息体（生产端与消费端字段必须完全一致）。
 *
 * 注意这里**没有** amount / orderId 之类的字段：
 * 秒杀只负责发券，不生成订单，字段越少越不容易出错。
 * 如果以后要打通下单，再往这里加字段即可。
 */
@Data
public class SeckillOrderMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long userId;

    private Long couponId;

    /** 券码，消费端拿它做幂等键（唯一索引 uk_coupon_no 也用它） */
    private String couponNo;

    /** 抢购时间戳，便于排查"券是什么时候抢到的" */
    private Long seckillTime;
}
