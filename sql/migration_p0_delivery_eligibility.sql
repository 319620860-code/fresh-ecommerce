-- ============================================================
-- P0-2 半小时达口径统一：订单落「不可达原因码」
--   order.delivery_reason_code  VARCHAR(24) DEFAULT NULL
--     取值 NO_COORD / OUT_OF_RADIUS / CITY_UNSUPPORTED /
--          DISTRICT_UNSUPPORTED / OFF_HOURS / NO_RIDER
--     NULL = 未降级（含历史订单）
--
-- 背景：旧实现里半小时达由「城市是否开通 half_hour_supported」决定，门店半径与地址
-- 坐标是否齐全都没参与；地址缺坐标照样标 HALF_HOUR，超半径则整单抛错。统一口径后，
-- 不可达一律降级 STANDARD，原因码落在订单上，便于统计「降级原因分布」并复盘
-- 承诺 30 分钟却超时的订单到底卡在哪一环。
--
-- delivery_distance_km 列已存在（地理围栏/ETA 已在使用），本迁移不重复添加。
-- 幂等：先探测 information_schema，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行，写 USE 会在导入临时/克隆库时把目标改回主库。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p0_delivery_eligibility.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `delivery_reason_code` VARCHAR(24) DEFAULT NULL COMMENT ''半小时达不可达原因码：NO_COORD-缺坐标 OUT_OF_RADIUS-超半径 CITY_UNSUPPORTED-城市不支持 DISTRICT_UNSUPPORTED-区县冷链未覆盖 OFF_HOURS-非营业时段 NO_RIDER-无可用运力；NULL=未降级或历史订单'' AFTER `delivery_mode`',
  'SELECT ''skip order.delivery_reason_code exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'delivery_reason_code');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 降级原因分布按 (delivery_mode, delivery_reason_code, created_at) 聚合，补一条覆盖索引
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD INDEX `idx_delivery_eligibility` (`delivery_mode`, `delivery_reason_code`, `created_at`)',
  'SELECT ''skip idx_delivery_eligibility exists''')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND INDEX_NAME = 'idx_delivery_eligibility');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'delivery_reason_code';
