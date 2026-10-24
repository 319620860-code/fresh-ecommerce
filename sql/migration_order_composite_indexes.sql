-- ============================================================
-- 迁移：order 表补复合索引（慢查询治理，2026-10-18 第五轮）
-- 背景：全量排查查询路径与索引覆盖度，发现两处高频查询缺复合索引：
--   1) OrderTimeoutTask 每分钟执行
--      WHERE status='CREATED' AND created_at < 截止时间
--      —— 原只有单列 idx_status / idx_created，只能二选一，另一个回表过滤
--   2) 用户订单列表 WHERE user_id=? ORDER BY created_at DESC LIMIT n
--      —— 原 idx_user 单列，需额外 filesort
-- 修复：补 (status, created_at) 与 (user_id, created_at) 复合索引，
--      前者同时覆盖等值+范围，后者直接消除排序。
-- 幂等：已存在则跳过。
-- ============================================================

SET @exist_status_created := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'order' AND index_name = 'idx_status_created'
);
SET @sql_status_created := IF(
  @exist_status_created = 0,
  'ALTER TABLE `order` ADD INDEX idx_status_created (status, created_at)',
  'SELECT "idx_status_created already exists" AS msg'
);
PREPARE stmt FROM @sql_status_created;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @exist_user_created := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'order' AND index_name = 'idx_user_created'
);
SET @sql_user_created := IF(
  @exist_user_created = 0,
  'ALTER TABLE `order` ADD INDEX idx_user_created (user_id, created_at)',
  'SELECT "idx_user_created already exists" AS msg'
);
PREPARE stmt FROM @sql_user_created;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
