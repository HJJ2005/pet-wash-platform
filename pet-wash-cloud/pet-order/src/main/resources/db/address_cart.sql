-- ============================================================
-- 地址簿 + 购物车
-- 库：pet_order（和订单同库）
--
-- 为什么放在 order 库，不放 user 库：
--   地址簿和购物车只被下单链路使用。放到 user 服务意味着下单时
--   要多一次 Feign 远程调用，主链路每多一个远程调用就多一个失败点
--   （压测时已经踩过 Feign 超时的坑）。领域上属于用户，性能上属于订单，
--   这里选性能。
-- ============================================================

USE pet_order;

-- ------------------------------------------------------------
-- 收货地址簿
--
-- 【默认地址唯一】的关键设计：
--   不能用 UNIQUE KEY (user_id, is_default) —— 那样每个用户只能有
--   一条非默认地址（is_default=0 也只能一条），显然是错的。
--
--   也不能"先查再改"：两个并发请求同时把不同地址设为默认，都查到
--   "当前没有默认"，然后一起更新，最后两条都是 is_default=1。
--
--   解法：生成列 default_flag
--     is_default = 1 → default_flag = user_id
--     is_default = 0 → default_flag = NULL
--   再对它建唯一索引。MySQL 的唯一索引允许多个 NULL，
--   所以"默认最多一个、非默认不限"这个约束由数据库直接保证。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS address_book (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id      BIGINT       NOT NULL COMMENT '所属用户',
    consignee    VARCHAR(32)  NOT NULL COMMENT '收货人',
    phone        VARCHAR(11)  NOT NULL COMMENT '手机号',
    province     VARCHAR(32)  NOT NULL COMMENT '省',
    city         VARCHAR(32)  NOT NULL COMMENT '市',
    district     VARCHAR(32)  NOT NULL COMMENT '区/县',
    detail       VARCHAR(200) NOT NULL COMMENT '详细地址',
    label        TINYINT      NOT NULL DEFAULT 1 COMMENT '标签：1家 2公司 3学校',
    is_default   TINYINT      NOT NULL DEFAULT 0 COMMENT '是否默认：1是 0否',
    default_flag BIGINT GENERATED ALWAYS AS (IF(is_default = 1, user_id, NULL)) STORED
                 COMMENT '仅用于唯一约束，业务不读',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_user (user_id),
    UNIQUE KEY uk_user_default (default_flag)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='收货地址簿';


-- ------------------------------------------------------------
-- 购物车
--
-- uk_user_dish 是核心：同一用户的同一商品只能有一行。
-- 加购时用 INSERT ... ON DUPLICATE KEY UPDATE quantity = quantity + n，
-- 一条 SQL 完成"没有就插入、有就累加"，不需要先查后插。
-- 先查后插在并发下会插出两行重复商品（两边都查到没有）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cart (
    id          BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id     BIGINT   NOT NULL COMMENT '所属用户',
    dish_id     BIGINT   NOT NULL COMMENT '商品 ID',
    quantity    INT      NOT NULL DEFAULT 1 COMMENT '数量',
    checked     TINYINT  NOT NULL DEFAULT 1 COMMENT '是否勾选：1是 0否',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_dish (user_id, dish_id),
    KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='购物车';
