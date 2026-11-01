-- ============================================================
-- 骑手运力升级（对标竞品：并单调度 + 服务半径 + 骑手在线状态 + 骑手登录账号）
--   rider.max_load            同时在途单上限：1 名骑手一趟可承载多单（并单），
--                             原实现为硬编码「一人一单」，与即时配送的成本模型相反
--   rider.service_radius_km   骑手服务半径：超出半径的收货地址不参与派单（微网格口径）
--   rider.user_id             骑手登录账号（user.role=RIDER），支撑骑手端接单/取货/送达/位置上报
--   rider.status              取值扩展：IDLE-在线可派 / DISPATCHED-占用中 / OFFLINE-未上线
-- 幂等：加列与改注释均先探测 information_schema，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d16_rider_capacity.sql
-- ============================================================

USE fresh_ecommerce;

-- 1) max_load
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `rider` ADD COLUMN `max_load` INT NOT NULL DEFAULT 3 COMMENT ''同时在途单上限（并单容量），1 表示一人一单''',
  'SELECT ''skip rider.max_load exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'rider' AND COLUMN_NAME = 'max_load');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 2) service_radius_km
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `rider` ADD COLUMN `service_radius_km` DECIMAL(5,2) NOT NULL DEFAULT 3.00 COMMENT ''骑手服务半径(km)：收货地址超出该半径不参与派单''',
  'SELECT ''skip rider.service_radius_km exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'rider' AND COLUMN_NAME = 'service_radius_km');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 3) user_id（骑手登录账号外键，逻辑关联 user.id，本库无外键约束）
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `rider` ADD COLUMN `user_id` BIGINT DEFAULT NULL COMMENT ''骑手登录账号 user.id（role=RIDER）''',
  'SELECT ''skip rider.user_id exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'rider' AND COLUMN_NAME = 'user_id');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 4) 索引：按容量与半径筛候选
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `rider` ADD KEY `idx_merchant_status` (`merchant_id`, `status`)',
  'SELECT ''skip idx_merchant_status exists''')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'rider' AND INDEX_NAME = 'idx_merchant_status');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 5) 状态位取值说明（无枚举约束，仅更正注释）
ALTER TABLE `rider`
  MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'IDLE'
  COMMENT '状态：IDLE-在线可派 DISPATCHED-占用中 OFFLINE-未上线（骑手端自报）';

-- 6) 演示口径：现有种子骑手放开为可并单（一人 3 单），并按姓名分档体现差异
UPDATE `rider` SET `max_load` = 3 WHERE `max_load` IS NULL OR `max_load` < 3;
