-- ============================================================
-- P2 秒杀库存对账日报
--   1) seckill_activity 增加「投放初始库存」列，作为对账基线。
--      秒杀库存 seckill_stock 是「剩余」，没有初始值就无法判断跑冒滴漏；
--      该列只在首次对账时回填一次，之后不再随扣减变化。
--   2) 历史活动回填：初始库存 = 当前剩余 + 成功参与条数（每次抢购 1 件）。
-- 幂等：列按存在性判定后再追加；回填只处理 initial_stock IS NULL 的行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p2_seckill_reconcile.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE()
               AND TABLE_NAME = 'seckill_activity'
               AND COLUMN_NAME = 'initial_stock');
SET @sql := IF(@has = 0,
  'ALTER TABLE `seckill_activity` ADD COLUMN `initial_stock` int DEFAULT NULL COMMENT ''投放初始库存（对账基线；首次对账自动回填）'' AFTER `seckill_stock`',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 回填历史活动：seckill_stock 为剩余，seckill_order 的每条记录对应 1 件成交
UPDATE `seckill_activity`
SET `initial_stock` = COALESCE(`seckill_stock`, 0) + (
  SELECT COUNT(*) FROM `seckill_order` so WHERE so.`activity_id` = `seckill_activity`.`id`
)
WHERE `initial_stock` IS NULL;

-- 说明：对账结果不新建报表表，统一写 data_quality_event（rule_code=SECKILL_STOCK_DIFF，
-- biz_key=seckill-reconcile:{activityId}），由 uk_rule_biz_day 保证「同活动同日只一条」。
