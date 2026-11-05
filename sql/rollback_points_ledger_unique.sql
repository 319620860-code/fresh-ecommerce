-- ============================================================
-- 回滚 points_ledger.biz_no 唯一键
-- 合并后兼容两个历史索引名：uk_points_ledger_biz_no（新脚本）与 uk_points_bizno（D11 旧脚本）。
-- 按「单列唯一索引且列名为 biz_no」探测后删除，不依赖具体索引名，可在两者任一存在时生效。
-- 只删除唯一索引，不恢复迁移时清理掉的重复流水；
-- 如需恢复，请从迁移前备份的 points_ledger_dup_bak 回灌。
-- ============================================================
SET NAMES utf8mb4;

SET @idx := (SELECT INDEX_NAME FROM (
               SELECT INDEX_NAME FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'points_ledger'
                 AND NON_UNIQUE = 0
               GROUP BY INDEX_NAME
               HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'biz_no'
               LIMIT 1
             ) x);
SET @sql := IF(@idx IS NULL,
  'SELECT 1',
  CONCAT('ALTER TABLE points_ledger DROP INDEX `', @idx, '`'));
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
