-- ============================================================
-- D2 规格透明 + 缺重自动补差迁移
-- 幂等：ALTER 前判断列是否存在（MariaDB / MySQL 8 通用写法）。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d2_weight.sql
-- ============================================================

USE fresh_ecommerce;

-- 商品：标重（克）/ 允许偏差率（如 0.05 = 5%）
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND COLUMN_NAME = 'spec_weight');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD COLUMN spec_weight INT DEFAULT NULL COMMENT ''标重（克），用于缺重少称公示与自动补差''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND COLUMN_NAME = 'weight_tolerance');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD COLUMN weight_tolerance DECIMAL(5,4) DEFAULT NULL COMMENT ''允许偏差率（如0.05=5%），缺重在该范围内视为正常损耗，无需补差''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 订单明细：拣货/称重实重（克），商家在拣货环节录入，用于公示与对账
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'order_item'
            AND COLUMN_NAME = 'actual_weight');
SET @sql = IF(@s = 0,
    'ALTER TABLE order_item ADD COLUMN actual_weight INT DEFAULT NULL COMMENT ''拣货实重（克），由商家在拣货/称重环节录入''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 售后工单：缺重场景的标重 / 实重 / 补差金额（冗余快照，便于公示与统计）
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'aftersale_ticket'
            AND COLUMN_NAME = 'spec_weight');
SET @sql = IF(@s = 0,
    'ALTER TABLE aftersale_ticket ADD COLUMN spec_weight INT DEFAULT NULL COMMENT ''缺重工单的标重（克）快照''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'aftersale_ticket'
            AND COLUMN_NAME = 'actual_weight');
SET @sql = IF(@s = 0,
    'ALTER TABLE aftersale_ticket ADD COLUMN actual_weight INT DEFAULT NULL COMMENT ''缺重工单的实重（克）快照''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'aftersale_ticket'
            AND COLUMN_NAME = 'refund_diff');
SET @sql = IF(@s = 0,
    'ALTER TABLE aftersale_ticket ADD COLUMN refund_diff DECIMAL(10,2) DEFAULT NULL COMMENT ''缺重补差金额（元）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
