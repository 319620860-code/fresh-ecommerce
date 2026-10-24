-- 冷链温度记录绑定订单/运单（全程温控追溯可下钻到具体订单）
-- 同时修复 temperature_record 历史遗留的乱码注释（早期建表编码问题）
USE fresh_ecommerce;

-- 1) 订单增加冷链运单号（仅冷链订单生成）
SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'waybill_no') = 0,
    'ALTER TABLE `order` ADD COLUMN waybill_no VARCHAR(64) NULL COMMENT ''冷链运单号（仅冷链订单）''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2) 温度记录增加订单/运单绑定
SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'temperature_record' AND COLUMN_NAME = 'order_id') = 0,
    'ALTER TABLE temperature_record ADD COLUMN order_id BIGINT NULL COMMENT ''绑定订单 order.id（在途采样/追溯用，仓储级采样为空）''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'temperature_record' AND COLUMN_NAME = 'waybill_no') = 0,
    'ALTER TABLE temperature_record ADD COLUMN waybill_no VARCHAR(64) NULL COMMENT ''冷链运单号（与 order.waybill_no 对齐）''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3) 索引（按订单/运单追溯）
SET @sql = IF((SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'temperature_record' AND INDEX_NAME = 'idx_order') = 0,
    'ALTER TABLE temperature_record ADD INDEX idx_order (order_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'temperature_record' AND INDEX_NAME = 'idx_waybill') = 0,
    'ALTER TABLE temperature_record ADD INDEX idx_waybill (waybill_no)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4) 修正历史乱码注释（只改注释，不动类型与数据）
ALTER TABLE temperature_record
    MODIFY COLUMN `merchant_id` BIGINT NOT NULL COMMENT '商家 merchant.id',
    MODIFY COLUMN `temp` DECIMAL(5,1) NOT NULL COMMENT '实测温度（℃）',
    COMMENT = '温度记录（模拟 IoT 探针采样，出库前超温拦截依据）';

-- 5) 存量已发货冷链订单补运单号（幂等），便于历史订单也能看到温控追溯
UPDATE `order`
SET waybill_no = CONCAT('CC', order_no)
WHERE delivery_type = 'COLD_CHAIN'
  AND waybill_no IS NULL
  AND status IN ('SHIPPED', 'DELIVERED', 'COMPLETED');
