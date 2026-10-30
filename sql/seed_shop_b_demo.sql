-- ============================================================
-- 答辩演示种子：多商家越权（跨商家 IDOR 防护）演示夹具
-- 库：fresh_ecommerce（主演示库，8081 端口实例读取）
-- 说明：
--   * 本脚本幂等，可反复执行；重复执行 = 把夹具重置到演示初始状态
--     （订单 PAID、支付 SUCCESS、退款 APPLIED），演示搞乱后重跑即可还原。
--   * 只新增 3 个固定标记的演示实体（shop_b / demo_buyer_b / 一条订单链），
--     不修改 shop 及任何现有演示数据。
--   * 固定标记：用户 shop_b / demo_buyer_b，
--     单号 FDEMO_SHOP_B_ORDER01 / 支付单 FDEMO_SHOP_B_PAY01 / 退款单 FDEMO_SHOP_B_REF01。
-- 执行：mysql -h127.0.0.1 -P3306 -uroot -p123456 --default-character-set=utf8 fresh_ecommerce < sql/seed_shop_b_demo.sql
-- ============================================================

-- 1) 商家B 账号：shop_b，密码与 shop 相同（123456），复用其 BCrypt 哈希
INSERT INTO user (username, password, nickname, phone, role, status)
SELECT 'shop_b', password, '绿色冷鲜坊', '13800000098', 'MERCHANT', 1
FROM user WHERE id = 2
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM user WHERE username='shop_b') x);

-- 2) 商家B 店铺：绿色冷鲜坊（坐标/配送半径沿用 shop，便于地图展示正常；半时达关闭）
INSERT INTO merchant (user_id, shop_name, description, contact_name, contact_phone, address,
                      cold_chain_certified, half_hour_enabled, business_start, business_end,
                      latitude, longitude, delivery_radius_km, audit_status)
SELECT u.id, '绿色冷鲜坊', '演示用第二商家：冷鲜类目小店（答辩演示夹具）', '李老板', '13800000098',
       '四川省成都市高新区演示路 98 号', 1, 0, m.business_start, m.business_end,
       m.latitude + 0.008, m.longitude + 0.008, m.delivery_radius_km, 'APPROVED'
FROM user u JOIN merchant m ON m.id = 1
WHERE u.username = 'shop_b'
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM merchant mm JOIN user uu ON mm.user_id=uu.id
                                 WHERE uu.username='shop_b') x);

-- 变量准备（@buyer 在买家创建后再赋值）
SET @uid_b  := (SELECT id FROM user WHERE username='shop_b');
SET @mid_b  := (SELECT id FROM merchant WHERE user_id=@uid_b);

-- 3) 演示买家（订单归属人，USER 角色）
INSERT INTO user (username, password, nickname, phone, role, status)
SELECT 'demo_buyer_b', password, '演示买家B', '13800000099', 'USER', 1
FROM user WHERE id = 2
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM user WHERE username='demo_buyer_b') x);

SET @buyer  := (SELECT id FROM user WHERE username='demo_buyer_b');

-- 4) 商家B 的商品（肉禽蛋品，图片复用前端自带 chicken.jpg）
INSERT INTO product (merchant_id, category_id, name, subtitle, main_image, price, cost_price,
                     original_price, stock, unit, origin_place, shelf_life_days, freshness_level,
                     cold_chain_required, temp_zone, sales, status, description, alert_threshold)
SELECT @mid_b, 2, '冷鲜鸡胸肉 500g', '冷链直配 每日新鲜', '/products/chicken.jpg',
       25.90, 18.00, 29.90, 50, '盒', '四川成都', 5, 'FRESH', 1, 'COLD', 12, 1,
       '演示用商品：归商家B（绿色冷鲜坊）所有，用于跨商家越权演示。', 10
FROM DUAL
WHERE @mid_b IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM product WHERE merchant_id=@mid_b AND name='冷鲜鸡胸肉 500g') x);

SET @pid_b := (SELECT id FROM product WHERE merchant_id=@mid_b AND name='冷鲜鸡胸肉 500g' LIMIT 1);

