-- 商家提现收款支付宝账号（P3-2 提现出金真实化）
-- 审核通过打款时若支付宝通道可用且该字段非空，自动调用 alipay.fund.trans.uni.transfer
-- 实时转账到该账户（支付宝登录账号或 2088 用户 ID）；为空则退回线下打款 + 流水号登记模式。
-- 幂等：按列判存后追加，重复执行不再产生 1060 重复列告警（schema.sql 已回流该列）。
SET NAMES utf8mb4;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'merchant' AND COLUMN_NAME = 'withdraw_account');
SET @sql := IF(@has = 0,
  'ALTER TABLE merchant ADD COLUMN withdraw_account VARCHAR(64) DEFAULT NULL COMMENT ''提现收款支付宝账号（登录账号或2088用户ID）'' AFTER frozen_balance',
  'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
