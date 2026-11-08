-- ============================================================
-- 并发/性能专项：库存流水分页索引（幂等）
--
-- 背景：商家中心库存流水分页查询按 merchant_id 过滤、created_at DESC, id DESC 排序。
--       仅有 idx_merchant(merchant_id) 时，MySQL 需把该商家的全部流水取出后 filesort；
--       压测中 30 万行下单页 1.6~2.2s、10 并发深页 p50 9.3s，直接拖慢连接池占用时间。
-- 方案：新增 (merchant_id, created_at) 联合索引，让排序走索引顺序（反向扫描），
--       分页只回表读取当页行，深分页不再随 offset 线性劣化。
-- 幂等：先判存再建索引；只加索引，不改表结构与数据。
-- 回滚（默认注释，需人工执行）：
-- ALTER TABLE stock_log DROP INDEX idx_merchant_time;
-- ============================================================
SET NAMES utf8mb4;
USE fresh_ecommerce;

SET @idx := (SELECT COUNT(*) FROM information_schema.STATISTICS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'stock_log'
               AND INDEX_NAME = 'idx_merchant_time');
SET @sql := IF(@idx = 0,
  'ALTER TABLE `stock_log` ADD INDEX `idx_merchant_time` (`merchant_id`, `created_at`)',
  'SELECT ''stock_log.idx_merchant_time already exists'' AS notice');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
