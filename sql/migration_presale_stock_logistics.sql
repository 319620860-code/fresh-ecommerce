-- ============================================================
-- 生鲜电商 - 增量迁移（预售 / 库存预警 / 物流轨迹 / 订单类型）
-- 在 schema.sql 基础上执行；幂等（IF EXISTS / IF NOT EXISTS 保护）
-- ============================================================
-- 自带字符集声明：本文件用中文字面量做 LIKE 匹配 / 写入名称，连接字符集不对时
-- MySQL 不报错、只是匹配不到（静默 0 行）或写进乱码。
SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- 预售活动表 ----------
CREATE TABLE IF NOT EXISTS presale_activity (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    title            VARCHAR(100)  NOT NULL COMMENT '活动标题',
    product_id       BIGINT        NOT NULL COMMENT '预售商品 product.id',
    presale_price    DECIMAL(10, 2) NOT NULL COMMENT '预售价',
    presale_stock    INT           NOT NULL COMMENT '预售库存（剩余）',
    limit_per_user   INT           NOT NULL DEFAULT 1 COMMENT '每人限购数量',
    start_time       DATETIME      NOT NULL COMMENT '开始时间',
    end_time         DATETIME      NOT NULL COMMENT '结束时间',
    delivery_time    DATETIME      NOT NULL COMMENT '预计发货时间',
    status           TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：1-启用 0-停用',
    created_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_time (start_time, end_time),
    KEY idx_product (product_id)
) ENGINE = InnoDB COMMENT = '预售活动表';

-- ---------- 预售订单表（防重复抢购） ----------
CREATE TABLE IF NOT EXISTS presale_order (
    id          BIGINT   NOT NULL AUTO_INCREMENT,
    activity_id BIGINT   NOT NULL COMMENT '预售活动 presale_activity.id',
    user_id     BIGINT   NOT NULL COMMENT '用户 user.id',
    order_id    BIGINT   DEFAULT NULL COMMENT '关联订单 order.id（下单成功后回填）',
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_activity_user (activity_id, user_id),
    KEY idx_user (user_id)
) ENGINE = InnoDB COMMENT = '预售订单表';

-- ---------- 商品表：新增库存预警阈值 ----------
SET @exist := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'product' AND COLUMN_NAME = 'alert_threshold');
SET @sql := IF(@exist = 0,
    'ALTER TABLE product ADD COLUMN alert_threshold INT NOT NULL DEFAULT 10 COMMENT ''库存预警阈值：库存低于该值触发预警''',
    'SELECT ''alert_threshold already exists''');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 订单表：新增订单类型与预计发货时间 ----------
SET @exist := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'order' AND COLUMN_NAME = 'order_type');
SET @sql := IF(@exist = 0,
    'ALTER TABLE `order` ADD COLUMN order_type VARCHAR(20) NOT NULL DEFAULT ''NORMAL'' COMMENT ''订单类型：NORMAL-普通 SECKILL-秒杀 PRESALE-预售''',
    'SELECT ''order_type already exists''');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @exist := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'order' AND COLUMN_NAME = 'expected_delivery_time');
SET @sql := IF(@exist = 0,
    'ALTER TABLE `order` ADD COLUMN expected_delivery_time DATETIME DEFAULT NULL COMMENT ''预计发货时间（预售单）''',
    'SELECT ''expected_delivery_time already exists''');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------- 演示数据：库存预警阈值 + 低库存样本 ----------
UPDATE product SET alert_threshold = 10 WHERE alert_threshold = 10;
UPDATE product SET alert_threshold = 20 WHERE name LIKE '%榴莲%';
-- 大闸蟹设为低库存样本（库存 5 < 阈值 10），供库存预警演示
UPDATE product SET stock = 5, alert_threshold = 10 WHERE name LIKE '%大闸蟹%';
