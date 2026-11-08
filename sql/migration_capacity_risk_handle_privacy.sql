-- ============================================================
-- 运力风险处置留痕 + 隐私明文查看审计
--
-- 1) order 追加四列（运营主动干预的落点，不改配送模式/承诺时间/订单状态）：
--      capacity_risk_handled_at      DATETIME     处置时间；非空即移出风险清单
--      capacity_risk_handled_action  VARCHAR(32)  ASSIGN_RIDER / CONTACT_MERCHANT / MARK_HANDLED
--      capacity_risk_handled_remark  VARCHAR(200) 处置备注
--      capacity_risk_contacted_at    DATETIME     最近一次联系商家的时间
--
-- 2) 新建 privacy_audit_log：收货人/风控主体的明文查看必须留痕（谁、何时、看哪条、为什么）。
--
-- 幂等：列/索引先探测 information_schema，表用 IF NOT EXISTS，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_capacity_risk_handle_privacy.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk_handled_at` DATETIME DEFAULT NULL COMMENT ''运力风险处置时间；非空即移出风险清单'' AFTER `capacity_risk_at`',
  'SELECT ''skip order.capacity_risk_handled_at exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk_handled_at');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk_handled_action` VARCHAR(32) DEFAULT NULL COMMENT ''处置动作：ASSIGN_RIDER/CONTACT_MERCHANT/MARK_HANDLED'' AFTER `capacity_risk_handled_at`',
  'SELECT ''skip order.capacity_risk_handled_action exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk_handled_action');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk_handled_remark` VARCHAR(200) DEFAULT NULL COMMENT ''运力风险处置备注'' AFTER `capacity_risk_handled_action`',
  'SELECT ''skip order.capacity_risk_handled_remark exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk_handled_remark');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `capacity_risk_contacted_at` DATETIME DEFAULT NULL COMMENT ''最近一次联系商家的时间'' AFTER `capacity_risk_handled_remark`',
  'SELECT ''skip order.capacity_risk_contacted_at exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'capacity_risk_contacted_at');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

CREATE TABLE IF NOT EXISTS `privacy_audit_log` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT,
  `scene`         VARCHAR(32)  NOT NULL COMMENT '明文场景：RISK_EVENT / ORDER',
  `target`        VARCHAR(64)  NOT NULL COMMENT '目标标识：riskEvent#<id> / order#<orderNo>',
  `reason`        VARCHAR(200) DEFAULT NULL COMMENT '查看原因',
  `operator_id`   BIGINT       DEFAULT NULL COMMENT '操作人 user.id',
  `operator_name` VARCHAR(64)  DEFAULT NULL COMMENT '操作人展示名快照',
  `created_at`    DATETIME     NOT NULL COMMENT '查看时间',
  PRIMARY KEY (`id`),
  KEY `idx_privacy_audit_created` (`created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '隐私明文查看审计日志';

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order'
    AND COLUMN_NAME IN ('capacity_risk_handled_at', 'capacity_risk_handled_action',
                        'capacity_risk_handled_remark', 'capacity_risk_contacted_at');
