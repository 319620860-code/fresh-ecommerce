-- ============================================================
-- 迁移：秒杀/预售「每人限购 N 件（N>1）」支持
-- 背景：seckill_order / presale_order 原唯一键 uk_activity_user(activity_id, user_id)
--       与 limit_per_user > 1 根本冲突——用户第 2 次抢购/预约必然撞键失败。
-- 方案：唯一键降级为 (activity_id, user_id, order_id) 复合唯一键，
--       并补普通索引 idx_activity_user 保住查询性能；「限购 N 件」由服务层校验。
--
-- 幂等：仅当旧唯一键 uk_activity_user 仍存在时才重新装键（可重复执行）。
-- 全新库直接执行 schema.sql 即可（已含 uk_activity_user_order）。
-- 回滚：把 uk_activity_user_order 换回 uk_activity_user。
-- ============================================================
USE fresh_ecommerce;

-- ---------- 秒杀订单表 ----------
SET @old_seckill := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'seckill_order' AND INDEX_NAME = 'uk_activity_user'
);
SET @sql := IF(@old_seckill > 0,
  'ALTER TABLE seckill_order
     DROP INDEX uk_activity_user,
     ADD UNIQUE KEY uk_activity_user_order (activity_id, user_id, order_id),
     ADD INDEX idx_activity_user (activity_id, user_id)',
  'SELECT ''seckill_order already migrated'' AS msg');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 预售订单表 ----------
SET @old_presale := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'presale_order' AND INDEX_NAME = 'uk_activity_user'
);
SET @sql := IF(@old_presale > 0,
  'ALTER TABLE presale_order
     DROP INDEX uk_activity_user,
     ADD UNIQUE KEY uk_activity_user_order (activity_id, user_id, order_id),
     ADD INDEX idx_activity_user (activity_id, user_id)',
  'SELECT ''presale_order already migrated'' AS msg');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
