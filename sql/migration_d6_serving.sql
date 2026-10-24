-- ============================================================
-- D6 一人份场景迁移：商品份量标签
-- 幂等：ALTER 前判断列是否存在。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d6_serving.sql
-- ============================================================

USE fresh_ecommerce;

-- 份量标签：SMALL-一人份小包装 FAMILY-家庭装（NULL-未标注），支持「一人食」筛选
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND COLUMN_NAME = 'serving_tag');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD COLUMN serving_tag VARCHAR(20) DEFAULT NULL COMMENT ''份量标签：SMALL-一人份小包装 FAMILY-家庭装（D6 场景适配）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 一人食筛选高频，建索引
SET @s = (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND INDEX_NAME = 'idx_serving_tag');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD INDEX idx_serving_tag (serving_tag)',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
