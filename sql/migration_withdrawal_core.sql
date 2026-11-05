-- ============================================================
-- 提现核心闭环补齐（提现单渠道状态机 + 资金流水 + 风控字段）
--
-- 背景：此前提现只有 APPLIED/PAID/REJECTED 三态，线上转账发出后无法确认结果，
-- 受理中（DEALING）直接当已打款，失败也无法回滚冻结额；资金流水只有结算流水。
-- 本次补齐：
--   1) merchant_withdrawal：渠道、渠道单号/状态、确认时间、失败原因、重试退避、
--      乐观锁版本号、审核操作人；
--   2) merchant_fund_ledger：提现/冲回/平台垫付的统一资金流水（唯一键防重）；
--   3) merchant.withdraw_account_changed_at：收款账号变更冷却期依据；
--   4) 存量数据回填：历史提现单按 bank_serial_no 有无回填 channel / confirm_time，
--      状态 APPLIED/PAID/REJECTED 保持不变，不丢数据。
--
-- 执行：mysql -uroot -p123456 fresh_ecommerce < sql/migration_withdrawal_core.sql
-- ============================================================
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_col_if_not_exists_wc;
DELIMITER $$
CREATE PROCEDURE add_col_if_not_exists_wc(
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

DROP PROCEDURE IF EXISTS add_idx_if_not_exists_wc;
DELIMITER $$
CREATE PROCEDURE add_idx_if_not_exists_wc(
    IN db_name VARCHAR(64),
    IN tbl_name VARCHAR(64),
    IN idx_name VARCHAR(64),
    IN idx_def VARCHAR(300)
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = db_name AND TABLE_NAME = tbl_name AND INDEX_NAME = idx_name
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', tbl_name, '` ADD ', idx_def);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

-- ---------- 1. 商家：提现收款账号变更时间 ----------
-- withdraw_account 此前只由 migration_merchant_withdraw_account.sql 添加，
-- 全新初始化（schema.sql）时需要一并补齐。
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant', 'withdraw_account',
    'VARCHAR(64) DEFAULT NULL COMMENT ''提现收款支付宝账号（登录账号或2088用户ID）''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant', 'withdraw_account_changed_at',
    'DATETIME DEFAULT NULL COMMENT ''提现收款账号最近变更时间（变更冷却期依据）''');

-- ---------- 2. 提现单：渠道状态机与重试 ----------
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'channel',
    'VARCHAR(16) NOT NULL DEFAULT ''OFFLINE'' COMMENT ''打款渠道：OFFLINE-线下打款 ALIPAY_TRANSFER-支付宝单笔转账''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'channel_order_id',
    'VARCHAR(64) DEFAULT NULL COMMENT ''支付宝转账单号（order_id）''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'channel_status',
    'VARCHAR(32) DEFAULT NULL COMMENT ''渠道侧状态快照：SUCCESS/DEALING/FAIL/UNKNOWN''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'confirm_time',
    'DATETIME DEFAULT NULL COMMENT ''渠道结果确认时间''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'retry_count',
    'INT NOT NULL DEFAULT 0 COMMENT ''转账结果确认重试次数''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'next_retry_at',
    'DATETIME DEFAULT NULL COMMENT ''下次结果确认时间（指数退避）''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'fail_reason',
    'VARCHAR(255) DEFAULT NULL COMMENT ''渠道失败原因/异常摘要''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'version',
    'INT NOT NULL DEFAULT 0 COMMENT ''乐观锁版本号（每次状态变更 +1）''');
CALL add_col_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'auditor_id',
    'BIGINT DEFAULT NULL COMMENT ''审核操作人 user.id''');
CALL add_idx_if_not_exists_wc(DATABASE(), 'merchant_withdrawal', 'idx_status_next_retry',
    'KEY `idx_status_next_retry` (`status`,`next_retry_at`)');

-- ---------- 3. 资金流水（提现 / 冲回 / 平台垫付） ----------
CREATE TABLE IF NOT EXISTS merchant_fund_ledger (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    merchant_id   BIGINT        NOT NULL,
    biz_type      VARCHAR(24)   NOT NULL COMMENT 'FREEZE/UNFREEZE/PAYOUT/PAYOUT_FAIL/REVERSE/PLATFORM_ADVANCE',
    amount        DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '本笔发生额（正数；方向由 biz_type 表达）',
    biz_no        VARCHAR(64)   NOT NULL COMMENT '业务幂等号：提现单号 / 订单号:退款单号',
    balance_after DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '记账后可提现余额快照',
    frozen_after  DECIMAL(14,2) NOT NULL DEFAULT 0.00 COMMENT '记账后冻结额快照',
    remark        VARCHAR(255)  DEFAULT NULL,
    created_at    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_biz_type_no (biz_type, biz_no),
    KEY idx_merchant_time (merchant_id, created_at)
) ENGINE = InnoDB COMMENT = '商家资金流水（提现/退款冲回/平台垫付，唯一键防重复）';

-- ---------- 4. 存量数据回填（幂等） ----------
-- 历史线上转账仅用于演示且默认关闭，无法从 bank_serial_no 区分银行流水与支付宝单号，
-- 统一回填为 OFFLINE；有流水号的已打款单以打款时间作为确认时间。
UPDATE merchant_withdrawal SET channel = 'OFFLINE'
WHERE channel IS NULL OR channel = '';

UPDATE merchant_withdrawal
SET confirm_time = COALESCE(paid_at, audit_time)
WHERE status = 'PAID'
  AND confirm_time IS NULL
  AND bank_serial_no IS NOT NULL
  AND bank_serial_no <> '';

DROP PROCEDURE IF EXISTS add_idx_if_not_exists_wc;
DROP PROCEDURE IF EXISTS add_col_if_not_exists_wc;

-- 校验：新增列/表与回填结果
SELECT COUNT(*) AS migrated_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND ((TABLE_NAME = 'merchant' AND COLUMN_NAME IN ('withdraw_account', 'withdraw_account_changed_at'))
    OR (TABLE_NAME = 'merchant_withdrawal' AND COLUMN_NAME IN
        ('channel', 'channel_order_id', 'channel_status', 'confirm_time',
         'retry_count', 'next_retry_at', 'fail_reason', 'version', 'auditor_id')));

-- ============================================================
-- 回滚说明（手工执行；会删除本次新增的字段与流水表，谨慎操作）
--
-- 1) 先备份：mysqldump -uroot -p fresh_ecommerce merchant merchant_withdrawal merchant_fund_ledger > backup.sql
-- 2) 删除流水表：
--    DROP TABLE IF EXISTS merchant_fund_ledger;
-- 3) 删除索引与提现单新增列（MySQL 8 无 DROP COLUMN IF EXISTS，需逐条执行；
--    若字段不存在会报 1091，可忽略后继续）：
--    ALTER TABLE merchant_withdrawal DROP INDEX idx_status_next_retry;
--    ALTER TABLE merchant_withdrawal
--        DROP COLUMN channel,
--        DROP COLUMN channel_order_id,
--        DROP COLUMN channel_status,
--        DROP COLUMN confirm_time,
--        DROP COLUMN retry_count,
--        DROP COLUMN next_retry_at,
--        DROP COLUMN fail_reason,
--        DROP COLUMN version,
--        DROP COLUMN auditor_id;
-- 4) 删除商家账号冷却字段（withdraw_account 为历史字段，回滚时不要删除）：
--    ALTER TABLE merchant DROP COLUMN withdraw_account_changed_at;
-- 5) 回填无破坏性：channel/confirm_time 删除后即恢复旧结构，原状态值未改动。
-- ============================================================
