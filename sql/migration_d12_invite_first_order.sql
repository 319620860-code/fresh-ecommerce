-- D12 邀请奖励改为「好友首单支付后到账」：新增 rewarded 标记（历史关系默认已发，避免追溯补发）
-- 幂等：按列判存后追加，重复执行不再产生 1060 重复列告警。
SET NAMES utf8mb4;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'invite_record' AND COLUMN_NAME = 'rewarded');
SET @sql := IF(@has = 0,
  'ALTER TABLE `invite_record` ADD COLUMN `rewarded` TINYINT NOT NULL DEFAULT 1 COMMENT ''奖励是否已发放：0 待首单 1 已发/历史'' AFTER `code`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
