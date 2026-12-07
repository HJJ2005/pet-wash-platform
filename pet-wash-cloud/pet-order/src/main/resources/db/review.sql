-- ============================================================
-- 商品评价
-- 库：pet_order（和订单同库）
--
-- 为什么放 order 库而不是商品库：
--   提交评价的前提是「这笔订单已完成、且是你自己的」，
--   这个校验要查 orders 表。放同一个库才能用本地事务，
--   不用为了一次校验多打一次 Feign。
--   商品详情页展示评价时，前端并行拉 /catalog/{id} 和评价接口。
-- ============================================================

USE pet_order;

CREATE TABLE IF NOT EXISTS review (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    dish_id      BIGINT       NOT NULL COMMENT '商品 ID',
    user_id      BIGINT       NOT NULL COMMENT '评价人',
    order_id     BIGINT       NOT NULL COMMENT '关联订单',
    order_number VARCHAR(50)  DEFAULT NULL COMMENT '订单号（展示用）',
    rating       TINYINT      NOT NULL COMMENT '评分 1-5',
    content      VARCHAR(500) DEFAULT NULL COMMENT '评价内容',
    anonymous    TINYINT      NOT NULL DEFAULT 0 COMMENT '是否匿名 1是 0否',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 一笔订单只能评一次（Lua/并发下靠它兜底，不靠先查后插）
    UNIQUE KEY uk_order_dish (order_id, dish_id),
    KEY idx_dish (dish_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='商品评价';
