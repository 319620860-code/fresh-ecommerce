-- ============================================================
-- P3-S4 线下营业时段（校时 + 到店展示）
--   1) 兼容兜底：offline_start/offline_end 由 migration_s1_store_data_quality.sql 添加；
--      本文件仅在列缺失时补齐，不重复建字段。
--   2) 校时修正：历史数据只填一半（只有开始或只有结束）无法判定营业区间，统一置空，
--      由商家重新填写；不做「用线上时段回填线下」。
--   3) 约束：两列必须同空或同非空，且填写时开始早于结束。
--      MySQL 8.0.16+ 会强制执行 CHECK；更低版本仅解析不生效，应用层校时仍然有效。
-- 幂等：ALTER / 约束均先判断存在性，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p3_s4_offline_hours.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- 兼容兜底：merchant.offline_start ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'offline_start');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN offline_start TIME DEFAULT NULL COMMENT ''线下营业开始（到店时段，与线上时段独立）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- 兼容兜底：merchant.offline_end ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'merchant'
            AND COLUMN_NAME = 'offline_end');
SET @sql = IF(@s = 0,
    'ALTER TABLE merchant ADD COLUMN offline_end TIME DEFAULT NULL COMMENT ''线下营业结束（到店时段，与线上时段独立）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- 校时修正：半对时段置空 ----------
UPDATE merchant
SET offline_start = NULL
WHERE offline_start IS NOT NULL AND offline_end IS NULL;

UPDATE merchant
SET offline_end = NULL
WHERE offline_end IS NOT NULL AND offline_start IS NULL;

-- ---------- 校时约束：成对且开始早于结束 ----------
SET @c = (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS
          WHERE CONSTRAINT_SCHEMA = 'fresh_ecommerce'
            AND CONSTRAINT_NAME = 'chk_offline_hours_pair');
SET @sql = IF(@c = 0,
    'ALTER TABLE merchant ADD CONSTRAINT chk_offline_hours_pair CHECK ((offline_start IS NULL AND offline_end IS NULL) OR (offline_start IS NOT NULL AND offline_end IS NOT NULL AND offline_start < offline_end))',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 校验：offline_empty 为未配置时段的门店数（对外展示「以门店公告为准」）
SELECT
  SUM(CASE WHEN offline_start IS NULL AND offline_end IS NULL THEN 1 ELSE 0 END) AS offline_empty,
  SUM(CASE WHEN offline_start IS NOT NULL AND offline_start < offline_end THEN 1 ELSE 0 END) AS offline_configured,
  COUNT(*) AS total
FROM merchant;
