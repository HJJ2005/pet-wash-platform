package com.hjj.petwash.catalog.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 服务项目新增 / 修改的入参。
 *
 * 不直接用 Dish 实体接参，避免客户端能改 id。
 * 所有字段在 Service 层做校验，不依赖数据库报错。
 */
@Data
public class DishForm {

    private String name;

    /** 副标题（卡片上的一句话卖点） */
    private String subtitle;

    private BigDecimal price;

    /** 服务时长（分钟） */
    private Integer durationMinutes;

    /** 适用宠物 */
    private String suitFor;

    /** 服务包含，竖线分隔 */
    private String includes;

    /** 预约须知 */
    private String notice;

    /** 详细介绍 */
    private String description;

    /** ON_SALE 上架 / OFF_SHELF 下架 */
    private String status;
}
