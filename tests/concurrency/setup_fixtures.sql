-- 并发压测一次性夹具（仅在 fresh_conc 克隆库使用，不触碰 fresh_ecommerce）
USE fresh_conc;

-- 0) 清理上一轮残留（按固定 id 前缀）
DELETE FROM stock_log WHERE merchant_id = 1 AND product_id IN (900001,900002,900003);
DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 900001 AND 900080);
DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 900001 AND 900080);
DELETE FROM `order` WHERE user_id BETWEEN 900001 AND 900080;
DELETE FROM seckill_order WHERE activity_id IN (900001,900002) OR user_id BETWEEN 900001 AND 900080;
DELETE FROM user_coupon WHERE user_id BETWEEN 900001 AND 900080 OR template_id IN (900001,900002,900003);
DELETE FROM risk_event WHERE subject_id = 'conc_devlimit' OR subject_id BETWEEN '900001' AND '900080'
       OR evidence LIKE '%activityId=90000%' OR evidence LIKE '%templateId=90000%';
DELETE FROM seckill_activity WHERE id IN (900001,900002);
DELETE FROM coupon_template WHERE id IN (900001,900002,900003);
DELETE FROM address WHERE id BETWEEN 900001 AND 900080;
DELETE FROM product WHERE id IN (900001,900002,900003);
DELETE FROM `user` WHERE id BETWEEN 900001 AND 900080;

-- 1) 80 个一次性用户 + 默认地址（复用演示账号的用户/地址，保证冷链可达）
SET @pw := (SELECT password FROM `user` WHERE username = 'user');
INSERT INTO `user` (id, username, password, nickname, phone, role, status, member_level_id, growth, points)
WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n + 1 FROM seq WHERE n < 80)
SELECT 900000 + n, CONCAT('conc_u', LPAD(n, 3, '0')), @pw, CONCAT('压测用户', n),
       CONCAT('1990000', LPAD(n, 4, '0')), 'USER', 1, 1, 0, 0
FROM seq;

INSERT INTO address (id, user_id, receiver, phone, province, city, district, detail,
                     is_default, in_cold_zone, latitude, longitude)
WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n + 1 FROM seq WHERE n < 80)
SELECT 900000 + n, 900000 + n, CONCAT('压测用户', n), CONCAT('1990000', LPAD(n, 4, '0')),
       '四川省', '成都市', '武侯区', CONCAT('科华北路 66 号 压测地址 ', n),
       1, 1, 30.639400, 104.063300
FROM seq;

-- 2) 一次性商品（复制种子商品 1 的类目与冷链接属性）
INSERT INTO product (id, merchant_id, category_id, name, subtitle, main_image, images, price,
                     cost_price, original_price, stock, unit, origin_place, shelf_life_days,
                     freshness_level, cold_chain_required, temp_zone, sales, status, description,
                     alert_threshold)
SELECT 900001, merchant_id, category_id, 'CONC压测商品-秒杀末位', subtitle, main_image, images,
       10.00, 8.00, 10.00, 100, unit, origin_place, shelf_life_days,
       freshness_level, cold_chain_required, temp_zone, 0, 1, 'concurrency fixture',
       alert_threshold
FROM product WHERE id = 1;

INSERT INTO product (id, merchant_id, category_id, name, subtitle, main_image, images, price,
                     cost_price, original_price, stock, unit, origin_place, shelf_life_days,
                     freshness_level, cold_chain_required, temp_zone, sales, status, description,
                     alert_threshold)
SELECT 900002, merchant_id, category_id, 'CONC压测商品-下单取消', subtitle, main_image, images,
       10.00, 8.00, 10.00, 500, unit, origin_place, shelf_life_days,
       freshness_level, cold_chain_required, temp_zone, 0, 1, 'concurrency fixture',
       alert_threshold
FROM product WHERE id = 1;

INSERT INTO product (id, merchant_id, category_id, name, subtitle, main_image, images, price,
                     cost_price, original_price, stock, unit, origin_place, shelf_life_days,
                     freshness_level, cold_chain_required, temp_zone, sales, status, description,
                     alert_threshold)
SELECT 900003, merchant_id, category_id, 'CONC压测商品-秒杀日限', subtitle, main_image, images,
       10.00, 8.00, 10.00, 1000, unit, origin_place, shelf_life_days,
       freshness_level, cold_chain_required, temp_zone, 0, 1, 'concurrency fixture',
       alert_threshold
FROM product WHERE id = 1;

-- 3) 秒杀场次：A1 末位库存 1；A2 库存充足（用于日限拒绝路径）
INSERT INTO seckill_activity (id, title, product_id, seckill_price, seckill_stock, initial_stock,
                              limit_per_user, start_time, end_time, status)
VALUES (900001, 'CONC末位库存秒杀', 900001, 1.00, 1, 1, 1, NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 3 HOUR, 1),
       (900002, 'CONC日限拒绝秒杀', 900003, 1.00, 1000, 1000, 1, NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 3 HOUR, 1);

-- 4) 优惠券模板：T1 总量 1；T2 用于同设备日限拒绝；T3 用于多用户并发领取
INSERT INTO coupon_template (id, template_code, name, type, threshold, amount, discount_rate,
                             discount_cap, total_count, claimed_count, per_limit, scope,
                             start_time, end_time, valid_days, status)
VALUES (900001, 'CONC_T1', 'CONC并发领券-仅1张', 'FULL_REDUCTION', 0.00, 10.00, 1.00, 0.00,
        1, 0, 1, 'ALL', NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 3 HOUR, 30, 1),
       (900002, 'CONC_T2', 'CONC同设备日限', 'FULL_REDUCTION', 0.00, 10.00, 1.00, 0.00,
        1000, 0, 1, 'ALL', NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 3 HOUR, 30, 1),
       (900003, 'CONC_T3', 'CONC多用户抢1张', 'FULL_REDUCTION', 0.00, 10.00, 1.00, 0.00,
        1, 0, 1, 'ALL', NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 3 HOUR, 30, 1);

-- 5) 同设备日限基线：设备 conc_devlimit 今天已领 20 张（阈值 20）
INSERT INTO user_coupon (user_id, template_id, coupon_code, status, claimed_at, expire_at, device_id)
WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n + 1 FROM seq WHERE n < 20)
SELECT 900000 + n, 900002, CONCAT('CONC-DEVLIMIT-', n), 'UNUSED',
       NOW(), NOW() + INTERVAL 30 DAY, 'conc_devlimit'
FROM seq;

-- 6) 秒杀日限基线：用户 900001 今天已有 10 条参与记录（阈值 10）
INSERT INTO seckill_order (activity_id, user_id, order_id, created_at)
WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n + 1 FROM seq WHERE n < 10)
SELECT 900002, 900001, NULL, NOW()
FROM seq;

-- 7) 基线快照（供压测报告对照）
SELECT 'users' k, COUNT(*) v FROM `user` WHERE id BETWEEN 900001 AND 900080
UNION ALL SELECT 'stock_A1', stock FROM product WHERE id = 900001
UNION ALL SELECT 'stock_P2', stock FROM product WHERE id = 900002
UNION ALL SELECT 'stock_A2', stock FROM product WHERE id = 900003
UNION ALL SELECT 'seckill_stock_A1', seckill_stock FROM seckill_activity WHERE id = 900001
UNION ALL SELECT 'coupon_T1_claimed', claimed_count FROM coupon_template WHERE id = 900001
UNION ALL SELECT 'coupon_T3_claimed', claimed_count FROM coupon_template WHERE id = 900003;
