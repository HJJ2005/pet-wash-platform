package com.hjj.petwash.order.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 预约信息（下单时必填）。
 *
 * 为什么要单独一个 DTO：这些字段有 6 个，塞进 Controller 的参数列表里
 * 会变成一长串 @RequestParam，很难读也容易传错顺序。
 * 而且上门/到店两种方式的必填项不一样，需要集中做校验。
 */
@Data
public class BookingDTO {

    /** 服务方式：1=上门服务 2=到店服务 */
    private Integer serviceType;

    /** 期望服务时间，前端传 yyyy-MM-ddTHH:mm */
    private String appointmentTime;

    /** 联系人，上门服务必填 */
    private String contactName;

    /** 联系电话，上门服务必填 */
    private String contactPhone;

    /** 上门地址，到店服务时不用传 */
    private String address;

    /** 备注，可空 */
    private String remark;

    /** 解析后的预约时间，由 Service 填充 */
    private transient LocalDateTime parsedTime;
}
