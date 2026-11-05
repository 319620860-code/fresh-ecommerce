-- ============================================================
-- P1 采购模块增强迁移脚本
-- 涉及：商品成本价、采购单批次/保质期、供应商重名唯一
-- 幂等：列与唯一索引均按存在性判定后再追加，重复执行不再产生重复列/重复索引告警。
-- ============================================================
SET NAMES utf8mb4;

-- 0) 预检：供应商是否存在同商家重名（若有需先手工去重，否则唯一索引建不上）
-- SELECT merchant_id, name, COUNT(*) c FROM supplier GROUP BY merchant_id, name HAVING c > 1;

-- 1) 商品增加移动加权平均成本价（采购入库时更新，毛利/库存金额计算基础）
SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'product' AND COLUMN_NAME = 'cost_price');
SET @sql := IF(@has = 0,
  'ALTER TABLE `product` ADD COLUMN `cost_price` decimal(10,2) DEFAULT NULL COMMENT ''移动加权平均成本价（采购入库时更新）'' AFTER `price`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2) 采购单增加批次/保质期字段（生鲜批次级 FIFO 与临期精度）
SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'purchase_order' AND COLUMN_NAME = 'batch_no');
SET @sql := IF(@has = 0,
  'ALTER TABLE `purchase_order` ADD COLUMN `batch_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT ''批次号'' AFTER `unit_price`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'purchase_order' AND COLUMN_NAME = 'produced_at');
SET @sql := IF(@has = 0,
  'ALTER TABLE `purchase_order` ADD COLUMN `produced_at` datetime DEFAULT NULL COMMENT ''生产/采摘日期（批次级）'' AFTER `batch_no`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'purchase_order' AND COLUMN_NAME = 'expires_at');
SET @sql := IF(@has = 0,
  'ALTER TABLE `purchase_order` ADD COLUMN `expires_at` datetime DEFAULT NULL COMMENT ''到期日期（批次级保质期，驱动临期预警）'' AFTER `produced_at`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3) 供应商增加「商家内名称唯一」约束（防止重名档案、删除前需校验采购引用）
SET @has := (SELECT COUNT(*) FROM information_schema.STATISTICS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND INDEX_NAME = 'uk_merchant_name');
SET @sql := IF(@has = 0,
  'ALTER TABLE `supplier` ADD UNIQUE KEY `uk_merchant_name` (`merchant_id`, `name`)',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
