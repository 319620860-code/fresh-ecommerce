-- ============================================================
-- P3 能力补全迁移：部分退款 / 商家结算提现 / 电子发票 / 账号注销
-- 幂等：新表用 CREATE TABLE IF NOT EXISTS；新增列用 information_schema 探测 + PREPARE。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p3_capability.sql
-- ============================================================

USE fresh_ecommerce;

-- ------------------------------------------------------------
-- 1) 部分退款：退款单（一次申请一行）+ 退款明细（退了哪些商品各退几件）
--    FULL/PARTIAL 共用本表留痕，金额与状态可审计；订单表原有的
--    refund_status/refund_amount 继续作为「汇总视图」使用。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS order_refund (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    refund_no    VARCHAR(40)   NOT NULL COMMENT '退款单号 R+时间戳+随机',
    order_id     BIGINT        NOT NULL,
    order_no     VARCHAR(40)   NOT NULL,
    user_id      BIGINT        NOT NULL,
    merchant_id  BIGINT        DEFAULT NULL,
    kind         VARCHAR(16)   NOT NULL DEFAULT 'FULL' COMMENT 'FULL-全额 PARTIAL-部分',
    amount       DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '本次退款金额（部分退款按实付比例分摊）',
    reason       VARCHAR(255)  DEFAULT NULL,
    status       VARCHAR(16)   NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED/APPROVED/REJECTED/REFUNDED',
    audit_remark VARCHAR(255)  DEFAULT NULL,
    apply_time   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    audit_time   DATETIME      DEFAULT NULL,
    refund_time  DATETIME      DEFAULT NULL,
    created_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_refund_no (refund_no),
    KEY idx_order (order_id),
    KEY idx_status (status)
) ENGINE = InnoDB COMMENT = '退款单（全额/部分共用，多次部分退款各一条）';

CREATE TABLE IF NOT EXISTS order_refund_item (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    refund_id     BIGINT        NOT NULL COMMENT 'order_refund.id',
    order_item_id BIGINT        NOT NULL,
    product_id    BIGINT        NOT NULL,
    product_name  VARCHAR(200)  DEFAULT NULL,
    price         DECIMAL(10,2) NOT NULL DEFAULT 0.00,
    quantity      INT           NOT NULL DEFAULT 0 COMMENT '本次退款件数',
    amount        DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '该行退款额（已按实付比例分摊）',
    PRIMARY KEY (id),
    KEY idx_refund (refund_id)
) ENGINE = InnoDB COMMENT = '退款明细（部分退款按行回补库存/回退销量）';

-- 订单表补充：已部分退款累计额，便于列表展示与二次校验
SET @exist := (SELECT COUNT(*) FROM information_schema.columns
               WHERE table_schema = 'fresh_ecommerce' AND table_name = 'order'
                 AND column_name = 'partial_refund_amount');
SET @sql := IF(@exist = 0,
    'ALTER TABLE `order` ADD COLUMN partial_refund_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT ''已部分退款累计额'' AFTER refund_audit_remark',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- 2) 商家结算与提现
--    balance = 可提现余额；frozen = 提现审核中冻结额。
--    入账时机：订单确认收货（含自动确认）→ 按 (实付 - 已退款) × (1-佣金率) 入账。
-- ------------------------------------------------------------
SET @exist := (SELECT COUNT(*) FROM information_schema.columns
               WHERE table_schema = 'fresh_ecommerce' AND table_name = 'merchant'
                 AND column_name = 'balance');
