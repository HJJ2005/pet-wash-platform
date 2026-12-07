-- ============================================================
-- 对账差异表
-- 作用：记录每次对账发现的「Redis 值与数据库理论值不一致」
-- 设计要点：
--   1. 先记录、再决定怎么处理（不直接改数据）
--   2. biz_date + 唯一索引 → 同一天同一业务只记一次，对账任务可重跑
--   3. status 区分「已自动修正」和「需人工」
-- ============================================================

CREATE TABLE IF NOT EXISTS reconcile_diff (
  id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  biz_type     VARCHAR(32)  NOT NULL                COMMENT '对账类型：COUPON_STOCK / ORDER_STOCK',
  biz_key      VARCHAR(64)  NOT NULL                COMMENT '业务键：券 ID / 订单号',
  expect_value INT          NOT NULL                COMMENT '数据库算出的理论值',
  actual_value INT          NOT NULL                COMMENT 'Redis 里的实际值',
  diff         INT          NOT NULL                COMMENT '差异 = actual - expect（正数=Redis 多，负数=Redis 少）',
  biz_date     DATE         NOT NULL                COMMENT '对账日期，用于防重',
  status       TINYINT      NOT NULL DEFAULT 0      COMMENT '0=待处理 1=已自动修正 2=需人工',
  remark       VARCHAR(255)          DEFAULT NULL   COMMENT '处理说明',
  create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  -- 关键：同一天、同一业务只允许一条记录。对账任务重跑不会产生重复差异。
  UNIQUE KEY uk_biz_date (biz_type, biz_key, biz_date),
  KEY idx_status_date (status, biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '对账差异表';
