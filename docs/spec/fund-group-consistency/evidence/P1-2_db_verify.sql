-- P1-2：PENDING 唯一约束实测（连接串需带 --force 以便第二条插入失败后继续执行清理）
USE fresh_ecommerce;
SET @uid := (SELECT id FROM user ORDER BY id LIMIT 1);

DELETE FROM payment WHERE pay_no LIKE 'PVERFY20261108%';
DELETE FROM `order` WHERE order_no LIKE 'OVERFY20261108%';

INSERT INTO `order` (order_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status)
VALUES ('OVERFY20261108', @uid, 1, 100.00, 100.00, '测试', '13800000000', '测试地址', 'CREATED', 'NONE');
SET @oid := (SELECT id FROM `order` WHERE order_no = 'OVERFY20261108');

INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock)
VALUES ('PVERFY20261108_1', @oid, @uid, 'MOCK', 100.00, 'PENDING', 1);
SELECT '=== 第一张 PENDING 插入成功 ===' AS step;
SELECT id, pay_no, status, pending_key FROM payment WHERE order_id = @oid;

INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock)
VALUES ('PVERFY20261108_2', @oid, @uid, 'MOCK', 100.00, 'PENDING', 1);
SELECT '=== 第二张 PENDING 应被唯一键拦截（ERROR 1062） ===' AS step;
SELECT COUNT(*) AS pending_count FROM payment WHERE order_id = @oid AND status = 'PENDING';

-- 模拟取消把旧单置 FAILED，再重新发起应允许（失败单不占用唯一键）
UPDATE payment SET status = 'FAILED' WHERE pay_no = 'PVERFY20261108_1';
INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock)
VALUES ('PVERFY20261108_3', @oid, @uid, 'MOCK', 100.00, 'PENDING', 1);
SELECT '=== 旧单失败后可重新发起（仍只有 1 张 PENDING） ===' AS step;
SELECT pay_no, status, pending_key FROM payment WHERE order_id = @oid ORDER BY id;

DELETE FROM payment WHERE pay_no LIKE 'PVERFY20261108%';
DELETE FROM `order` WHERE order_no LIKE 'OVERFY20261108%';
SELECT '=== 清理后残留（应为 0） ===' AS step;
SELECT COUNT(*) AS left_rows FROM payment WHERE pay_no LIKE 'PVERFY20261108%';
