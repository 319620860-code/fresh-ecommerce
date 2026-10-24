-- 配送地图（论文 4.4 地理围栏 + 骑手调度可视化）：order 增加 address_id，
-- 供订单详情页 Leaflet 地图精确取到收货地址坐标。
-- 幂等：已存在列则忽略（MySQL 无 IF NOT EXISTS，用 information_schema 预处理语句）。

SET @col_exists = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'address_id'
);
SET @ddl = IF(@col_exists = 0,
  'ALTER TABLE `order` ADD COLUMN address_id BIGINT NULL COMMENT ''收货地址 id（配送地图用）'' AFTER merchant_id',
  'SELECT ''address_id already exists'' AS msg'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 回填历史订单：按 user + 收货人 + 电话匹配 address 表（坐标精确到下单时地址）
UPDATE `order` o
JOIN address a ON a.user_id = o.user_id
  AND a.receiver = o.receiver_name
  AND a.phone = o.receiver_phone
SET o.address_id = a.id
WHERE o.address_id IS NULL;
