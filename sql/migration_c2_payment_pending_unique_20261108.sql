-- ============================================================
-- P1-2：支付单「同一订单/合单只能有一张 PENDING」迁移（幂等）
--
-- 背景：旧实现先查后插且无唯一约束，并发/重复点击会为同一订单生成两张 PENDING 支付单，
--       两张都被支付后第二笔只补记 SUCCESS（钱被重复扣）。
-- 方案：生成列 pending_key（仅 status='PENDING' 时有值）+ 唯一索引 uk_payment_pending。
--       单店：O + order_id；合单：G + group_no。非 PENDING 为 NULL，唯一索引允许多个 NULL，
--       因此 SUCCESS/FAILED/REFUNDED 的历史行完全不受影响。
-- 幂等：先按语义清洗重复 PENDING（保留最大 id，其余置 FAILED），再判存加列/加索引。
-- 执行时以当前连接的库为准；执行前请备份。
-- ============================================================
SET NAMES utf8mb4;
USE fresh_ecommerce;

-- 0)（可选）备份重复 PENDING 清单，按需取消注释
-- CREATE TABLE payment_dup_pending_bak AS
--   SELECT * FROM payment WHERE status = 'PENDING';

-- 1) 清洗存量重复 PENDING：同一 pending key 仅保留 id 最大的一张（最新可支付的那张）
--    其余置 FAILED：它们从未成功，置失败不影响任何资金事实，且释放唯一键。
UPDATE payment p
JOIN payment q
  ON q.status = 'PENDING'
 AND p.status = 'PENDING'
 AND (CASE WHEN q.group_no IS NULL OR q.group_no = '' THEN CONCAT('O', q.order_id)
           ELSE CONCAT('G', q.group_no) END)
   = (CASE WHEN p.group_no IS NULL OR p.group_no = '' THEN CONCAT('O', p.order_id)
           ELSE CONCAT('G', p.group_no) END)
 AND q.id > p.id
SET p.status = 'FAILED';

-- 2) 幂等添加生成列 pending_key
SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'pending_key');
SET @sql := IF(@col = 0,
  'ALTER TABLE payment ADD COLUMN pending_key VARCHAR(40) GENERATED ALWAYS AS (
     CASE WHEN status = ''PENDING'' THEN
       IF(group_no IS NULL OR group_no = '''', CONCAT(''O'', order_id), CONCAT(''G'', group_no))
     ELSE NULL END
   ) VIRTUAL COMMENT ''PENDING 唯一键：单店 O+order_id / 合单 G+group_no；非 PENDING 为 NULL''',
  'SELECT ''payment.pending_key already exists'' AS notice');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3) 幂等添加唯一索引（按「单列唯一索引已覆盖 pending_key」判定，不只看索引名）
SET @idx := (SELECT COUNT(*) FROM (
               SELECT INDEX_NAME FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND NON_UNIQUE = 0
               GROUP BY INDEX_NAME
               HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'pending_key'
             ) x);
SET @sql := IF(@idx = 0,
  'ALTER TABLE payment ADD UNIQUE KEY uk_payment_pending (pending_key)',
  'SELECT ''payment.pending_key unique index already exists'' AS notice');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4) 结果核对
SELECT COLUMN_NAME, EXTRA, COLUMN_COMMENT FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'pending_key';
SELECT COUNT(*) AS duplicate_pending_left FROM (
  SELECT pending_key FROM payment WHERE pending_key IS NOT NULL
  GROUP BY pending_key HAVING COUNT(*) > 1
) d;

-- 回滚（默认注释，需人工执行）：
-- ALTER TABLE payment DROP INDEX uk_payment_pending;
-- ALTER TABLE payment DROP COLUMN pending_key;
