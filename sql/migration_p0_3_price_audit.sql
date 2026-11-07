-- ============================================================
-- P0-3 价格变更审计 + 毛利护栏
--   product_price_log  每一次售价/划线价变更留一条：谁改的、什么时候、原价、新价、来源、来源单据。
--
-- 设计口径（对齐 docs/竞争力提升方案.md 3.4 P1 / 5 优先级表 P1 行）：
--   source=MANUAL          商家后台改价（MerchantConsoleController PUT /api/merchant/products/{id}）
--   source=DYNAMIC_PRICING 智能定价采纳建议（ref_id = discount_reminder.id，新价为折后生效价）
--   source=SECKILL         秒杀活动改价（预留）
--   source=BATCH_IMPORT    批量导入改价（预留）
--   同一价格（售价 + 划线价均未变化）重复保存不写日志，避免噪声；
--   old_price/new_price 允许 NULL：成本价尚未入库的新建商品或历史数据。
--
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行，写 USE 会在导入临时/克隆库时把目标改回主库。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p0_3_price_audit.sql
-- ============================================================

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `product_price_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id（改价归属，用于商家隔离与审计）',
  `old_price` decimal(10,2) DEFAULT NULL COMMENT '变更前售价（DYNAMIC_PRICING 场景为变更前生效价）',
  `new_price` decimal(10,2) DEFAULT NULL COMMENT '变更后售价（DYNAMIC_PRICING 场景为折后生效价）',
  `old_original_price` decimal(10,2) DEFAULT NULL COMMENT '变更前划线价',
  `new_original_price` decimal(10,2) DEFAULT NULL COMMENT '变更后划线价',
  `source` varchar(20) NOT NULL COMMENT 'MANUAL/DYNAMIC_PRICING/SECKILL/BATCH_IMPORT',
  `ref_id` bigint DEFAULT NULL COMMENT '来源业务单 id（如 discount_reminder.id）',
  `operator_id` bigint DEFAULT NULL COMMENT '操作人 user.id',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_product_time` (`product_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品价格变更审计日志（P0-3）';

SELECT COUNT(*) AS price_log_table_ready
  FROM information_schema.TABLES
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'product_price_log';
