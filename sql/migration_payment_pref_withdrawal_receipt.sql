-- ============================================================
-- 支付方式偏好持久化 + 提现打款凭证链 迁移（幂等，可重复执行）
--
-- 1) user.payment_channel / payment_auto_pay
--    此前偏好只活在进程内存（Java ConcurrentHashMap、镜像 Map），
--    重启即回落默认渠道；落库后「默认支付宝、免密开关」跨重启保持。
-- 2) merchant_withdrawal.bank_serial_no / receipt_url / paid_at
--    平台是记账方、钱走线下银企，审核通过必须留下可核对的凭证：
--    银行流水号（商家侧可见）+ 回单图片 + 打款时间，构成提现证据链。
--
-- 执行：mysql -uroot -p123456 fresh_ecommerce < sql/migration_payment_pref_withdrawal_receipt.sql
-- ============================================================

-- 存储过程参数按连接字符集解释，中文注释列必须先固定为 utf8mb4，否则报 1366
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_col_if_not_exists_ppw;
DELIMITER $$
CREATE PROCEDURE add_col_if_not_exists_ppw(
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

-- ---------- 1. 用户支付偏好 ----------
CALL add_col_if_not_exists_ppw(DATABASE(), 'user', 'payment_channel',
    'VARCHAR(20) DEFAULT NULL COMMENT ''默认支付渠道：ALIPAY/WECHAT/UNIONPAY（NULL=跟随系统默认）''');
CALL add_col_if_not_exists_ppw(DATABASE(), 'user', 'payment_auto_pay',
    'TINYINT NOT NULL DEFAULT 0 COMMENT ''是否免密自动发起支付：1-是 0-否''');

-- ---------- 2. 提现打款凭证 ----------
CALL add_col_if_not_exists_ppw(DATABASE(), 'merchant_withdrawal', 'bank_serial_no',
    'VARCHAR(64) DEFAULT NULL COMMENT ''银行流水号（平台打款凭证，商家侧可见）''');
CALL add_col_if_not_exists_ppw(DATABASE(), 'merchant_withdrawal', 'receipt_url',
    'VARCHAR(300) DEFAULT NULL COMMENT ''银行回单图片 URL''');
CALL add_col_if_not_exists_ppw(DATABASE(), 'merchant_withdrawal', 'paid_at',
    'DATETIME DEFAULT NULL COMMENT ''实际打款时间''');

DROP PROCEDURE IF EXISTS add_col_if_not_exists_ppw;

-- 校验：五条列都在即迁移成功（重复执行也返回 5）
SELECT COUNT(*) AS migrated_columns
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND ((TABLE_NAME = 'user' AND COLUMN_NAME IN ('payment_channel', 'payment_auto_pay'))
    OR (TABLE_NAME = 'merchant_withdrawal' AND COLUMN_NAME IN ('bank_serial_no', 'receipt_url', 'paid_at')));
