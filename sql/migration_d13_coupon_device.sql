-- D13 新人券设备维度限领：记录领取设备指纹
-- 幂等：列与索引均按存在性判定后再追加，重复执行不再产生重复列/重复索引告警。
SET NAMES utf8mb4;

SET @has_col := (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_coupon' AND COLUMN_NAME = 'device_id');
SET @sql := IF(@has_col = 0,
  'ALTER TABLE `user_coupon` ADD COLUMN `device_id` VARCHAR(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT ''领取设备指纹（新人券同设备限领）'' AFTER `order_no`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_idx := (SELECT COUNT(*) FROM information_schema.STATISTICS
                 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_coupon' AND INDEX_NAME = 'idx_uc_device');
SET @sql := IF(@has_idx = 0,
  'ALTER TABLE `user_coupon` ADD KEY `idx_uc_device` (`device_id`)',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
