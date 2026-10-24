-- ============================================================
-- 批次级库存（FEFO / 批次追溯）迁移
-- 背景：批次信息此前只在 purchase_order 上，库存与报废按商品级 expiry_date 走，
--       同商品多批次共存时无法先到期先出，老批次卖完到期日也不会前移。
-- 日期：2026-10-24
-- 幂等：CREATE TABLE IF NOT EXISTS + information_schema 列判断 + NOT EXISTS 回填。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_batch_stock.sql
-- ============================================================

USE fresh_ecommerce;

-- 1. 批次库存表
CREATE TABLE IF NOT EXISTS `product_batch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `purchase_id` bigint DEFAULT NULL COMMENT '来源采购单 purchase_order.id（期初/手工批次为空）',
  `supplier_id` bigint DEFAULT NULL COMMENT '批次供应商 supplier.id（批次→供应商追溯）',
  `batch_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '批次号',
  `quantity` int NOT NULL COMMENT '该批次累计入库数量',
  `available_qty` int NOT NULL COMMENT '当前可用数量',
  `produced_at` date DEFAULT NULL COMMENT '生产/采摘日期',
  `expires_at` date DEFAULT NULL COMMENT '到期日期（FEFO 排序依据）',
  `unit_cost` decimal(10,2) DEFAULT NULL COMMENT '批次入库单价',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1-可用 0-已耗尽/已报废',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_product_batch` (`product_id`,`batch_no`),
  KEY `idx_product_expiry` (`product_id`,`expires_at`),
  KEY `idx_purchase` (`purchase_id`),
  KEY `idx_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品批次库存表（FEFO / 批次追溯）';

-- 2. 订单行 ←→ 批次分配台账（取消/退款按批次精确回补）
CREATE TABLE IF NOT EXISTS `order_item_batch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_item_id` bigint NOT NULL COMMENT '订单行 order_item.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `batch_id` bigint NOT NULL COMMENT '批次 product_batch.id',
  `quantity` int NOT NULL COMMENT '本行从该批次扣减的数量',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_item_batch` (`order_item_id`,`batch_id`),
  KEY `idx_order` (`order_id`),
  KEY `idx_batch` (`batch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单行批次分配台账';

-- 3. 库存流水补 batch_id（批次级追溯）
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_log'
            AND COLUMN_NAME = 'batch_id');
SET @sql = IF(@s = 0,
    'ALTER TABLE `stock_log` ADD COLUMN `batch_id` bigint DEFAULT NULL COMMENT ''批次 product_batch.id（批次级追溯）'' AFTER `product_id`',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4. 存量库存回填为期初批次（INIT），保证批次合计 = 商品库存
INSERT INTO `product_batch`
  (`merchant_id`, `product_id`, `batch_no`, `quantity`, `available_qty`,
   `produced_at`, `expires_at`, `status`)
SELECT p.`merchant_id`, p.`id`, 'INIT', p.`stock`, p.`stock`,
       p.`production_date`, p.`expiry_date`, 1
FROM `product` p
WHERE p.`stock` > 0
  AND NOT EXISTS (SELECT 1 FROM `product_batch` b WHERE b.`product_id` = p.`id`);
