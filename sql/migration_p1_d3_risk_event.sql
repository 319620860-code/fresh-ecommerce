-- ============================================================
-- P1-D3 风控事件表（秒杀 / 领券拦截留痕）
--   1) 新增 risk_event：记录场景、主体、命中规则、证据与决策
--   2) 索引支撑「按场景 + 时间」「按主体」「按规则 + 时间」三类查询
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p1_d3_risk_event.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS `risk_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `scene` varchar(24) NOT NULL COMMENT '场景：SECKILL/COUPON_CLAIM/LOGIN/REGISTER',
  `subject_type` varchar(12) NOT NULL COMMENT '主体类型：USER/DEVICE/IP',
  `subject_id` varchar(64) NOT NULL COMMENT '主体标识：user_id/device_id/IP',
  `rule_code` varchar(40) NOT NULL COMMENT '命中的规则编码',
  `evidence` varchar(500) DEFAULT NULL COMMENT '命中证据（计数、阈值、关联业务 id 等）',
  `decision` varchar(12) NOT NULL COMMENT '决策：PASS/REJECT/REVIEW',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_scene_time` (`scene`, `created_at`),
  KEY `idx_subject` (`subject_type`, `subject_id`),
  KEY `idx_rule_time` (`rule_code`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='风控事件表：拦截与放行留痕，支撑反刷效果查询与统计';
