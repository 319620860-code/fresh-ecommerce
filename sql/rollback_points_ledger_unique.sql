-- ============================================================
-- 回滚 points_ledger.biz_no 唯一键
-- 只删除唯一索引，不恢复迁移时清理掉的重复流水；
-- 如需恢复，请从迁移前备份的 points_ledger_dup_bak 回灌。
-- ============================================================
SET NAMES utf8mb4;

USE fresh_ecommerce;

SET @idx := (SELECT COUNT(*) FROM information_schema.STATISTICS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'points_ledger'
               AND INDEX_NAME = 'uk_points_ledger_biz_no');
SET @sql := IF(@idx > 0,
  'ALTER TABLE points_ledger DROP INDEX uk_points_ledger_biz_no',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
