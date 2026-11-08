-- P1-2：存量重复 SUCCESS 冲正实测（造数 → 执行与迁移脚本一致的更正语句 → 核对 → 清理）
USE fresh_ecommerce;
SET @uid := (SELECT id FROM user ORDER BY id LIMIT 1);

DELETE FROM payment WHERE pay_no LIKE 'DVERFY20261108%';
DELETE FROM `order` WHERE order_no LIKE 'DOVERFY20261108%';

INSERT INTO `order` (order_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status)
VALUES ('DOVERFY20261108', @uid, 1, 100.00, 100.00, '测试', '13800000000', '测试地址', 'PAID', 'NONE');
SET @oid := (SELECT id FROM `order` WHERE order_no = 'DOVERFY20261108');

-- 修复前形态：同一订单两张都成功（重复扣款 200）
INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, paid_at)
VALUES ('DVERFY20261108_1', @oid, @uid, 'MOCK', 100.00, 'SUCCESS', 1, NOW());
INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, paid_at)
VALUES ('DVERFY20261108_2', @oid, @uid, 'MOCK', 100.00, 'SUCCESS', 1, NOW());

SELECT '=== 修复前：同订单两张 SUCCESS，合计 200（重复扣款） ===' AS step;
SELECT id, pay_no, status, amount, refund_amount,
       (SELECT SUM(amount) FROM payment WHERE order_id = @oid AND status = 'SUCCESS') AS success_total
FROM payment WHERE order_id = @oid ORDER BY id;

SELECT '=== 执行迁移脚本 §2 的 MOCK 冲正语句 ===' AS step;
UPDATE payment p
JOIN payment q
  ON q.status = 'SUCCESS'
 AND p.status = 'SUCCESS'
 AND p.mock = 1
 AND (CASE WHEN q.group_no IS NULL OR q.group_no = '' THEN CONCAT('O', q.order_id)
           ELSE CONCAT('G', q.group_no) END)
   = (CASE WHEN p.group_no IS NULL OR p.group_no = '' THEN CONCAT('O', p.order_id)
           ELSE CONCAT('G', p.group_no) END)
 AND q.id < p.id
SET p.status = 'REFUNDED',
    p.refund_no = CONCAT('DUP', p.pay_no),
    p.refund_amount = p.amount,
    p.refund_time = NOW();
SELECT ROW_COUNT() AS corrected_rows;

SELECT '=== 修复后：仅保留最早一张 SUCCESS，重复单已 REFUNDED ===' AS step;
SELECT id, pay_no, status, amount, refund_amount, refund_no
FROM payment WHERE order_id = @oid ORDER BY id;
SELECT COALESCE(SUM(amount), 0) AS effective_paid_total
FROM payment WHERE order_id = @oid AND status = 'SUCCESS';

DELETE FROM payment WHERE pay_no LIKE 'DVERFY20261108%';
DELETE FROM `order` WHERE order_no LIKE 'DOVERFY20261108%';
SELECT '=== 清理后残留（应为 0） ===' AS step;
SELECT COUNT(*) AS left_rows FROM payment WHERE pay_no LIKE 'DVERFY20261108%';
