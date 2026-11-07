-- ============================================================
-- P1-D2 数据质量事件中心
--   统一承接 5 条规则：COORD_SWAPPED / HOURS_EMPTY / RADIUS_MISSING /
--   PRICE_BELOW_COST / SECKILL_STOCK_DIFF
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p1_d2_data_quality_event.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS `data_quality_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `domain` varchar(20) NOT NULL COMMENT '领域：STORE/PRODUCT/ORDER/PRICE/STOCK/DELIVERY/COMPETITOR',
  `rule_code` varchar(40) NOT NULL COMMENT '规则码：COORD_SWAPPED/HOURS_EMPTY/RADIUS_MISSING/PRICE_BELOW_COST/SECKILL_STOCK_DIFF',
  `severity` varchar(10) NOT NULL COMMENT '严重级别：BLOCK/WARN/INFO',
  `biz_key` varchar(80) NOT NULL COMMENT '业务键：如 merchant:12 / product:345 / seckill:7',
  `detail` varchar(500) DEFAULT NULL COMMENT '可读的问题详情',
  `status` varchar(12) NOT NULL DEFAULT 'OPEN' COMMENT '处理状态：OPEN/HANDLED/IGNORED',
  `handled_by` bigint DEFAULT NULL COMMENT '处理人 user.id',
  `handled_at` datetime DEFAULT NULL COMMENT '处理时间',
  `event_day` date NOT NULL COMMENT '事件归属日：同规则同业务键同日只落一条（幂等键）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '事件首次产生时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rule_biz_day` (`rule_code`, `biz_key`, `event_day`),
  KEY `idx_domain_status` (`domain`, `status`),
  KEY `idx_status_created` (`status`, `created_at`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据质量事件中心（P1-D2）';

-- 说明：方案原 DDL 的唯一键是 (rule_code, biz_key, created_at)，
-- 但 created_at 是秒级时间戳，无法实现「同日同键不重复插入」。
-- 这里保留方案的事件字段，另加 event_day 作为幂等键；created_at 仍记录真实产生时间。
