-- ============================================================
-- D3 品质可视化迁移：商品质检报告
-- 幂等：ALTER 前判断列是否存在。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d3_quality.sql
-- ============================================================

USE fresh_ecommerce;

-- 质检报告图片 URL（商家上传、平台可见，详情页「品质溯源」卡片展示）
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND COLUMN_NAME = 'quality_report_url');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD COLUMN quality_report_url VARCHAR(500) DEFAULT NULL COMMENT ''质检报告图片 URL（D3 品质可视化）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 质检报告名称（如「2026-10 批次农残检测报告」）
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND COLUMN_NAME = 'quality_report_name');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD COLUMN quality_report_name VARCHAR(120) DEFAULT NULL COMMENT ''质检报告名称（D3 品质可视化）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
