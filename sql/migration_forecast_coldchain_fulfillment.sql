-- ============================================================
-- 鲜达生鲜 · 论文「不足与展望」四大深化方向 数据库迁移脚本
-- 对应：预测因子融合(4.1) / 补货ABC+ROP(4.2) / 冷链多温区+IoT(4.3) / 履约地理围栏+骑手调度(4.4)
--
-- 幂等：每个 ADD COLUMN 均先查 information_schema，新表用 CREATE TABLE IF NOT EXISTS，
--       回填数据均带 WHERE ... IS NULL / NOT EXISTS 条件 —— 可重复执行。
--       全新库直接执行 schema.sql 即可（已含下列全部新表/新列）。
-- ============================================================

-- 自带字符集声明：本文件用中文字面量做 LIKE 匹配 / 写入名称，连接字符集不对时
-- MySQL 不报错、只是匹配不到（静默 0 行）或写进乱码。
SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- 4.2 补货：无需新增表，仅复用既有 product 字段 ----------

-- ---------- 4.3 冷链多温区：product 增加 temp_zone ----------
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'product' AND COLUMN_NAME = 'temp_zone');
SET @sql := IF(@c = 0,
  'ALTER TABLE product ADD COLUMN temp_zone VARCHAR(20) DEFAULT NULL COMMENT ''存储温区（论文4.3多温区）：COLD-冷藏0~4℃ FROZEN-冷冻≤-18℃ NORMAL-常温 AMBIENT'' AFTER cold_chain_required',
  'SELECT ''temp_zone already exists'' AS msg');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4.3 温度记录表（模拟 IoT 探针采样 + 超温拦截依据）
CREATE TABLE IF NOT EXISTS temperature_record (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    product_id   BIGINT        NOT NULL COMMENT '商品 product.id',
    merchant_id  BIGINT        NOT NULL COMMENT '商家 merchant.id',
    zone         VARCHAR(20)   NOT NULL COMMENT '采样时温区：COLD/FROZEN/NORMAL/AMBIENT',
    temp         DECIMAL(5, 1) NOT NULL COMMENT '实测温度（℃）',
    source       VARCHAR(20)   NOT NULL DEFAULT 'IOT_MOCK' COMMENT '数据来源：IOT_MOCK-模拟探针 MANUAL-人工录入',
    status       VARCHAR(10)   NOT NULL DEFAULT 'OK' COMMENT 'OK-正常 WARN-超温',
    recorded_at  DATETIME      NOT NULL COMMENT '采样时间',
    created_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_product (product_id),
    KEY idx_merchant (merchant_id),
    KEY idx_recorded (recorded_at)
) ENGINE = InnoDB COMMENT = '温度记录表（模拟 IoT 探针采样，出库前超温拦截依据）';

-- ---------- 4.4 履约地理围栏 + 骑手调度 ----------
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'merchant' AND COLUMN_NAME = 'latitude');
SET @sql := IF(@c = 0,
  'ALTER TABLE merchant
     ADD COLUMN latitude           DECIMAL(9, 6) DEFAULT NULL COMMENT ''门店纬度（地理围栏/骑手调度，论文4.4）'' AFTER business_end,
     ADD COLUMN longitude          DECIMAL(9, 6) DEFAULT NULL COMMENT ''门店经度'' AFTER latitude,
     ADD COLUMN delivery_radius_km DECIMAL(6, 2) DEFAULT NULL COMMENT ''配送半径(km)：收货地址超出则被地理围栏拦截'' AFTER longitude',
  'SELECT ''merchant coords already exist'' AS msg');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'address' AND COLUMN_NAME = 'latitude');
SET @sql := IF(@c = 0,
  'ALTER TABLE address
     ADD COLUMN latitude  DECIMAL(9, 6) DEFAULT NULL COMMENT ''收货地址纬度（地理围栏/骑手调度，论文4.4）'' AFTER in_cold_zone,
     ADD COLUMN longitude DECIMAL(9, 6) DEFAULT NULL COMMENT ''收货地址经度'' AFTER latitude',
  'SELECT ''address coords already exist'' AS msg');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'delivery_distance_km');
