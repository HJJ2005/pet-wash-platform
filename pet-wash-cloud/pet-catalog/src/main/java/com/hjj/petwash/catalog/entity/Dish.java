package com.hjj.petwash.catalog.entity;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 服务项目（商品）实体，对应 pet_wash.dish 表。
 *
 * 除基础字段外，详情页需要的信息也放在这张表里：
 *   subtitle    副标题（卡片上的一句话卖点）
 *   suitFor     适用宠物（体型/毛型）
 *   includes    服务包含（用 | 分隔，前端拆成清单）
 *   notice      预约须知
 *   description 详细介绍（长文本）
 */
@Data
public class Dish {

    private Long id;

    private String name;

    /** 副标题，一句话卖点 */
    private String subtitle;

    /** 分类：food=主粮 snack=零食 supply=用品 health=保健 beauty=美容 care=护理 wash=洗护 service=服务 */
    private String category;

    private BigDecimal price;

    /** 规格，如「2kg/袋」「中号」；服务类可为空 */
    private String spec;

    /** 展示库存（真实扣减在 inventory 服务，这里只用于列表展示） */
    private Integer stockShow;

    private Integer durationMinutes;

    /** 适用宠物：如「小型犬 / 短毛猫」 */
    private String suitFor;

    /** 服务包含，竖线分隔：基础清洁|吹干|修甲|耳道护理 */
    private String includes;

    /** 预约须知 */
    private String notice;

    /** 详细介绍 */
    private String description;

    private String status;
}
