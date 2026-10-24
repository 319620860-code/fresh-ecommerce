-- ============================================================
-- 站内信通知表（维度2 进阶：SLA 告警推送）
-- 幂等：CREATE TABLE IF NOT EXISTS。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_notification.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS notification (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    user_id    BIGINT       NOT NULL COMMENT '接收人 user.id',
    type       VARCHAR(30)  NOT NULL COMMENT '类型：SLA_ALERT 等',
    title      VARCHAR(100) NOT NULL COMMENT '标题',
    content    VARCHAR(500) DEFAULT NULL COMMENT '内容',
    read_flag  TINYINT      NOT NULL DEFAULT 0 COMMENT '是否已读：1-是 0-否',
    biz_no     VARCHAR(64)  DEFAULT NULL COMMENT '业务幂等键',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_biz_no (biz_no),
    KEY idx_user_read (user_id, read_flag),
    KEY idx_created (created_at)
) ENGINE = InnoDB COMMENT = '站内信通知表';
