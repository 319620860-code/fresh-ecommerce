-- 会员定向发券：优惠券模板支持会员等级门槛（0=全部用户 2=银卡及以上 3=金卡及以上）
-- 幂等：按列判存后追加，重复执行不再产生 1060 重复列告警。
SET NAMES utf8mb4;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'coupon_template' AND COLUMN_NAME = 'member_level_id');
SET @sql := IF(@has = 0,
  'ALTER TABLE coupon_template ADD COLUMN member_level_id INT NOT NULL DEFAULT 0 COMMENT ''会员等级定向：0-全部 2-银卡及以上 3-金卡及以上'' AFTER scope',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
