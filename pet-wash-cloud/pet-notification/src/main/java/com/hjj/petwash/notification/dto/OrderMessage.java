package com.hjj.petwash.notification.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 订单消息体（消费侧）。
 *
 * 必须和 pet-order 的 com.hjj.petwash.order.dto.OrderMessage 字段名完全一致：
 * RocketMQ 传的是 JSON，框架按字段名反序列化，
 * 字段名对不上不会报错，只会静默变成 null —— 这是排查时最费劲的一类问题。
 *
 * BigDecimal 需要有无参构造 + setter，Lombok 的 @Data 已覆盖。
 */
@Data
public class OrderMessage {

    private String eventType;

    private String orderNo;

    private Long orderId;

    private Long userId;

    private Long dishId;

    private Integer count;

    private BigDecimal amount;

    private Long orderTime;
}
