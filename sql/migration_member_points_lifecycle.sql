-- ============================================================
-- 会员资产「约束半程」（P2-4）：
--   points_ledger 增加 expire_at（积分到期时间）与 expired（是否已过期核销）
--   存量 EARN 流水按 created_at + 365 天回填，保证老数据也能被过期任务接管
-- 幂等：加列/加索引均先探测 information_schema，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_member_points_lifecycle.sql
-- ============================================================

USE fresh_ecommerce;

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS add_col_if_not_exists4(
  IN db  VARCHAR(64), IN tbl VARCHAR(64), IN col VARCHAR(64), IN def VARCHAR(255))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = db AND TABLE_NAME = tbl AND COLUMN_NAME = col
  ) THEN
    SET @sql = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN `', col, '` ', def);
    PREPARE stmt FROM @sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_col_if_not_exists4('fresh_ecommerce', 'points_ledger', 'expire_at',
  "DATETIME DEFAULT NULL COMMENT '积分到期时间（仅 EARN 流水，NULL=永久有效）'");
CALL add_col_if_not_exists4('fresh_ecommerce', 'points_ledger', 'expired',
  "TINYINT NOT NULL DEFAULT 0 COMMENT '是否已过期核销：1-是 0-否（幂等闸门）'");

-- 索引：过期任务按 (expired, expire_at) 扫描；幂等探测后创建
SET @idx_exists = (
  SELECT COUNT(1) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'points_ledger'
    AND INDEX_NAME = 'idx_expire'
);
SET @ddl = IF(@idx_exists = 0,
  'ALTER TABLE `points_ledger` ADD INDEX `idx_expire` (`expired`, `expire_at`)',
  'SELECT 1');
PREPARE stmt2 FROM @ddl;
EXECUTE stmt2;
DEALLOCATE PREPARE stmt2;

-- 存量 EARN 流水回填到期时间（已是 NULL 的才补，避免覆盖已配置值）
UPDATE points_ledger
SET expire_at = DATE_ADD(created_at, INTERVAL 365 DAY)
WHERE change_type = 'EARN' AND expire_at IS NULL;

DROP PROCEDURE IF EXISTS add_col_if_not_exists4;
