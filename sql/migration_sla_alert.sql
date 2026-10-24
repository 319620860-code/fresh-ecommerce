-- ============================================================
-- SLA 超时告警表迁移（维度2 进阶：履约告警闭环）
-- 幂等：CREATE TABLE IF NOT EXISTS。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_sla_alert.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS sla_alert (
    id                    BIGINT      NOT NULL AUTO_INCREMENT,
    order_id              BIGINT      NOT NULL COMMENT '订单 order.id',
    order_no              VARCHAR(32) NOT NULL COMMENT '订单编号',
    merchant_id           BIGINT      NOT NULL COMMENT '商家 merchant.id',
    expected_arrival_time DATETIME    NOT NULL COMMENT '预计送达时间',
    overdue_minutes       BIGINT      NOT NULL COMMENT '超时时长（分钟）',
    status                VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 HANDLED-已处理',
    created_at            DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    handled_at            DATETIME    DEFAULT NULL COMMENT '处理时间',
    PRIMARY KEY (id),
    -- 一个订单只生成一条告警（处理后不再重复生成）
    UNIQUE KEY uk_order (order_id),
    KEY idx_merchant_status (merchant_id, status)
) ENGINE = InnoDB COMMENT = 'SLA 超时告警表（在途超时订单自动生成）';
