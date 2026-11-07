-- ============================================================
-- P3-C3 订单行优惠归属快照
--
-- 问题：订单行只有成交价，说不清这笔成交价到底是什么优惠带来的
--       （会员价 / 优惠券 / 秒杀活动价 / 临期折扣），售后对账与毛利复盘无法定位到行。
--
-- 方案：
--   1) order_item 增加三个归属快照列：
--        discount_amount  本行优惠抵扣合计（会员价 + 临期 + 券 + 秒杀；不含积分，积分仍在订单级）
--        promo_type       主驱动优惠类型：NONE / MEMBER / COUPON / SECKILL / NEAR_EXPIRY
--        promo_ref_id     来源单据 id：NEAR_EXPIRY→discount_reminder.id，COUPON→user_coupon.id；
--                         会员价/秒杀价无单号可指，为 NULL
--   2) 新增 order_item_promo 明细表：一行可叠加多种优惠，逐项记录类型、来源单据与抵扣金额；
--      order_item 上的三列是多优惠叠加后的「主驱动 + 合计」摘要，供列表页/对账快速筛选。
--
-- 幂等：先探测 information_schema / CREATE TABLE IF NOT EXISTS，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行，避免把目标改回主库。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p3_c3_order_item_promo.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order_item` ADD COLUMN `discount_amount` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT ''本行优惠抵扣合计（会员价+临期+券+秒杀，不含积分）'' AFTER `price`',
  'SELECT ''skip order_item.discount_amount exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_item' AND COLUMN_NAME = 'discount_amount');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order_item` ADD COLUMN `promo_type` VARCHAR(20) NOT NULL DEFAULT ''NONE'' COMMENT ''主驱动优惠类型：NONE/MEMBER/COUPON/SECKILL/NEAR_EXPIRY'' AFTER `discount_amount`',
  'SELECT ''skip order_item.promo_type exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_item' AND COLUMN_NAME = 'promo_type');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order_item` ADD COLUMN `promo_ref_id` BIGINT DEFAULT NULL COMMENT ''来源单据 id：NEAR_EXPIRY→discount_reminder.id，COUPON→user_coupon.id；MEMBER/SECKILL 无单据可指，为 NULL'' AFTER `promo_type`',
  'SELECT ''skip order_item.promo_ref_id exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_item' AND COLUMN_NAME = 'promo_ref_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order_item` ADD KEY `idx_promo_type` (`promo_type`)',
  'SELECT ''skip order_item.idx_promo_type exists''')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_item' AND INDEX_NAME = 'idx_promo_type');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

CREATE TABLE IF NOT EXISTS `order_item_promo` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_item_id` bigint NOT NULL COMMENT '订单行 order_item.id',
  `promo_type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '优惠类型：MEMBER/COUPON/SECKILL/NEAR_EXPIRY',
  `promo_ref_id` bigint DEFAULT NULL COMMENT '来源单据 id（无单据可指时为 NULL）',
  `discount_amount` decimal(10,2) NOT NULL DEFAULT 0.00 COMMENT '该类型在本行的抵扣金额',
  `sort_no` int NOT NULL DEFAULT 0 COMMENT '同一行内的展示顺序',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_order_item` (`order_item_id`),
  KEY `idx_order` (`order_id`),
  KEY `idx_promo_type` (`promo_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单行逐项优惠归属明细（P3-C3）';

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'order_item'
    AND COLUMN_NAME IN ('discount_amount', 'promo_type', 'promo_ref_id');
