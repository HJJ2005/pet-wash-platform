package com.hjj.petwash.order.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 订单消息体。
 *
 * 生产者（order）和消费者（notification）各有一份同名同字段的类，
 * 靠 JSON 字段名对齐，不共享模块。
 * 之所以不抽公共模块：现在只有两个服务用它，抽出去就要为它单独建 module、
 * 单独打包发布，收益不如成本。等三四个服务都用、且字段频繁变动时再抽。
 *
 * orderTime 用 long 时间戳而不是 LocalDateTime：
 * 跨服务传输时少一个序列化配置依赖，两边都不需要注册 JavaTimeModule。
 */
@Data
public class OrderMessage {

    /** 业务事件类型，便于以后同一个 Topic 承载多种事件（已支付、已取消……） */
    private String eventType;

    private String orderNo;

    private Long orderId;

    private Long userId;

    private Long dishId;

    private Integer count;

    private BigDecimal amount;

    /** 下单时间，毫秒时间戳 */
    private Long orderTime;
}
