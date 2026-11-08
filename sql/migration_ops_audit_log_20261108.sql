-- 操作审计日志：危险操作（商家审核、账号启禁、活动改价改库存、退款审核等）的统一留痕表。
-- 只追加不修改；五项口径：操作人、时间、操作前后值、来源(scene)、原因(reason)。
CREATE TABLE IF NOT EXISTS `ops_audit_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `scene` VARCHAR(64) NOT NULL COMMENT '操作场景/来源，如 MERCHANT_AUDIT、ACTIVITY_UPDATE',
  `target` VARCHAR(128) DEFAULT NULL COMMENT '操作对象，如 merchant#12、SECKILL#88',
  `before_value` TEXT COMMENT '操作前值（JSON 快照）',
  `after_value` TEXT COMMENT '操作后值（JSON 快照）',
  `detail` VARCHAR(500) DEFAULT NULL COMMENT '人类可读说明',
  `payload` TEXT COMMENT '附加上下文（JSON）',
  `reason` VARCHAR(255) DEFAULT NULL COMMENT '操作原因/备注',
  `operator_id` BIGINT DEFAULT NULL COMMENT '操作人 user.id',
  `operator_name` VARCHAR(64) DEFAULT NULL COMMENT '操作人展示名快照',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
  PRIMARY KEY (`id`),
  KEY `idx_ops_audit_scene_time` (`scene`, `created_at`),
  KEY `idx_ops_audit_operator` (`operator_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台操作审计日志（只追加）';
