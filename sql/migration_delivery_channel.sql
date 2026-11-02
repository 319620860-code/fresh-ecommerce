-- ============================================================
-- 迁移：市场化运力对接（平台运力渠道 + 自有运力兜底）
--
-- 背景：鲜达不自建骑手端（市场有成熟骑手 App），下单配送走「平台运力」渠道，
--       自有骑手池（RiderCapacity 调度引擎，论文 4.4）降级为兜底渠道。
-- 方案：
--   1) merchant.delivery_channel    商家配送运力渠道：SELF-自有运力(默认) PLATFORM-平台运力
--   2) order.delivery_channel       订单实际使用的渠道快照（NULL=历史单，按 SELF 理解）
--   3) order.platform_ship_no/rider 平台运单号 / 平台骑手（mock 达达）
--   4) platform_shipment            平台发单流水（状态流转依据：DISPATCHED→PICKED_UP→DELIVERED / FAILED）
--
-- 幂等：存储过程判断列存在性；CREATE TABLE IF NOT EXISTS。可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_delivery_channel.sql
-- ============================================================

USE fresh_ecommerce;

-- ---------- 幂等加列存储过程 ----------
DROP PROCEDURE IF EXISTS add_col_if_not_exists;
DELIMITER $$
CREATE PROCEDURE add_col_if_not_exists(
    IN db_name VARCHAR(64),
    IN tbl_name VARCHAR(64),
    IN col_name VARCHAR(64),
    IN col_def VARCHAR(500)
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = db_name AND TABLE_NAME = tbl_name AND COLUMN_NAME = col_name
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', tbl_name, '` ADD COLUMN `', col_name, '` ', col_def);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

-- ---------- 1. merchant.delivery_channel ----------
CALL add_col_if_not_exists('fresh_ecommerce', 'merchant', 'delivery_channel',
    'VARCHAR(16) NOT NULL DEFAULT ''SELF'' COMMENT ''配送运力渠道：SELF-自有运力 PLATFORM-平台运力(达达模拟)''');

-- ---------- 2. order 渠道三列 ----------
-- 注意：order 是保留字，存储过程模板自带反引号包裹，参数传裸表名即可（别再带反引号）
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'delivery_channel',
    'VARCHAR(16) DEFAULT NULL COMMENT ''配送渠道快照：SELF-自有运力 PLATFORM-平台运力（NULL=历史单按 SELF）''');
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'platform_ship_no',
    'VARCHAR(40) DEFAULT NULL COMMENT ''平台运单号（平台运力渠道）''');
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'platform_rider',
    'VARCHAR(64) DEFAULT NULL COMMENT ''平台骑手（姓名+电话快照）''');

DROP PROCEDURE IF EXISTS add_col_if_not_exists;

-- ---------- 3. 平台发单流水 ----------
CREATE TABLE IF NOT EXISTS `platform_shipment` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `order_id`      BIGINT       NOT NULL COMMENT '订单 order.id',
    `order_no`      VARCHAR(32)  NOT NULL COMMENT '订单编号',
    `merchant_id`   BIGINT       NOT NULL COMMENT '商家 merchant.id',
    `platform_no`   VARCHAR(40)  NOT NULL COMMENT '平台运单号（mock：DD+订单号）',
    `rider_name`    VARCHAR(32)  NOT NULL COMMENT '平台骑手姓名',
    `rider_phone`   VARCHAR(20)  NOT NULL COMMENT '平台骑手电话',
    `status`        VARCHAR(20)  NOT NULL DEFAULT 'DISPATCHED' COMMENT 'DISPATCHED-已发单(已接单) PICKED_UP-已取货(已发货) DELIVERED-已送达 FAILED-发单失败(降级自有)',
    `dispatched_at` DATETIME     NOT NULL COMMENT '发单时间（状态流转计时基准）',
    `picked_at`     DATETIME     DEFAULT NULL COMMENT '平台骑手取货时间',
    `delivered_at`  DATETIME     DEFAULT NULL COMMENT '送达时间',
    `fail_reason`   VARCHAR(255) DEFAULT NULL COMMENT '发单失败原因（降级自有运力时）',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_order (order_id),
    KEY idx_status (status)
) ENGINE = InnoDB COMMENT = '平台运力发单流水（市场化运力对接，mock 达达）';
