-- ============================================================
-- 站内信全局铃铛 + 告警通道流水 迁移（幂等，可重复执行）
--
-- 1) notification 增加 link 列：铃铛点击后跳转的站内路由
-- 2) alert_dispatch_log：告警派发流水，event_key+channel 唯一
--    —— 既是幂等去重键（同一告警同一通道只发一次），
--       也是失败重试的依据（status=FAILED 且 retry_count < max）
-- ============================================================

-- ---------- 1. notification.link ----------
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

CALL add_col_if_not_exists('fresh_ecommerce', 'notification', 'link',
    'VARCHAR(255) DEFAULT NULL COMMENT ''点击跳转的站内路由''');

DROP PROCEDURE IF EXISTS add_col_if_not_exists;

-- ---------- 2. 告警派发流水 ----------
CREATE TABLE IF NOT EXISTS `alert_dispatch_log` (
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `event_key`      VARCHAR(128) NOT NULL COMMENT '业务幂等键，如 SLA_ALERT:123',
    `event_type`     VARCHAR(32)  NOT NULL COMMENT '事件类型，如 SLA_ALERT / STOCK_LOW',
    `channel`        VARCHAR(32)  NOT NULL COMMENT '通道名：inbox / sms / webhook / email',
    `target_user_id` BIGINT       DEFAULT NULL COMMENT '接收人用户 id',
    `target_addr`    VARCHAR(255) DEFAULT NULL COMMENT '通道目标地址（手机号/邮箱/webhook）',
    `title`          VARCHAR(200) DEFAULT NULL COMMENT '告警标题',
    `status`         VARCHAR(16)  NOT NULL DEFAULT 'SUCCESS' COMMENT 'SUCCESS / FAILED',
    `retry_count`    INT          NOT NULL DEFAULT 0 COMMENT '已重试次数',
    `error_msg`      VARCHAR(500) DEFAULT NULL COMMENT '失败原因',
    `latency_ms`     INT          DEFAULT NULL COMMENT '耗时（毫秒）',
    `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_event_channel` (`event_key`, `channel`),
    KEY `idx_status_retry` (`status`, `retry_count`),
    KEY `idx_created` (`created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '告警派发流水（幂等去重 + 失败重试依据）';

-- ---------- 3. 通知历史数据补 link（按类型推断，仅补空值） ----------
UPDATE `notification`
SET `link` = '/merchant/orders'
WHERE `link` IS NULL AND `type` = 'SLA_ALERT';
