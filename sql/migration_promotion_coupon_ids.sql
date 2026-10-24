-- ============================================================
-- 多券叠加：order 增加 coupon_ids（逗号分隔的多张券 id）
-- 幂等：加列用存储过程条件判断。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_promotion_coupon_ids.sql
-- ============================================================

USE fresh_ecommerce;

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS add_col_if_not_exists2(
  IN db  VARCHAR(64), IN tbl VARCHAR(64), IN col VARCHAR(64), IN def VARCHAR(255))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = db AND TABLE_NAME = tbl AND COLUMN_NAME = col
  ) THEN
    SET @sql = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN `', col, '` ', def);
    PREPARE stmt FROM @sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_col_if_not_exists2('fresh_ecommerce', 'order', 'coupon_ids',
  "VARCHAR(255) DEFAULT NULL COMMENT '使用的多张优惠券 user_coupon.id，逗号分隔'");

DROP PROCEDURE IF EXISTS add_col_if_not_exists2;
