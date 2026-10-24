-- ============================================================
-- 迁移：采购模块第一批增强（作废 / 退货 / 唯一索引 / 复合索引）
-- 背景：
--   1) 采购单新增 CANCELLED（作废）状态与退货能力，需记录累计退货量 returned_qty；
--   2) purchase_no 此前无唯一约束（仅靠「毫秒+4位随机」降低撞号概率），
--      数据库层无兜底，补 UNIQUE KEY 彻底防止重复单号；
--   3) 商家端采购列表固定查询形态为
--      WHERE merchant_id=? [AND status=?] ORDER BY created_at DESC
--      —— 原 idx_merchant 单列索引，status 过滤与排序都需回表/额外处理，
--      补 (merchant_id, status, created_at) 复合索引同时覆盖等值+排序。
-- 幂等：均已做存在性判断，可重复执行。
-- 注意：建唯一索引前会先输出重复单号数量；若 >0 需先人工清理重复数据，
--       否则 ALTER 会报 Duplicate entry。
-- ============================================================

-- 0. 重复单号预检（不自动清理，仅提示）
SELECT COUNT(*) AS dup_purchase_no FROM (
  SELECT purchase_no FROM `purchase_order` GROUP BY purchase_no HAVING COUNT(*) > 1
) t;

-- 1. returned_qty 列（采购退货累计量）
SET @exist_col := (
  SELECT COUNT(*) FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'purchase_order' AND column_name = 'returned_qty'
);
SET @sql_col := IF(
  @exist_col = 0,
  'ALTER TABLE `purchase_order` ADD COLUMN `returned_qty` int NOT NULL DEFAULT ''0'' COMMENT ''累计已退货数量（≤ quantity）'' AFTER `quantity`',
  'SELECT "returned_qty already exists" AS msg'
);
PREPARE stmt FROM @sql_col;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2. purchase_no 唯一索引
SET @exist_uk := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'purchase_order' AND index_name = 'uk_purchase_no'
);
SET @sql_uk := IF(
  @exist_uk = 0,
  'ALTER TABLE `purchase_order` ADD UNIQUE KEY uk_purchase_no (purchase_no)',
  'SELECT "uk_purchase_no already exists" AS msg'
);
PREPARE stmt FROM @sql_uk;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. 复合索引 (merchant_id, status, created_at)
SET @exist_idx := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'purchase_order' AND index_name = 'idx_merchant_status_created'
);
SET @sql_idx := IF(
  @exist_idx = 0,
  'ALTER TABLE `purchase_order` ADD INDEX idx_merchant_status_created (merchant_id, status, created_at)',
  'SELECT "idx_merchant_status_created already exists" AS msg'
);
PREPARE stmt FROM @sql_idx;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
