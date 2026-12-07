-- ============================================================
-- 项目定位调整：宠物洗护 → 宠物商城
-- 改动说明：
--   1. dish 表保留原名（避免大范围改表名带来的风险），
--      但语义从「洗护服务」调整为「商品 / 服务项目」
--   2. 新增 spec（规格）、stock_show（展示库存）两个商品字段
--   3. duration_minutes 改为可空 —— 服务类有值，实物商品为 NULL
-- ============================================================

-- ① 加字段
ALTER TABLE dish
  ADD COLUMN spec VARCHAR(100) DEFAULT NULL COMMENT '规格，如 2kg/袋' AFTER price,
  ADD COLUMN stock_show INT NOT NULL DEFAULT 0 COMMENT '展示库存（真实库存在 inventory）' AFTER spec,
  MODIFY COLUMN duration_minutes INT DEFAULT NULL COMMENT '服务时长；实物商品为 NULL';

-- ② 原有两条洗护服务 → 改为商品
UPDATE dish SET
  name = '进口无谷猫粮 2kg',
  subtitle = '高蛋白 · 全阶段适用',
  category = 'food',
  price = 128.00,
  spec = '2kg/袋',
  stock_show = 500,
  duration_minutes = NULL,
  suit_for = '全阶段猫',
  includes = '主粮 2kg | 冻干粒赠品',
  notice = '开封后请密封保存，建议 30 天内食用完',
  description = '无谷配方，粗蛋白 38%，适合各阶段猫咪日常喂养。肠胃敏感的猫建议先按 7 天换粮法过渡。'
WHERE id = 1;

UPDATE dish SET
  name = '冻干零食礼包',
  subtitle = '鸡肉 + 三文鱼 · 训练奖励',
  category = 'snack',
  price = 68.00,
  spec = '500g/袋',
  stock_show = 800,
  duration_minutes = NULL,
  suit_for = '犬猫通用',
  includes = '鸡肉冻干 250g | 三文鱼冻干 250g',
  notice = '每日喂食量不超过主食的 10%',
  description = '低温冻干工艺保留营养，颗粒大小适中，适合训练奖励或拌粮。'
WHERE id = 2;

-- ③ 补充商品数据
INSERT INTO dish (name, subtitle, category, price, spec, stock_show, duration_minutes,
                  suit_for, includes, notice, description, status) VALUES
('智能恒温饮水机', '循环过滤 · 静音设计', 'supply', 199.00, '2L', 300, NULL,
 '犬猫通用', '饮水机 | 滤芯 ×2 | 电源线', '首次使用前请清洗滤芯并浸泡 10 分钟',
 '四重过滤，水温恒定 25℃，缺水自动断电。适合长期外出的家庭。', 'ON_SALE'),

('豆腐猫砂 6L', '可冲厕所 · 低粉尘', 'supply', 45.00, '6L/袋', 1000, NULL,
 '猫', '豆腐砂 6L | 除臭颗粒', '建议每周彻底更换一次，每天清理结团',
 '植物纤维压制，结团快、粉尘低，可直接冲入马桶（少量多次）。', 'ON_SALE'),

('宠物航空箱', '加固门锁 · 双向通风', 'supply', 259.00, '中号（10kg 以下）', 120, NULL,
 '10kg 以下犬猫', '航空箱 | 软垫 | 食水碗', '托运前建议提前 3 天让宠物适应',
 '符合多数航司托运标准，加固金属门锁，顶部和侧面双向通风。', 'ON_SALE'),

('上门洗护服务（基础）', '上门服务 · 基础清洁', 'service', 128.00, '单次 90 分钟', 50, 90,
 '小型犬 / 短毛猫', '洗澡 | 吹干 | 修指甲 | 清耳道', '请提前 2 小时预约',
 '服务类项目，由洗护师上门完成。此条保留用于演示「实物商品 + 服务项目」混合下单的场景。', 'ON_SALE');
