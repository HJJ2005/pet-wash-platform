package com.hjj.petwash.order.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 本地消息表记录。
 *
 * 核心思想：**消息和业务数据同库、同事务落盘**。
 * 业务提交了，这条记录必然也在；业务回滚了，记录跟着没了。
 * 之后无论是发送失败还是应用崩溃，定时任务都能从这张表里捞出来重发。
 *
 * status：0=待发送（刚落表，还没发）1=已成功 2=发送失败（等待补发）
 */
@Data
public class MqSendLog {

    private Long id;

    /** 业务键，这里用订单号。同一个订单 + 同一个 tag 只会有一条记录 */
    private String bizKey;

    private String topic;

    private String tag;

    /** 完整消息体 JSON。补发时直接原样发送，不做二次加工 */
    private String payload;

    private Integer status;

    private Integer retryCount;

    private String errorMsg;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
