-- ============================================================
-- P0/P1 运营增强迁移（2026-10-25）：
--   P0-1 零库存现采现发：product/order 增加 fulfillment_mode（HOLD-平台持库 / DROPSHIP-产地直发）
--   P1-2 履约超时补偿：新增「履约超时补偿券」模板（幂等种子）
-- 幂等：ALTER 前判断列是否存在；INSERT 前判断模板码是否存在。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p0p1_ops.sql
-- ============================================================

-- 自带字符集声明：本文件用中文字面量做 LIKE 匹配 / 写入名称，连接字符集不对时
-- MySQL 不报错、只是匹配不到（静默 0 行）或写进乱码。
SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- P0-1: product.fulfillment_mode ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product'
            AND COLUMN_NAME = 'fulfillment_mode');
SET @sql = IF(@s = 0,
    'ALTER TABLE product ADD COLUMN fulfillment_mode VARCHAR(16) NOT NULL DEFAULT ''HOLD'' COMMENT ''履约模式：HOLD-平台持库 DROPSHIP-产地直发（零库存现采现发，下单即向供应商下发采购单）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- P0-1: `order`.fulfillment_mode ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'order'
            AND COLUMN_NAME = 'fulfillment_mode');
SET @sql = IF(@s = 0,
    'ALTER TABLE `order` ADD COLUMN fulfillment_mode VARCHAR(16) NOT NULL DEFAULT ''HOLD'' COMMENT ''履约模式：HOLD-持库（本地现货/半小时达） DROPSHIP-产地直发（跳过平台库存扣减）''',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 节令/产地长尾演示商品切直发（对齐运营计划：产地/节令/长尾 → DROPSHIP）
UPDATE `product` SET fulfillment_mode = 'DROPSHIP'
WHERE status = 1 AND fulfillment_mode = 'HOLD'
  AND (`name` LIKE '%大闸蟹%' OR `name` LIKE '%荔枝%' OR `name` LIKE '%车厘子%' OR `name` LIKE '%榴莲%');

-- ---------- P1-2: 履约超时补偿券模板（幂等种子） ----------
INSERT INTO coupon_template
    (template_code, `name`, `type`, threshold, amount, discount_rate, discount_cap,
     total_count, claimed_count, per_limit, scope, member_level_id, scope_ids,
     start_time, end_time, valid_days, status)
SELECT 'SLA_TIMEOUT_COMP', '履约超时补偿券', 'FULL_REDUCTION', 0.00, 5.00, 1.00, 0.00,
       0, 0, 99, 'ALL', NULL, NULL,
       NOW(), '2027-12-31 23:59:59', 30, 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM coupon_template WHERE template_code = 'SLA_TIMEOUT_COMP');
