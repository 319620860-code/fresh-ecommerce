-- ============================================================
-- P0-1 门店主数据质量闸门（S1）
--   1) merchant 增列：业态、线下营业时段、坐标状态、最近校验时间
--   2) 新增 store_data_check：按规则记录门店数据质量问题
-- 幂等：ALTER 前判断列/表是否存在，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_s1_store_data_quality.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- merchant.store_format ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'store_format');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN store_format VARCHAR(20) DEFAULT NULL COMMENT ''门店业态：SUPERMARKET-超市 LIFE-生活''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- merchant.offline_start ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'offline_start');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN offline_start TIME DEFAULT NULL COMMENT ''线下营业开始（到店时段，与线上时段独立）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- merchant.offline_end ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'offline_end');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN offline_end TIME DEFAULT NULL COMMENT ''线下营业结束（到店时段，与线上时段独立）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- merchant.coord_status ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'coord_status');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN coord_status VARCHAR(12) NOT NULL DEFAULT ''UNKNOWN'' COMMENT ''坐标状态：OK/SWAPPED/MISSING/OUT_OF_RANGE''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- merchant.data_checked_at ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'data_checked_at');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN data_checked_at DATETIME DEFAULT NULL COMMENT ''最近一次主数据质量校验时间''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- store_data_check ----------
CREATE TABLE IF NOT EXISTS `store_data_check` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT 'merchant.id',
  `check_code` varchar(40) NOT NULL COMMENT 'COORD_MISSING/COORD_SWAPPED/COORD_OUT_OF_RANGE/HOURS_EMPTY/RADIUS_MISSING',
  `severity` varchar(10) NOT NULL COMMENT 'BLOCK-阻断 WARN-警告',
  `detail` varchar(500) DEFAULT NULL COMMENT '问题详情（含纠正前后值）',
  `status` varchar(12) NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN-待处理 RESOLVED-已恢复',
  `checked_at` datetime NOT NULL COMMENT '最近一次命中该规则的时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_code` (`merchant_id`, `check_code`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店主数据质量检查记录（同一门店同一规则只保留最新状态）';
