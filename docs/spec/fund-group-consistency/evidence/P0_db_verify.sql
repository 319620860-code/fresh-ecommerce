-- P0 合单退款链路：修复前 / 修复后 SQL 级实测对照
-- 幂等：先清理同前缀造数，再插入；结束时再清理。
USE fresh_ecommerce;

SET @uid := (SELECT id FROM user ORDER BY id LIMIT 1);

DELETE FROM payment WHERE group_no = 'GVERFY20261108';
DELETE FROM `order` WHERE group_no = 'GVERFY20261108';
DELETE FROM order_group WHERE group_no = 'GVERFY20261108';

INSERT INTO order_group (group_no, user_id, merchant_count, total_amount, pay_amount, status)
VALUES ('GVERFY20261108', @uid, 2, 200.00, 200.00, 'PAID');

INSERT INTO `order` (order_no, group_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status, pay_time)
VALUES ('GVERFY20261108_A', 'GVERFY20261108', @uid, 1, 100.00, 100.00, '测试', '13800000000', '测试地址', 'PAID', 'APPROVED', NOW());
SET @a := (SELECT id FROM `order` WHERE order_no = 'GVERFY20261108_A');

INSERT INTO `order` (order_no, group_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status, pay_time)
VALUES ('GVERFY20261108_B', 'GVERFY20261108', @uid, 2, 100.00, 100.00, '测试', '13800000000', '测试地址', 'PAID', 'APPROVED', NOW());
SET @b := (SELECT id FROM `order` WHERE order_no = 'GVERFY20261108_B');

-- 合单支付单：只挂首子单 A 的 order_id（修复前的真实数据形态）
INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, group_no, paid_at, refund_amount)
VALUES ('GVERFY20261108', @a, @uid, 'MOCK', 200.00, 'SUCCESS', 1, 'GVERFY20261108', NOW(), 0.00);
SET @p := (SELECT id FROM payment WHERE group_no = 'GVERFY20261108');

SELECT '=== 造数结果 ===' AS step;
SELECT id, order_no, group_no, pay_amount, status, refund_status FROM `order` WHERE group_no = 'GVERFY20261108';
SELECT id, pay_no, order_id, group_no, amount, status, refund_amount FROM payment WHERE group_no = 'GVERFY20261108';

-- ============ 修复前路径 ============
SELECT '=== B修复前：按 order_id 定位（应 0 行，退款失败） ===' AS step;
UPDATE payment SET status = 'REFUNDED', refund_amount = COALESCE(refund_amount, 0) + 100.00
WHERE order_id = @b AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED');
SELECT ROW_COUNT() AS matched_rows, status, refund_amount FROM payment WHERE id = @p;

-- 重置为未退，模拟首子单 A 退款（修复前会把整组支付单置 REFUNDED）
UPDATE payment SET status = 'SUCCESS', refund_amount = 0.00 WHERE id = @p;
SELECT '=== A修复前：按 order_id 命中并把整组置 REFUNDED（账实不符） ===' AS step;
UPDATE payment SET status = 'REFUNDED', refund_amount = COALESCE(refund_amount, 0) + 100.00
WHERE order_id = @a AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED');
SELECT ROW_COUNT() AS matched_rows, status, refund_amount, amount AS payment_total FROM payment WHERE id = @p;

-- ============ 修复后路径（代码实际执行的 SQL 语义） ============
UPDATE payment SET status = 'SUCCESS', refund_amount = 0.00 WHERE id = @p;

SELECT '=== B修复后：按 group_no 定位组支付单 ===' AS step;
SELECT id, pay_no, order_id, group_no, amount, status, refund_amount FROM payment
WHERE group_no = 'GVERFY20261108' AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED') LIMIT 1;

UPDATE payment SET refund_no = 'R_AFTER_B', refund_time = NOW(),
       refund_amount = COALESCE(refund_amount, 0) + 100.00
WHERE id = @p AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED');
SET @total1 := (SELECT refund_amount FROM payment WHERE id = @p);
UPDATE payment SET status = IF(@total1 >= amount, 'REFUNDED', 'PARTIALLY_REFUNDED')
WHERE id = @p AND refund_amount = @total1;
SELECT 'B退款后' AS step, status, refund_amount, amount AS payment_total FROM payment WHERE id = @p;

SELECT '=== A修复后：再退 100，累计 200 才置 REFUNDED ===' AS step;
UPDATE payment SET refund_no = 'R_AFTER_A', refund_time = NOW(),
       refund_amount = COALESCE(refund_amount, 0) + 100.00
WHERE id = @p AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED');
SET @total2 := (SELECT refund_amount FROM payment WHERE id = @p);
UPDATE payment SET status = IF(@total2 >= amount, 'REFUNDED', 'PARTIALLY_REFUNDED')
WHERE id = @p AND refund_amount = @total2;
SELECT 'A退款后' AS step, status, refund_amount, amount AS payment_total FROM payment WHERE id = @p;

-- 重复退款：支付单已 REFUNDED 后定位器查不到，更新 0 行
SELECT '=== 重复退款：REFUNDED 后不再命中（0 行） ===' AS step;
UPDATE payment SET refund_amount = COALESCE(refund_amount, 0) + 100.00
WHERE id = @p AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED');
SELECT ROW_COUNT() AS matched_rows, status, refund_amount FROM payment WHERE id = @p;

-- ============ 清理 ============
DELETE FROM payment WHERE group_no = 'GVERFY20261108';
DELETE FROM `order` WHERE group_no = 'GVERFY20261108';
DELETE FROM order_group WHERE group_no = 'GVERFY20261108';
SELECT '=== 清理后残留（应为 0/0/0） ===' AS step;
SELECT (SELECT COUNT(*) FROM payment WHERE group_no = 'GVERFY20261108') AS payment_left,
       (SELECT COUNT(*) FROM `order` WHERE group_no = 'GVERFY20261108') AS order_left,
       (SELECT COUNT(*) FROM order_group WHERE group_no = 'GVERFY20261108') AS group_left;
