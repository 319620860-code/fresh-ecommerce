-- ============================================================
-- points_ledger.biz_no 唯一键迁移（唯一保留脚本）
-- 目的：绿积分回收由「先查后插」改为「插入失败即跳过」，需要 biz_no 全局唯一作为幂等闸门。
-- 说明：biz_no 可为空（历史数据/无业务单号的流水），MySQL 唯一索引允许多个 NULL，不影响这类行。
-- 合并说明：本脚本已吸收 migration_d11_points_unique.sql 的全部逻辑（按最小 id 去重、判存加唯一键、
-- 兼容已有同义唯一索引）；新环境只执行本脚本，旧脚本保留为占位说明、重复执行无副作用。
-- 执行时以当前连接的库为准（不再硬编码 USE fresh_ecommerce），便于在任意库名/备份库上复用。
-- 执行前请先备份；如需审计重复清单，放开下方注释的备份语句。
-- ============================================================
SET NAMES utf8mb4;

-- 0) 备份重复行（可选，按需取消注释）
-- CREATE TABLE points_ledger_dup_bak AS
--   SELECT * FROM points_ledger
--   WHERE biz_no IS NOT NULL
--     AND biz_no IN (SELECT biz_no FROM points_ledger
--                    WHERE biz_no IS NOT NULL
--                    GROUP BY biz_no HAVING COUNT(*) > 1);

-- 1) 清理存量重复：每个非空 biz_no 仅保留最小 id
--    重复行是历史「查→插」竞态产物（同一业务动作被重复记账），保留最早一条即可。
--    注意：本步骤只清理流水，不自动回冲已重复加减的积分余额；如需修正请人工复核。
DELETE p FROM points_ledger p
JOIN points_ledger q ON p.biz_no = q.biz_no AND p.id > q.id
WHERE p.biz_no IS NOT NULL;

-- 2) 幂等添加唯一键
--    按「列」而非「索引名」判定：库中可能已有 migration_d11_points_unique.sql 建的
--    uk_points_bizno 或手工建的其他同名语义唯一键；只要 biz_no 已被单列唯一索引覆盖，
--    就不再重复创建（MySQL 8 对重复索引会报 1831 弃用告警，未来版本将禁止）。
SET @idx := (SELECT COUNT(*) FROM (
               SELECT INDEX_NAME FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'points_ledger'
                 AND NON_UNIQUE = 0
               GROUP BY INDEX_NAME
               HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'biz_no'
             ) x);
SET @sql := IF(@idx = 0,
  'ALTER TABLE points_ledger ADD UNIQUE KEY uk_points_ledger_biz_no (biz_no)',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
