-- P1-3：合单超时逐子单取消后组状态跟随（修复前 / 修复后）
USE fresh_ecommerce;
SET @uid := (SELECT id FROM user ORDER BY id LIMIT 1);

DELETE FROM `order` WHERE group_no = 'GGVERFY20261108';
DELETE FROM order_group WHERE group_no = 'GGVERFY20261108';

INSERT INTO order_group (group_no, user_id, merchant_count, total_amount, pay_amount, status)
VALUES ('GGVERFY20261108', @uid, 2, 100.00, 100.00, 'CREATED');
INSERT INTO `order` (order_no, group_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status)
VALUES ('GGVERFY20261108_A', 'GGVERFY20261108', @uid, 1, 40.00, 40.00, '测试', '13800000000', '测试地址', 'CREATED', 'NONE');
INSERT INTO `order` (order_no, group_no, user_id, merchant_id, total_amount, pay_amount,
                    receiver_name, receiver_phone, receiver_address, status, refund_status)
VALUES ('GGVERFY20261108_B', 'GGVERFY20261108', @uid, 2, 60.00, 60.00, '测试', '13800000000', '测试地址', 'CREATED', 'NONE');

SELECT '=== 造数：组 CREATED，两子单 CREATED ===' AS step;
SELECT group_no, status FROM order_group WHERE group_no = 'GGVERFY20261108';
SELECT order_no, status FROM `order` WHERE group_no = 'GGVERFY20261108' ORDER BY id;

-- 修复前：只取消子单，组状态无人收尾
UPDATE `order` SET status = 'CANCELLED', cancel_reason = '超时未支付'
WHERE group_no = 'GGVERFY20261108';
SELECT '=== 修复前：子单全部取消，组仍停在 CREATED ===' AS step;
SELECT group_no, status FROM order_group WHERE group_no = 'GGVERFY20261108';

-- 修复后：最后一个子单取消后，系统收尾关闭组（代码 closeGroupIfAllChildrenCancelled 的 SQL 语义）
SELECT '=== 修复后：组内已无活跃子单 → 关闭组 ===' AS step;
SET @alive := (SELECT COUNT(*) FROM `order`
               WHERE group_no = 'GGVERFY20261108' AND status <> 'CANCELLED');
SELECT @alive AS active_children;
UPDATE order_group SET status = 'CLOSED', close_reason = 'TIMEOUT', update_time = NOW()
WHERE group_no = 'GGVERFY20261108' AND status = 'CREATED' AND @alive = 0;
SELECT ROW_COUNT() AS closed_rows;
SELECT group_no, status, close_reason FROM order_group WHERE group_no = 'GGVERFY20261108';

DELETE FROM `order` WHERE group_no = 'GGVERFY20261108';
DELETE FROM order_group WHERE group_no = 'GGVERFY20261108';
SELECT '=== 清理后残留（应为 0/0） ===' AS step;
SELECT (SELECT COUNT(*) FROM `order` WHERE group_no = 'GGVERFY20261108') AS order_left,
       (SELECT COUNT(*) FROM order_group WHERE group_no = 'GGVERFY20261108') AS group_left;
