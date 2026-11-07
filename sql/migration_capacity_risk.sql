-- ============================================================
-- 运力风险标记：已承诺半小时达，但当前无可派运力
--   order.capacity_risk         TINYINT NOT NULL DEFAULT 0
--   order.capacity_risk_reason  VARCHAR(32) NULL  -- 当前固定 NO_RIDER
--   order.capacity_risk_at      DATETIME NULL     -- 进入风险时间；恢复后保留作历史痕迹
--
-- 背景：支付后复判刻意跳过运力步骤，避免骑手短暂离线就撤销已给出的 30 分钟承诺。
-- 代价是承诺给出后运力变化没有任何回写路径（订单 138：SHIPPED + HALF_HOUR，
-- 骑手离线后订单无任何痕迹）。本迁移只加标记字段，不改配送模式与承诺时间，
-- 让运营能在后台筛出「承诺 30 分钟但已无可派运力」的订单并主动干预。
--
-- 幂等：先探测 information_schema，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_capacity_risk.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk` TINYINT NOT NULL DEFAULT 0 COMMENT ''运力风险标记：1=已承诺半小时达但当前无可派运力；0=正常/已恢复'' AFTER `delivery_reason_code`',
  'SELECT ''skip order.capacity_risk exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk_reason` VARCHAR(32) DEFAULT NULL COMMENT ''运力风险原因码（NO_RIDER=无可派运力）；恢复时置 NULL'' AFTER `capacity_risk`',
  'SELECT ''skip order.capacity_risk_reason exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk_reason');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk_at` DATETIME DEFAULT NULL COMMENT ''最近一次进入运力风险的时间；恢复后保留'' AFTER `capacity_risk_reason`',
  'SELECT ''skip order.capacity_risk_at exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk_at');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 后台清单固定按 capacity_risk=1 过滤，配合状态列走组合索引
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD INDEX `idx_order_capacity_risk` (`capacity_risk`, `status`)',
  'SELECT ''skip idx_order_capacity_risk exists''')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND INDEX_NAME = 'idx_order_capacity_risk');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order'
    AND COLUMN_NAME IN ('capacity_risk', 'capacity_risk_reason', 'capacity_risk_at');
