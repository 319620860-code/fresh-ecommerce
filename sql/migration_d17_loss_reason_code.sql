-- ============================================================
-- 报损原因结构化（对标竞品：损耗结构表驱动"改哪一环"）
--   stock_log.reason_code   报损原因码，取值 INCOMING_QUALITY / STORAGE /
--                           SLOW_SHELF / OVER_ORDER / CUSTOMER；NULL 表示历史流水
--                           或系统自动报废（聚合时单列"未标注原因"，不混进五类）
--
-- 背景：此前报损原因只有自由文本 remark，能统计"损耗了多少"，出不了"损耗为什么发生"，
-- 损耗治理闭环停在统计层。竞品做法是报损时选原因 → 出损耗结构表 → 按占比最高的原因
-- 决定改订货参数、找供应商还是调陈列动线。
--
-- 幂等：先探测 information_schema，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行，写 USE 会在导入临时/克隆库时把目标改回主库。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d17_loss_reason_code.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `stock_log` ADD COLUMN `reason_code` VARCHAR(20) DEFAULT NULL COMMENT ''报损原因码：INCOMING_QUALITY-来货质量 STORAGE-仓储问题 SLOW_SHELF-陈列滞销 OVER_ORDER-订货过量 CUSTOMER-顾客损耗；NULL=历史流水未标注'' AFTER `remark`',
  'SELECT ''skip stock_log.reason_code exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_log' AND COLUMN_NAME = 'reason_code');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 聚合按原因分桶时按 (merchant_id, biz_type, created_at) 过滤，补一条覆盖索引
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `stock_log` ADD INDEX `idx_loss_scan` (`merchant_id`, `biz_type`, `created_at`)',
  'SELECT ''skip idx_loss_scan exists''')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_log' AND INDEX_NAME = 'idx_loss_scan');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_log' AND COLUMN_NAME = 'reason_code';
