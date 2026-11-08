-- P1-1 合单券释放：修复前 / 修复后 SQL 级实测对照
USE fresh_ecommerce;
SET @uid := (SELECT id FROM user ORDER BY id LIMIT 1);
SET @tpl := (SELECT id FROM coupon_template ORDER BY id LIMIT 1);

DELETE FROM user_coupon WHERE coupon_code = 'CPVERFY20261108';
DELETE FROM `order` WHERE group_no = 'GCVERFY20261108';
DELETE FROM order_group WHERE group_no = 'GCVERFY20261108';

INSERT INTO order_group (group_no, user_id, merchant_count, total_amount, pay_amount, status)
VALUES ('GCVERFY20261108', @uid, 2, 100.00, 100.00, 'PAID');
INSERT INTO `order` (order_no, group_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status)
VALUES ('GCVERFY20261108_A', 'GCVERFY20261108', @uid, 1, 40.00, 40.00, '测试', '13800000000', '测试地址', 'PAID', 'NONE');
INSERT INTO `order` (order_no, group_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status)
VALUES ('GCVERFY20261108_B', 'GCVERFY20261108', @uid, 2, 60.00, 60.00, '测试', '13800000000', '测试地址', 'CANCELLED', 'NONE');

-- 券核销在最大子单 B（合单真实核销位置）
INSERT INTO user_coupon (user_id, template_id, coupon_code, status, claimed_at, expire_at, used_at, order_no)
VALUES (@uid, @tpl, 'CPVERFY20261108', 'USED', NOW(), DATE_ADD(NOW(), INTERVAL 30 DAY), NOW(), 'GCVERFY20261108_B');

SELECT '=== 造数：券 USED@B，A 仍 PAID ===' AS step;
SELECT o.order_no, o.status AS order_status, c.status AS coupon_status, c.order_no AS coupon_bound
FROM `order` o LEFT JOIN user_coupon c ON c.order_no = o.order_no
WHERE o.group_no = 'GCVERFY20261108' AND (c.id IS NOT NULL OR o.order_no LIKE '%_B');

-- ============ 修复前：B 单独取消即释放 ============
SELECT '=== 修复前：直接按 order_no 释放（1 行 → 券被释放） ===' AS step;
UPDATE user_coupon SET status = 'UNUSED', used_at = NULL, order_no = NULL
WHERE order_no = 'GCVERFY20261108_B' AND status = 'USED';
SELECT ROW_COUNT() AS released_rows, status AS coupon_status, order_no AS coupon_bound FROM user_coupon WHERE coupon_code = 'CPVERFY20261108';
SELECT COUNT(*) AS active_children_still_using_coupon FROM `order`
WHERE group_no = 'GCVERFY20261108' AND status <> 'CANCELLED';

-- 还原为 USED
UPDATE user_coupon SET status = 'USED', used_at = NOW(), order_no = 'GCVERFY20261108_B'
WHERE coupon_code = 'CPVERFY20261108';

-- ============ 修复后：组内仍有未取消子单 → 不释放 ============
SELECT '=== 修复后：先判断组内活跃子单数 ===' AS step;
SELECT COUNT(*) AS active_children FROM `order`
WHERE group_no = 'GCVERFY20261108' AND status <> 'CANCELLED';
UPDATE user_coupon SET status = 'UNUSED', used_at = NULL, order_no = NULL
WHERE order_no IN ('GCVERFY20261108_A', 'GCVERFY20261108_B') AND status = 'USED'
  AND (SELECT COUNT(*) FROM `order` WHERE group_no = 'GCVERFY20261108' AND status <> 'CANCELLED') = 0;
SELECT ROW_COUNT() AS released_rows_when_sibling_active, status AS coupon_status FROM user_coupon WHERE coupon_code = 'CPVERFY20261108';

-- ============ 修复后：整组全部取消 → 释放 ============
UPDATE `order` SET status = 'CANCELLED' WHERE order_no = 'GCVERFY20261108_A';
SELECT '=== 整组取消后：释放全部子单上的券 ===' AS step;
SELECT COUNT(*) AS active_children FROM `order`
WHERE group_no = 'GCVERFY20261108' AND status <> 'CANCELLED';
UPDATE user_coupon SET status = 'UNUSED', used_at = NULL, order_no = NULL
WHERE order_no IN ('GCVERFY20261108_A', 'GCVERFY20261108_B') AND status = 'USED'
  AND (SELECT COUNT(*) FROM `order` WHERE group_no = 'GCVERFY20261108' AND status <> 'CANCELLED') = 0;
SELECT ROW_COUNT() AS released_rows, status AS coupon_status, order_no AS coupon_bound FROM user_coupon WHERE coupon_code = 'CPVERFY20261108';

-- 清理
DELETE FROM user_coupon WHERE coupon_code = 'CPVERFY20261108';
DELETE FROM `order` WHERE group_no = 'GCVERFY20261108';
DELETE FROM order_group WHERE group_no = 'GCVERFY20261108';
SELECT '=== 清理后残留（应为 0/0/0） ===' AS step;
SELECT (SELECT COUNT(*) FROM user_coupon WHERE coupon_code = 'CPVERFY20261108') AS coupon_left,
       (SELECT COUNT(*) FROM `order` WHERE group_no = 'GCVERFY20261108') AS order_left,
       (SELECT COUNT(*) FROM order_group WHERE group_no = 'GCVERFY20261108') AS group_left;
