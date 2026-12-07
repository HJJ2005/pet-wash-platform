package com.hjj.petwash.seckill.entity;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 对账差异记录。
 *
 * 为什么单独一张表，而不是直接改数据：
 *   改数据不可追溯 —— 出了问题不知道「什么时候改过、改了多少」。
 *   先落一条差异，既能回溯，也能统计「这类问题一天出现几次」。
 *
 * 注意：pet-seckill 用的是原生 MyBatis（不是 MyBatis-Plus），
 * 所以这里不加 @TableName / @TableId，SQL 都写在 Mapper 的注解里。
 */
@Data
public class ReconcileDiff {

    private Long id;

    /** 对账类型：COUPON_STOCK / ORDER_STOCK */
    private String bizType;

    /** 业务键：券 ID、订单号 */
    private String bizKey;

    /** 数据库算出的理论值 */
    private Integer expectValue;

    /** Redis 里的实际值 */
    private Integer actualValue;

    /** 差异 = actual - expect，正数表示 Redis 多，负数表示 Redis 少 */
    private Integer diff;

    /** 对账日期，配合唯一索引防重 */
    private LocalDate bizDate;

    /** 0=待处理 1=已自动修正 2=需人工 */
    private Integer status;

    private String remark;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