-- 5) 商家B 的 PAID 订单（买家=演示买家B，买 1 盒鸡胸肉）
INSERT INTO `order` (order_no, user_id, merchant_id, total_amount, freight_amount, pay_amount,
                     status, delivery_type, delivery_mode, receiver_name, receiver_phone,
                     receiver_address, pay_time, order_type, fulfillment_mode)
SELECT 'FDEMO_SHOP_B_ORDER01', @buyer, @mid_b, 25.90, 0.00, 25.90,
       'PAID', 'NORMAL', 'STANDARD', '演示买家B', '13800000099',
       '四川省成都市高新区演示路 99 号', NOW(), 'NORMAL', 'HOLD'
FROM DUAL
WHERE @buyer IS NOT NULL AND @mid_b IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM `order` WHERE order_no='FDEMO_SHOP_B_ORDER01') x);

SET @oid_b := (SELECT id FROM `order` WHERE order_no='FDEMO_SHOP_B_ORDER01' LIMIT 1);

-- 6) 订单明细
INSERT INTO order_item (order_id, product_id, product_name, product_image, price, quantity, freshness_level)
SELECT @oid_b, @pid_b, '冷鲜鸡胸肉 500g', '/products/chicken.jpg', 25.90, 1, 'FRESH'
FROM DUAL
WHERE @oid_b IS NOT NULL AND @pid_b IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM order_item WHERE order_id=@oid_b AND product_id=@pid_b) x);

-- 7) 成功支付单（退款审核前置条件：必须有 SUCCESS 支付记录）
INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, paid_at)
SELECT 'FDEMO_SHOP_B_PAY01', @oid_b, @buyer, 'MOCK', 25.90, 'SUCCESS', 1, NOW()
FROM DUAL
WHERE @oid_b IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM payment WHERE pay_no='FDEMO_SHOP_B_PAY01') x);

-- 8) 待审核退款（FULL，金额=订单实付）
INSERT INTO order_refund (refund_no, order_id, order_no, user_id, merchant_id, kind, amount, reason, status)
SELECT 'FDEMO_SHOP_B_REF01', @oid_b, 'FDEMO_SHOP_B_ORDER01', @buyer, @mid_b, 'FULL', 25.90,
       '商品包装破损，申请全额退款', 'APPLIED'
FROM DUAL
WHERE @oid_b IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM (SELECT 1 FROM order_refund WHERE refund_no='FDEMO_SHOP_B_REF01') x);

-- ============ 重置区：无条件把夹具刷回演示初始状态（幂等） ============
UPDATE `order` SET status='PAID', refund_status='APPLIED', refund_no='FDEMO_SHOP_B_REF01',
  refund_reason='商品包装破损，申请全额退款', refund_amount=25.90, refund_time=NULL,
  refund_audit_remark=NULL, refund_apply_time=NOW(), cancel_reason=NULL, pay_time=NOW(),
  ship_time=NULL, receive_time=NULL
WHERE order_no='FDEMO_SHOP_B_ORDER01';

UPDATE order_refund SET status='APPLIED', audit_time=NULL, refund_time=NULL, audit_remark=NULL
WHERE refund_no='FDEMO_SHOP_B_REF01';

UPDATE payment SET status='SUCCESS', refund_no=NULL, refund_amount=NULL, refund_time=NULL, paid_at=NOW()
WHERE pay_no='FDEMO_SHOP_B_PAY01';

-- ============ 自检输出 ============
SELECT '=== seed_shop_b_demo 自检 ===' AS info;
SELECT u.username, u.id AS user_id, m.id AS merchant_id, m.shop_name, m.audit_status
FROM user u LEFT JOIN merchant m ON m.user_id=u.id
WHERE u.username IN ('shop_b','demo_buyer_b');
SELECT o.order_no, o.status, o.pay_amount, o.refund_status, o.merchant_id
FROM `order` o WHERE o.order_no='FDEMO_SHOP_B_ORDER01';
SELECT r.refund_no, r.status, r.amount FROM order_refund r WHERE r.refund_no='FDEMO_SHOP_B_REF01';
SELECT p.pay_no, p.status, p.amount FROM payment p WHERE p.pay_no='FDEMO_SHOP_B_PAY01';
