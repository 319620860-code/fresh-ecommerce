-- ============================================================
-- P1 支付单归属字段迁移：payment.user_id
-- 背景：Payment 实体含「支付/赔付归属用户」字段（为赔付流程预留），
--       MyBatis-Plus 按实体字段生成 SELECT 列清单，库表缺列即支付创建 500。
-- 日期：2026-10-24
-- ============================================================

-- 幂等保护：列已存在则跳过（MySQL 8.0 无 ADD COLUMN IF NOT EXISTS，用存储过程兜底）
DELIMITER $$
DROP PROCEDURE IF EXISTS _mig_payment_user_id $$
CREATE PROCEDURE _mig_payment_user_id()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'user_id'
  ) THEN
    ALTER TABLE `payment`
      ADD COLUMN `user_id` bigint NULL COMMENT '支付/赔付归属用户 user.id' AFTER `order_id`;
  END IF;
END $$
DELIMITER ;
CALL _mig_payment_user_id();
DROP PROCEDURE IF EXISTS _mig_payment_user_id;
