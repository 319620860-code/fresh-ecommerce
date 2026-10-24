-- ============================================================
-- 退款业务闭环（P2-2）：
--   order  增加退款状态机字段（refund_status/refund_no/refund_reason/
--           refund_amount/refund_time/refund_audit_remark/refund_apply_time）
--   payment 增加退款流水字段（refund_no/refund_amount/refund_time）
-- 幂等：加列用存储过程条件判断，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_refund.sql
-- ============================================================

USE fresh_ecommerce;

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS add_col_if_not_exists3(
  IN db  VARCHAR(64), IN tbl VARCHAR(64), IN col VARCHAR(64), IN def VARCHAR(255))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = db AND TABLE_NAME = tbl AND COLUMN_NAME = col
  ) THEN
    SET @sql = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN `', col, '` ', def);
    PREPARE stmt FROM @sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_status',
  "VARCHAR(20) NOT NULL DEFAULT 'NONE' COMMENT '退款状态：NONE-无退款 APPLIED-已申请 APPROVED-已同意(执行中) REJECTED-已驳回 REFUNDED-已退款'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_no',
  "VARCHAR(32) DEFAULT NULL COMMENT '退款单号'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_reason',
  "VARCHAR(255) DEFAULT NULL COMMENT '退款原因（用户填写）'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_amount',
  "DECIMAL(10,2) DEFAULT NULL COMMENT '退款金额（实付金额快照）'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_time',
  "DATETIME DEFAULT NULL COMMENT '退款完成时间'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_audit_remark',
  "VARCHAR(255) DEFAULT NULL COMMENT '商家审核备注'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'order', 'refund_apply_time',
  "DATETIME DEFAULT NULL COMMENT '退款申请时间'");

CALL add_col_if_not_exists3('fresh_ecommerce', 'payment', 'refund_no',
  "VARCHAR(32) DEFAULT NULL COMMENT '退款单号（与 order.refund_no 一致）'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'payment', 'refund_amount',
  "DECIMAL(10,2) DEFAULT NULL COMMENT '退款金额'");
CALL add_col_if_not_exists3('fresh_ecommerce', 'payment', 'refund_time',
  "DATETIME DEFAULT NULL COMMENT '退款完成时间'");

DROP PROCEDURE IF EXISTS add_col_if_not_exists3;
