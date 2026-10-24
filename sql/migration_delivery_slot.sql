-- ============================================================
-- 配送时段（维度3 · 购物车与结算转化 P0）
-- 订单支持用户选择「期望送达日期 / 时段」，提升结算转化与履约可预期性。
-- 幂等：列不存在时才新增（MySQL 无 ADD COLUMN IF NOT EXISTS，用预处理语句）。
-- 全新库直接执行 schema.sql 即可（已含 delivery_date / delivery_slot）。
-- ============================================================
USE fresh_ecommerce;

SET @has_delivery_date := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'delivery_date'
);
SET @sql := IF(@has_delivery_date = 0,
  'ALTER TABLE `order`
     ADD COLUMN delivery_date DATE        DEFAULT NULL COMMENT ''期望配送日期（null=尽快送达）'',
     ADD COLUMN delivery_slot VARCHAR(32) DEFAULT NULL COMMENT ''期望配送时段，如 09:00-11:00（null=不限）''',
  'SELECT ''delivery_date already exists'' AS msg');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
