-- ============================================================
-- P2-C2 轻量规格层（共享库存）
--   1) product_spec：商品下的轻量规格（规格名 / 规格属性 / 规格级价格）。
--      库存不进规格表：库存始终落在 product.stock，由商品层统一扣减，
--      多规格共享同一份实物库存，避免「同品多链接」把库存口径打散。
--   2) order_item 增加规格快照（spec_id / spec_name / spec_weight）：
--      订单行落到具体规格，销量/成交明细可按规格下钻，但产品销量仍按商品汇总。
-- 幂等：表 CREATE IF NOT EXISTS；列按存在性判定后再追加。
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p2_c2_product_spec.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS `product_spec` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '商品 product.id（规格必须挂在一个商品下）',
  `spec_name` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '规格名，如：5斤装 / 大果',
  `spec_attrs` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '规格属性，如：净重2500g；果径75-80mm',
  `spec_weight` int DEFAULT NULL COMMENT '规格标重（克），用于缺重公示（可选）',
  `price` decimal(10,2) NOT NULL COMMENT '规格级售价',
  `original_price` decimal(10,2) DEFAULT NULL COMMENT '规格级划线价（可选）',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '规格状态：1-启用 0-停用',
  `sort` int NOT NULL DEFAULT '0' COMMENT '展示排序（升序）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_product_spec_name` (`product_id`,`spec_name`),
  KEY `idx_product_status` (`product_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品轻量规格表（库存与商品共享）';

-- order_item：规格快照（历史订单不受规格后续改名/删除影响）
SET @has_spec_id := (SELECT COUNT(*) FROM information_schema.COLUMNS
                     WHERE TABLE_SCHEMA = DATABASE()
                       AND TABLE_NAME = 'order_item'
                       AND COLUMN_NAME = 'spec_id');
SET @sql := IF(@has_spec_id = 0,
  'ALTER TABLE `order_item` ADD COLUMN `spec_id` bigint DEFAULT NULL COMMENT ''规格 product_spec.id（快照；空=未选规格）'' AFTER `product_id`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_spec_name := (SELECT COUNT(*) FROM information_schema.COLUMNS
                       WHERE TABLE_SCHEMA = DATABASE()
                         AND TABLE_NAME = 'order_item'
                         AND COLUMN_NAME = 'spec_name');
SET @sql := IF(@has_spec_name = 0,
  'ALTER TABLE `order_item` ADD COLUMN `spec_name` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT ''规格名（快照）'' AFTER `spec_id`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_spec_weight := (SELECT COUNT(*) FROM information_schema.COLUMNS
                         WHERE TABLE_SCHEMA = DATABASE()
                           AND TABLE_NAME = 'order_item'
                           AND COLUMN_NAME = 'spec_weight');
SET @sql := IF(@has_spec_weight = 0,
  'ALTER TABLE `order_item` ADD COLUMN `spec_weight` int DEFAULT NULL COMMENT ''规格标重（克，快照）'' AFTER `spec_name`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @has_spec_idx := (SELECT COUNT(*) FROM information_schema.STATISTICS
                      WHERE TABLE_SCHEMA = DATABASE()
                        AND TABLE_NAME = 'order_item'
                        AND INDEX_NAME = 'idx_spec');
SET @sql := IF(@has_spec_idx = 0,
  'ALTER TABLE `order_item` ADD KEY `idx_spec` (`spec_id`)',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
