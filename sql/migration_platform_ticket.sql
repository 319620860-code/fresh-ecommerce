-- ============================================================
-- 平台介入工单表迁移（严重超时 / 商家拒绝退款 / 售后被拒 的兜底闭环）
-- 幂等：CREATE TABLE IF NOT EXISTS。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_platform_ticket.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS platform_ticket (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    ticket_no      VARCHAR(32)   NOT NULL COMMENT '介入工单号 PT...',
    order_id       BIGINT        NOT NULL COMMENT '订单 order.id',
    order_no       VARCHAR(32)   NOT NULL COMMENT '订单编号',
    user_id        BIGINT        NOT NULL COMMENT '申请人 user.id',
    merchant_id    BIGINT        NOT NULL COMMENT '订单所属商家 merchant.id',
    type           VARCHAR(32)   NOT NULL COMMENT 'DELAY-严重超时 REFUND_REJECTED-退款被拒 AFTERSALE_REJECTED-售后被拒 OTHER-其他',
    source         VARCHAR(20)   NOT NULL DEFAULT 'USER_APPLY' COMMENT 'USER_APPLY-用户申请 SYSTEM_DETECTED-系统识别',
    reason         VARCHAR(500)  NOT NULL COMMENT '用户描述 / 系统识别说明',
    contact_phone  VARCHAR(20)   DEFAULT NULL COMMENT '联系电话（默认取收货手机号）',
    status         VARCHAR(20)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 PROCESSING-已责令商家处理 RESOLVED_REFUND-平台已退款 REJECTED-平台驳回 CLOSED-已关闭',
    refund_amount  DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '平台核算的可退/可赔金额',
    refund_no      VARCHAR(40)   DEFAULT NULL COMMENT '实际执行的退款/赔付单号',
    delay_minutes  INT           NOT NULL DEFAULT 0 COMMENT '提交时已超时分钟数',
    sla_deadline   DATETIME      NOT NULL COMMENT '平台处理时限（24h）',
    handle_remark  VARCHAR(500)  DEFAULT NULL COMMENT '平台处理说明',
    handled_by     VARCHAR(64)   DEFAULT NULL COMMENT '处理人',
    urged_at       DATETIME      DEFAULT NULL COMMENT '责令商家处理时间',
    created_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    handled_at     DATETIME      DEFAULT NULL COMMENT '处理完成时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ticket_no (ticket_no),
    KEY idx_order_status (order_id, status),
    KEY idx_status_created (status, created_at)
) ENGINE = InnoDB COMMENT = '平台介入工单（用户申诉 → 平台判退/责令商家/驳回）';