SET @sql := IF(@exist = 0,
    'ALTER TABLE merchant ADD COLUMN balance DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT ''可提现余额'' AFTER audit_remark',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @exist := (SELECT COUNT(*) FROM information_schema.columns
               WHERE table_schema = 'fresh_ecommerce' AND table_name = 'merchant'
                 AND column_name = 'frozen_balance');
SET @sql := IF(@exist = 0,
    'ALTER TABLE merchant ADD COLUMN frozen_balance DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT ''提现冻结额'' AFTER balance',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS merchant_settlement (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    merchant_id   BIGINT        NOT NULL,
    order_no      VARCHAR(40)   NOT NULL,
    type          VARCHAR(16)   NOT NULL COMMENT 'SETTLE-结算入账 REFUND_BACK-退款冲回',
    refund_no     VARCHAR(40)   NOT NULL DEFAULT '' COMMENT '退款单号；SETTLE 行固定空串（保证入账幂等且不与冲回冲突）',
    amount        DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '正数入账 / 负数冲回',
    commission    DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '平台佣金（结算行有值）',
    balance_after DECIMAL(14,2) NOT NULL DEFAULT 0.00,
    remark        VARCHAR(255)  DEFAULT NULL,
    created_at    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_type_refund (order_no, type, refund_no),
    KEY idx_merchant (merchant_id, created_at)
) ENGINE = InnoDB COMMENT = '商家结算流水（订单入账 / 退款冲回，唯一键防重复）';

CREATE TABLE IF NOT EXISTS merchant_withdrawal (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    withdrawal_no VARCHAR(40)   NOT NULL,
    merchant_id   BIGINT        NOT NULL,
    amount        DECIMAL(12,2) NOT NULL DEFAULT 0.00,
    status        VARCHAR(16)   NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED/PAID/REJECTED',
    remark        VARCHAR(255)  DEFAULT NULL COMMENT '商家备注/收款方式',
    audit_remark  VARCHAR(255)  DEFAULT NULL,
    apply_time    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    audit_time    DATETIME      DEFAULT NULL,
    created_at    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_withdrawal_no (withdrawal_no),
    KEY idx_merchant_status (merchant_id, status)
) ENGINE = InnoDB COMMENT = '商家提现申请（申请时冻结余额，审核通过扣除）';

-- ------------------------------------------------------------
-- 3) 电子发票
--    一单一票（有效票唯一）；退款后已开票自动红冲（status=CANCELLED）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS invoice (
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    invoice_no  VARCHAR(40)   DEFAULT NULL COMMENT '发票号码，开票时生成',
    order_id    BIGINT        NOT NULL,
    order_no    VARCHAR(40)   NOT NULL,
    user_id     BIGINT        NOT NULL,
    merchant_id BIGINT        DEFAULT NULL,
    type        VARCHAR(16)   NOT NULL DEFAULT 'PERSONAL' COMMENT 'PERSONAL-个人 COMPANY-企业',
    title       VARCHAR(200)  NOT NULL COMMENT '发票抬头',
    tax_no      VARCHAR(50)   DEFAULT NULL COMMENT '纳税人识别号（企业必填）',
    content     VARCHAR(255)  DEFAULT NULL COMMENT '开票内容',
    amount      DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '开票金额（实付 - 已退款）',
    status      VARCHAR(16)   NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED/ISSUED/CANCELLED',
    remark      VARCHAR(255)  DEFAULT NULL,
    apply_time  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    issue_time  DATETIME      DEFAULT NULL,
    cancel_time DATETIME      DEFAULT NULL,
    created_at  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_order (order_id),
    KEY idx_user (user_id, status)
) ENGINE = InnoDB COMMENT = '电子发票（申请/开票/红冲）';

-- ------------------------------------------------------------
-- 4) 账号注销：status=2 表示已注销（1-正常 0-禁用），deactivated_at 留痕
-- ------------------------------------------------------------
SET @exist := (SELECT COUNT(*) FROM information_schema.columns
               WHERE table_schema = 'fresh_ecommerce' AND table_name = 'user'
                 AND column_name = 'deactivated_at');
SET @sql := IF(@exist = 0,
    'ALTER TABLE `user` ADD COLUMN deactivated_at DATETIME DEFAULT NULL COMMENT ''注销时间'' AFTER status',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
