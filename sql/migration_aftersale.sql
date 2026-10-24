-- ============================================================
-- 售后工单表迁移（D1 售后极速赔与信任修复）
-- 幂等：CREATE TABLE IF NOT EXISTS。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_aftersale.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS aftersale_ticket (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    ticket_no      VARCHAR(32)  NOT NULL COMMENT '工单编号',
    order_id       BIGINT       NOT NULL COMMENT '订单 order.id',
    order_no       VARCHAR(32)  NOT NULL COMMENT '订单编号',
    order_item_id  BIGINT       DEFAULT NULL COMMENT '订单明细 order_item.id（空=整单）',
    product_id     BIGINT       DEFAULT NULL COMMENT '商品 id（冗余，便于统计）',
    product_name   VARCHAR(128) DEFAULT NULL COMMENT '商品名（冗余快照）',
    user_id        BIGINT       NOT NULL COMMENT '申请人 user.id',
    merchant_id    BIGINT       DEFAULT NULL COMMENT '商家 merchant.id',
    type           VARCHAR(20)  NOT NULL COMMENT 'QUALITY-变质 WEIGHT-缺重少称 DAMAGE-破损 WRONG-错发 OTHER-其他',
    reason         VARCHAR(500) NOT NULL COMMENT '问题描述',
    evidence_urls  VARCHAR(1000) DEFAULT NULL COMMENT '凭证图片 URL，逗号分隔',
    quantity       INT          NOT NULL DEFAULT 1 COMMENT '涉及件数',
    apply_amount   DECIMAL(10,2) NOT NULL COMMENT '预估退款金额（按实付比例估算）',
    status         VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 REFUNDED-已退款 CLOSED-已关闭',
    auto_approved  TINYINT      NOT NULL DEFAULT 0 COMMENT '是否走了极速赔自动通道（1=是）',
    risk_flag      TINYINT      NOT NULL DEFAULT 0 COMMENT '风控标记（1=触发频次/金额上限，转人工）',
    refund_no      VARCHAR(32)  DEFAULT NULL COMMENT '命中后的退款单号',
    sla_deadline   DATETIME     DEFAULT NULL COMMENT '处理时限（创建 + 24h，供前端展示）',
    handle_remark  VARCHAR(500) DEFAULT NULL COMMENT '处理备注（含自动通道回退原因）',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    handled_at     DATETIME     DEFAULT NULL COMMENT '处理完成时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ticket_no (ticket_no),
    KEY idx_user_created (user_id, created_at),
    KEY idx_order (order_id),
    KEY idx_merchant_status (merchant_id, status),
    KEY idx_user_created_auto (user_id, created_at, auto_approved)
) ENGINE = InnoDB COMMENT = '售后工单表（D1：结构化举证 + 小额凭证齐全自动退）';