SET @sql := IF(@c = 0,
  'ALTER TABLE `order`
     ADD COLUMN delivery_distance_km DECIMAL(8, 2) DEFAULT NULL COMMENT ''配送直线距离(km)：门店→收货地址'' AFTER expected_arrival_time,
     ADD COLUMN eta_minutes          INT           DEFAULT NULL COMMENT ''预计送达时长(分钟)：简化ETA'' AFTER delivery_distance_km,
     ADD COLUMN rider_id             BIGINT        DEFAULT NULL COMMENT ''调度骑手 id（就近匹配）'' AFTER eta_minutes,
     ADD COLUMN rider_name           VARCHAR(50)   DEFAULT NULL COMMENT ''调度骑手名称'' AFTER rider_id',
  'SELECT ''order dispatch cols already exist'' AS msg');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 骑手表（模拟运力池）
CREATE TABLE IF NOT EXISTS rider (
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    merchant_id BIGINT        NOT NULL COMMENT '所属商家 merchant.id（运力归属）',
    name        VARCHAR(50)   NOT NULL COMMENT '骑手姓名',
    phone       VARCHAR(20)   DEFAULT NULL COMMENT '联系电话',
    latitude    DECIMAL(9, 6) DEFAULT NULL COMMENT '当前纬度',
    longitude   DECIMAL(9, 6) DEFAULT NULL COMMENT '当前经度',
    status      VARCHAR(20)   NOT NULL DEFAULT 'IDLE' COMMENT '状态：IDLE-空闲 DISPATCHED-已派单',
    created_at  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_merchant (merchant_id),
    KEY idx_status (status)
) ENGINE = InnoDB COMMENT = '骑手表（模拟运力池，下单时就近调度）';

-- ============================================================
-- 演示数据回填（幂等：仅在对应字段为空时执行）
-- ============================================================

-- 4.3 温区回填：按 freshness_level 推导 temp_zone（FROZEN→FROZEN，COLD→COLD，其余→NORMAL）
UPDATE product
SET temp_zone = CASE
    WHEN freshness_level = 'FROZEN' THEN 'FROZEN'
    WHEN freshness_level = 'COLD' THEN 'COLD'
    ELSE 'NORMAL'
END
WHERE temp_zone IS NULL;

-- 4.3 续：冷链必需的商品不允许落在 NORMAL 常温温区（否则「冷链配送」订单的在途温度会采出 17℃/常温，与超温拦截口径自相矛盾）
UPDATE product
SET temp_zone = 'COLD'
WHERE temp_zone = 'NORMAL' AND cold_chain_required = 1;

-- 4.4 门店坐标 + 配送半径（成都双流，半径 30km）
UPDATE merchant
SET latitude = 30.578900, longitude = 103.947600, delivery_radius_km = 30.00
WHERE latitude IS NULL;

-- 4.4 收货地址坐标（按区粗略映射成都坐标）
UPDATE address
SET latitude = 30.578900, longitude = 103.947600
WHERE district = '双流区' AND latitude IS NULL;
UPDATE address
SET latitude = 30.639400, longitude = 104.063300
WHERE (district IS NULL OR district <> '双流区') AND latitude IS NULL;

-- 4.4 骑手运力池（仅当无骑手时写入 3 名带坐标空闲骑手；merchant_id 取首个商家）
INSERT INTO rider (merchant_id, name, phone, latitude, longitude, status)
SELECT m.id, '骑手小鲜', '13800000001', 30.600000, 103.980000, 'IDLE'
FROM merchant m WHERE (SELECT COUNT(*) FROM rider) = 0 LIMIT 1;
INSERT INTO rider (merchant_id, name, phone, latitude, longitude, status)
SELECT m.id, '骑手阿冷', '13800000002', 30.620000, 104.020000, 'IDLE'
FROM merchant m WHERE (SELECT COUNT(*) FROM rider) = 0 LIMIT 1;
INSERT INTO rider (merchant_id, name, phone, latitude, longitude, status)
SELECT m.id, '骑手老周', '13800000003', 30.570000, 103.930000, 'IDLE'
FROM merchant m WHERE (SELECT COUNT(*) FROM rider) = 0 LIMIT 1;

-- 4.3 初始温度记录播种（仅对尚无温度记录的冷链商品写一条落在温区内的采样）
INSERT INTO temperature_record (product_id, merchant_id, zone, temp, source, status, recorded_at)
SELECT p.id, p.merchant_id,
       CASE WHEN p.freshness_level = 'FROZEN' THEN 'FROZEN' ELSE 'COLD' END,
       CASE WHEN p.freshness_level = 'FROZEN' THEN -18.0 ELSE 2.0 END,
       'IOT_MOCK', 'OK', NOW()
FROM product p
WHERE p.cold_chain_required = 1
  AND NOT EXISTS (SELECT 1 FROM temperature_record t WHERE t.product_id = p.id);
