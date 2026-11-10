-- 演示环境种子数据修正（2026-11-07）
-- 目标：秒杀对账全绿、库存账实一致、门店/区域/运力可用、风控与审计有演示数据、清理联调残留
SET NAMES utf8mb4;
START TRANSACTION;

-- ------------------------------------------------------------------
-- 1. 秒杀种子：删除 42 条无订单、无流水的占位成交记录
--    真实成交仅保留 order_id 已关联的 2 条（订单 134/135）
-- ------------------------------------------------------------------
DELETE FROM seckill_order WHERE order_id IS NULL;

-- 剩余额度不得超过商品可售库存；initial_stock 按“剩余 + 实际成交”重设基线
UPDATE seckill_activity a
JOIN (
    SELECT x.id,
           LEAST(x.seckill_stock, COALESCE((SELECT p.stock FROM product p WHERE p.id = x.product_id), 0)) AS new_stock,
           (SELECT COUNT(*) FROM seckill_order so WHERE so.activity_id = x.id) AS sold
    FROM seckill_activity x
) v ON v.id = a.id
SET a.seckill_stock = v.new_stock,
    a.initial_stock = v.new_stock + v.sold;

-- ------------------------------------------------------------------
-- 2. 商品 10 账实差异：product.stock=60，批次可用仅 20
--    依据：商品仍按 60 件在售且秒杀活动占用其库存；补一条 40 件同效期批次
-- ------------------------------------------------------------------
INSERT INTO product_batch (merchant_id, product_id, batch_no, quantity, available_qty, expires_at, unit_cost, status)
SELECT 1, 10, 'INIT-P10-02', 40, 40, '2026-11-11', 298.50, 1
WHERE NOT EXISTS (SELECT 1 FROM product_batch WHERE product_id = 10 AND batch_no = 'INIT-P10-02');

-- ------------------------------------------------------------------
-- 3. 成本价：补齐缺失成本，保证售价毛利 >= 25%（pricing.margin-floor=15%）
-- ------------------------------------------------------------------
UPDATE product SET cost_price = ROUND(price * 0.75, 2)
WHERE cost_price IS NULL AND price > 0;

-- ------------------------------------------------------------------
-- 4. 优惠券模板 claimed_count 与实际 user_coupon 条数对齐
-- ------------------------------------------------------------------
UPDATE coupon_template t
SET t.claimed_count = (SELECT COUNT(*) FROM user_coupon uc WHERE uc.template_id = t.id);

-- ------------------------------------------------------------------
-- 5. 配送区域补结构化区县（原先全为 NULL）
-- ------------------------------------------------------------------
UPDATE delivery_zone SET district = '锦江区,青羊区,金牛区,武侯区,成华区,高新区'
WHERE city LIKE '%成都%' AND zone_name LIKE '%五城%' AND (district IS NULL OR district = '');
UPDATE delivery_zone SET district = '双流区,温江区,郫都区'
WHERE city LIKE '%成都%' AND zone_name LIKE '%双流%' AND (district IS NULL OR district = '');
UPDATE delivery_zone SET district = '朝阳区'
WHERE city LIKE '%北京%' AND (district IS NULL OR district = '');

-- 5b. 半小时达覆盖（与 DemoDataInitializer#initDeliveryZones 同口径）
-- 主城区开启、其余关闭；放在恢复脚本里，保证 --restore-seed 之后开关不会回落成默认 0，
-- 让演示库首页稳定命中「半小时达」实时时效分支（营销文案不写绝对时效）。
UPDATE delivery_zone SET half_hour_supported = 1
WHERE city LIKE '%成都%' AND zone_name LIKE '%五城%';
UPDATE delivery_zone SET half_hour_supported = 0
WHERE NOT (city LIKE '%成都%' AND zone_name LIKE '%五城%');

-- ------------------------------------------------------------------
-- 6. 运力与半小时达演示
--    M1/M3 常开：M1 平台渠道可演示 30 分钟达；M3 自营骑手离演示地址 11km（半径 3km）演示 NO_RIDER
--    M2 08:00-20:00：20:00 后演示非营业
-- ------------------------------------------------------------------
UPDATE merchant SET half_hour_enabled = 1, business_start = '00:00:00', business_end = '23:59:59' WHERE id IN (1, 3);
UPDATE merchant SET half_hour_enabled = 1, business_start = '08:00:00', business_end = '20:00:00' WHERE id = 2;

UPDATE rider SET status = 'IDLE' WHERE status = 'OFFLINE';
UPDATE rider SET latitude = 30.586900, longitude = 103.955600, service_radius_km = 3.00, max_load = 3
WHERE id = 6;

INSERT INTO rider (merchant_id, name, phone, latitude, longitude, status, max_load, service_radius_km)
SELECT 2, '骑手小陈', '13800000007', 30.615000, 104.083000, 'IDLE', 4, 5.00
WHERE NOT EXISTS (SELECT 1 FROM rider WHERE merchant_id = 2 AND name = '骑手小陈');

-- ------------------------------------------------------------------
-- 7. 演示地址：超半径/区县不支持/无坐标/城市不支持 各一条
-- ------------------------------------------------------------------
INSERT INTO address (user_id, receiver, phone, province, city, district, detail, is_default, latitude, longitude)
SELECT 3, '林小满', '13800138001', '四川省', '成都市', '都江堰市', '灌口街道都江堰大道 88 号（超半径演示）', 0, 31.000000, 103.620000
WHERE NOT EXISTS (SELECT 1 FROM address WHERE user_id = 3 AND detail LIKE '%超半径演示%');

INSERT INTO address (user_id, receiver, phone, province, city, district, detail, is_default, latitude, longitude)
SELECT 3, '林小满', '13800138001', '四川省', '成都市', '武侯区', '科华北路 66 号（无坐标演示）', 0, NULL, NULL
WHERE NOT EXISTS (SELECT 1 FROM address WHERE user_id = 3 AND detail LIKE '%无坐标演示%');

INSERT INTO address (user_id, receiver, phone, province, city, district, detail, is_default, latitude, longitude)
SELECT 3, '林小满', '13800138001', '重庆市', '重庆市', '渝中区', '解放碑街道民权路 28 号（城市不支持）', 0, 29.557000, 106.577000
WHERE NOT EXISTS (SELECT 1 FROM address WHERE user_id = 3 AND detail LIKE '%城市不支持%');

-- ------------------------------------------------------------------
-- 8. 跨店合单：保留 128/129 两店订单，修正合单头状态
-- ------------------------------------------------------------------
UPDATE order_group SET status = 'DELIVERED'
WHERE id = 8 AND status <> 'DELIVERED';

-- ------------------------------------------------------------------
-- 9. 清理联调订单 125/126/127/130/131/132/133
--    其中 127/130/131/132/133 为已履约订单，先回滚库存再删流水与订单
-- ------------------------------------------------------------------
UPDATE product p
JOIN (SELECT 1 AS pid, 5 AS qty UNION ALL SELECT 3, 3 UNION ALL SELECT 4, 1) x ON x.pid = p.id
SET p.stock = p.stock + x.qty
WHERE EXISTS (SELECT 1 FROM `order` WHERE id IN (127,130,131,132,133));

UPDATE product_batch b
JOIN (SELECT 1 AS pid, 5 AS qty UNION ALL SELECT 3, 3 UNION ALL SELECT 4, 1) x ON x.pid = b.product_id
SET b.available_qty = b.available_qty + x.qty
WHERE EXISTS (SELECT 1 FROM `order` WHERE id IN (127,130,131,132,133));

DELETE sl FROM stock_log sl
JOIN `order` o ON o.order_no = sl.biz_no
WHERE o.id IN (125,126,127,130,131,132,133);

DELETE FROM aftersale_ticket WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM green_ledger WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM invoice WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM logistics_trace WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM order_item WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM order_item_batch WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM order_item_promo WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM order_refund WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM payment WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM platform_shipment WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM platform_ticket WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM presale_order WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM review WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM sla_alert WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM temperature_record WHERE order_id IN (125,126,127,130,131,132,133);
DELETE FROM `order` WHERE id IN (125,126,127,130,131,132,133);

-- ------------------------------------------------------------------
-- 10. 清理联调用户 20–24（e2e/rc/邮箱测试）及其 6 笔已取消订单
-- ------------------------------------------------------------------
DELETE sl FROM stock_log sl
JOIN `order` o ON o.order_no = sl.biz_no
WHERE o.user_id BETWEEN 20 AND 24;
DELETE FROM aftersale_ticket WHERE user_id BETWEEN 20 AND 24;
DELETE FROM green_ledger WHERE user_id BETWEEN 20 AND 24;
DELETE FROM invoice WHERE user_id BETWEEN 20 AND 24;
DELETE FROM logistics_trace WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM order_item_batch WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM order_item_promo WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM order_refund WHERE user_id BETWEEN 20 AND 24;
DELETE FROM payment WHERE user_id BETWEEN 20 AND 24;
DELETE FROM platform_shipment WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM platform_ticket WHERE user_id BETWEEN 20 AND 24;
DELETE FROM presale_order WHERE user_id BETWEEN 20 AND 24;
DELETE FROM review WHERE user_id BETWEEN 20 AND 24;
DELETE FROM sla_alert WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM temperature_record WHERE order_id IN (SELECT id FROM `order` WHERE user_id BETWEEN 20 AND 24);
DELETE FROM `order` WHERE user_id BETWEEN 20 AND 24;
DELETE FROM order_group WHERE user_id BETWEEN 20 AND 24;
DELETE FROM address WHERE user_id BETWEEN 20 AND 24;
DELETE FROM user_coupon WHERE user_id BETWEEN 20 AND 24;
DELETE FROM cart_item WHERE user_id BETWEEN 20 AND 24;
DELETE FROM user_behavior WHERE user_id BETWEEN 20 AND 24;
DELETE FROM points_ledger WHERE user_id BETWEEN 20 AND 24;
DELETE FROM notification WHERE user_id BETWEEN 20 AND 24;
DELETE FROM seckill_order WHERE user_id BETWEEN 20 AND 24;
DELETE FROM rider WHERE user_id BETWEEN 20 AND 24;
DELETE FROM card_key WHERE user_id BETWEEN 20 AND 24;
DELETE FROM `user` WHERE id BETWEEN 20 AND 24;

-- ------------------------------------------------------------------
-- 11. 运力风险演示订单：已支付、承诺半小时达、原因 NO_RIDER
-- ------------------------------------------------------------------
UPDATE `order`
SET delivery_mode = 'HALF_HOUR',
    delivery_reason_code = 'NO_RIDER',
    capacity_risk = 1,
    capacity_risk_reason = 'NO_RIDER',
    capacity_risk_at = NOW(),
    eta_minutes = 30,
    expected_arrival_time = DATE_ADD(created_at, INTERVAL 30 MINUTE),
    rider_id = NULL,
    rider_name = NULL,
    updated_at = NOW()
WHERE id = 2;

-- ------------------------------------------------------------------
-- 12. 价格变更审计：手动改价（含一条低于毛利下限）、智能定价留痕
-- ------------------------------------------------------------------
INSERT INTO product_price_log (product_id, merchant_id, old_price, new_price, source, operator_id, ref_id, created_at)
SELECT 7, 1, 35.80, 29.00, 'MANUAL', 2, NULL, '2026-11-05 15:00:00'
WHERE NOT EXISTS (SELECT 1 FROM product_price_log WHERE product_id = 7 AND old_price = 35.80 AND new_price = 29.00);
INSERT INTO product_price_log (product_id, merchant_id, old_price, new_price, source, operator_id, ref_id, created_at)
SELECT 7, 1, 29.00, 35.80, 'MANUAL', 2, NULL, '2026-11-06 09:00:00'
WHERE NOT EXISTS (SELECT 1 FROM product_price_log WHERE product_id = 7 AND old_price = 29.00 AND new_price = 35.80);
INSERT INTO product_price_log (product_id, merchant_id, old_price, new_price, source, operator_id, ref_id, created_at)
SELECT 1, 1, 42.90, 39.90, 'DYNAMIC_PRICING', NULL, 1, '2026-11-06 10:00:00'
WHERE NOT EXISTS (SELECT 1 FROM product_price_log WHERE product_id = 1 AND old_price = 42.90 AND new_price = 39.90);

-- ------------------------------------------------------------------
-- 13. 风控事件：REJECT 与 PASS 均有可看记录
-- ------------------------------------------------------------------
INSERT INTO risk_event (scene, subject_type, subject_id, rule_code, evidence, decision, created_at)
SELECT 'SECKILL', 'USER', '22', 'SECKILL_DEVICE_DAILY_LIMIT', '同一设备当日第 4 次抢购，超过 3 次上限', 'REJECT', '2026-11-07 10:12:00'
WHERE NOT EXISTS (SELECT 1 FROM risk_event WHERE rule_code = 'SECKILL_DEVICE_DAILY_LIMIT');
INSERT INTO risk_event (scene, subject_type, subject_id, rule_code, evidence, decision, created_at)
SELECT 'SECKILL', 'USER', '3', 'SECKILL_USER_DAILY_LIMIT', '当日第 1 次抢购，额度内放行', 'PASS', '2026-11-07 10:15:00'
WHERE NOT EXISTS (SELECT 1 FROM risk_event WHERE rule_code = 'SECKILL_USER_DAILY_LIMIT');
INSERT INTO risk_event (scene, subject_type, subject_id, rule_code, evidence, decision, created_at)
SELECT 'PRICE_CHANGE', 'PRODUCT', '7', 'PRICE_BELOW_COST', '改价 29.00，毛利 7.4% 低于下限 15%', 'REJECT', '2026-11-05 15:00:00'
WHERE NOT EXISTS (SELECT 1 FROM risk_event WHERE rule_code = 'PRICE_BELOW_COST');
INSERT INTO risk_event (scene, subject_type, subject_id, rule_code, evidence, decision, created_at)
SELECT 'STORE', 'STORE', '1', 'STORE_COORD_OUT_OF_BOUNDS', '门店坐标在成都市域范围内，校验通过', 'PASS', '2026-11-07 09:30:00'
WHERE NOT EXISTS (SELECT 1 FROM risk_event WHERE rule_code = 'STORE_COORD_OUT_OF_BOUNDS');

-- ------------------------------------------------------------------
-- 14. 竞品快照演示：空成功批次 + DEGRADED 批次各一条
-- ------------------------------------------------------------------
INSERT INTO comp_crawl_batch (batch_key, competitor, captured_at, source, evidence_level, endpoint_count, reported_total, actual_count, success_count, empty_success_count, status, status_reason, note)
SELECT 'seed-hema-empty-20261107', 'HEMA', '2026-11-07 10:00:00', 'seed', 'L2', 5, 12, 0, 5, 3, 'OK', NULL, '5 个接口均返回 200 但结构为空（空成功），上报 12 与实际 0'
WHERE NOT EXISTS (SELECT 1 FROM comp_crawl_batch WHERE batch_key = 'seed-hema-empty-20261107');
INSERT INTO comp_crawl_batch (batch_key, competitor, captured_at, source, evidence_level, endpoint_count, reported_total, actual_count, success_count, empty_success_count, status, status_reason, note)
SELECT 'seed-meituan-degraded-20261107', 'MEITUAN', '2026-11-07 11:00:00', 'seed', 'L2', 6, 20, 0, 0, 0, 'DEGRADED', '登录态失效，实采 0/上报 20', '风控拦截，需人工复核'
WHERE NOT EXISTS (SELECT 1 FROM comp_crawl_batch WHERE batch_key = 'seed-meituan-degraded-20261107');

-- ------------------------------------------------------------------
-- 15. 数据质量事件：记录本轮已修复的库存差异（RESOLVED，供演示查看）
-- ------------------------------------------------------------------
INSERT INTO data_quality_event (domain, rule_code, severity, biz_key, detail, status, handled_by, handled_at, event_day, created_at)
SELECT 'STOCK', 'STOCK_BATCH_DIFF', 'WARN', 'product:10', '商品10库存60与批次可用20差异40，已补批次 INIT-P10-02 (+40)', 'RESOLVED', 2, NOW(), '2026-11-07', '2026-11-07 14:00:00'
WHERE NOT EXISTS (SELECT 1 FROM data_quality_event WHERE rule_code = 'STOCK_BATCH_DIFF' AND biz_key = 'product:10');

-- ------------------------------------------------------------------
-- 16. 商品 1 批次合计与商品库存对齐（历史销售未回写批次可用量）
-- ------------------------------------------------------------------
UPDATE product p
SET p.stock = (SELECT SUM(b.available_qty) FROM product_batch b WHERE b.product_id = p.id AND b.status = 1)
WHERE p.id = 1;

INSERT INTO stock_log (merchant_id, product_id, change_qty, before_stock, after_stock, biz_type, biz_no, remark, created_at)
SELECT 1, 1, 15, 195, 210, 'MANUAL', 'SEED-FIX-20261107-P1', '批次盘点差异修正：商品库存对齐批次可用量合计', '2026-11-07 14:30:00'
WHERE NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'SEED-FIX-20261107-P1');

-- ------------------------------------------------------------------
-- 17. 清理测试用户后再次对齐券模板计数
-- ------------------------------------------------------------------
UPDATE coupon_template t
SET t.claimed_count = (SELECT COUNT(*) FROM user_coupon uc WHERE uc.template_id = t.id);

-- ------------------------------------------------------------------
-- 18. 运力风险演示订单（自营门店 3，承诺半小时达但骑手 3km 半径无法覆盖 11.85km）
--     同时还原订单 2 的原始配送方式，避免平台单被误判为运力风险
-- ------------------------------------------------------------------
UPDATE `order`
SET delivery_mode = 'STANDARD', delivery_reason_code = NULL, capacity_risk = 0,
    capacity_risk_reason = NULL, capacity_risk_at = NULL, eta_minutes = NULL,
    rider_id = 4, rider_name = '骑手阿速', updated_at = NOW()
WHERE id = 2 AND capacity_risk = 1;

INSERT INTO `order` (order_no, group_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
                     status, delivery_type, delivery_mode, delivery_reason_code, capacity_risk, capacity_risk_reason,
                     capacity_risk_at, expected_arrival_time, delivery_distance_km, eta_minutes,
                     receiver_name, receiver_phone, receiver_address, pay_time, created_at, updated_at,
                     order_type, fulfillment_mode, delivery_channel, traffic_source)
SELECT 'FDEMO0009RISK', 'FDEMO0009RISK', 3, 3, 1, 25.90, 0.00, 25.90,
       'PAID', 'COLD_CHAIN', 'HALF_HOUR', 'NO_RIDER', 1, 'NO_RIDER',
       NOW(), DATE_ADD(NOW(), INTERVAL 30 MINUTE), 11.85, 30,
       '演示消费者', '13800000003', '四川省成都市武侯区天府大道北段 100 号 鲜达大厦 808 室',
       NOW(), NOW(), NOW(), 'NORMAL', 'HOLD', 'SELF', 'natural'
WHERE NOT EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0009RISK');

INSERT INTO order_item (order_id, product_id, spec_id, spec_name, spec_weight, product_name, product_image,
                        price, discount_amount, promo_type, quantity, freshness_level, created_at)
SELECT o.id, 17, NULL, NULL, NULL, '冷鲜鸡胸肉 500g', NULL, 25.90, 0.00, 'NONE', 1, 'FRESH', NOW()
FROM `order` o WHERE o.order_no = 'FDEMO0009RISK'
AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.id);

INSERT INTO order_item_batch (order_id, order_item_id, product_id, batch_id, quantity)
SELECT oi.order_id, oi.id, 17,
       (SELECT b.id FROM product_batch b WHERE b.product_id = 17 AND b.status = 1 ORDER BY b.id LIMIT 1),
       1
FROM order_item oi JOIN `order` o ON o.id = oi.order_id
WHERE o.order_no = 'FDEMO0009RISK'
AND NOT EXISTS (SELECT 1 FROM order_item_batch x WHERE x.order_id = oi.order_id);

INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, paid_at, group_no)
SELECT 'PAYFDEMO0009RISK', o.id, 3, 'MOCK', 25.90, 'SUCCESS', 1, NOW(), 'FDEMO0009RISK'
FROM `order` o WHERE o.order_no = 'FDEMO0009RISK'
AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.pay_no = 'PAYFDEMO0009RISK');

UPDATE product p SET p.stock = p.stock - 1
WHERE p.id = 17 AND EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0009RISK')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'FDEMO0009RISK' AND biz_type = 'ORDER_RESERVE');
UPDATE product_batch b SET b.available_qty = b.available_qty - 1
WHERE b.product_id = 17 AND b.status = 1
  AND EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0009RISK')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'FDEMO0009RISK' AND biz_type = 'ORDER_RESERVE');

INSERT INTO stock_log (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock, biz_type, biz_no, remark, created_at)
SELECT 3, 17, 17, -1,
       (SELECT p.stock FROM product p WHERE p.id = 17) + 1,
       (SELECT p.stock FROM product p WHERE p.id = 17),
       'ORDER_RESERVE', 'FDEMO0009RISK', '运力风险演示订单占用库存', NOW()
WHERE EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0009RISK')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'FDEMO0009RISK' AND biz_type = 'ORDER_RESERVE');

-- ------------------------------------------------------------------
-- 19. 清理 11-06 联调合单头（订单本身保留，group_no 回退为自身单号）
-- ------------------------------------------------------------------
UPDATE `order` o
JOIN order_group g ON g.group_no = o.group_no
SET o.group_no = o.order_no
WHERE g.id BETWEEN 1 AND 7;
DELETE FROM order_group WHERE id BETWEEN 1 AND 7;

-- ------------------------------------------------------------------
-- 20. 商品 17 账实差异：清理联调单时批次与商品库存各回补一支，回补后仍差 1
--     依据：批次可用量逐笔记录出库，粒度更细，按批次合计对齐商品库存并留痕
-- ------------------------------------------------------------------
UPDATE product p
SET p.stock = (SELECT SUM(b.available_qty) FROM product_batch b WHERE b.product_id = p.id AND b.status = 1)
WHERE p.id = 17
  AND p.stock > (SELECT SUM(b.available_qty) FROM product_batch b WHERE b.product_id = p.id AND b.status = 1);

INSERT INTO stock_log (merchant_id, product_id, change_qty, before_stock, after_stock, biz_type, biz_no, remark, created_at)
SELECT 3, 17, -1, 36, 35, 'MANUAL', 'SEED-FIX-20261107-P17', '批次盘点差异修正：商品库存对齐批次可用量合计', '2026-11-07 23:10:00'
WHERE NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'SEED-FIX-20261107-P17');

-- ------------------------------------------------------------------
-- 21. 配送降级演示地址
--     - 82 保持空坐标（DemoDataInitializer 回填时按 detail 标记跳过）
--     - 84 龙泉驿区：在门店 30km 半径内，但不在冷链区县清单内，冷链单命中「区县不支持」
-- ------------------------------------------------------------------
UPDATE address
SET latitude = NULL, longitude = NULL
WHERE user_id = 3 AND detail LIKE '%无坐标演示%';

INSERT INTO address (user_id, receiver, phone, province, city, district, detail, is_default, in_cold_zone, latitude, longitude, created_at, updated_at)
SELECT 3, '演示消费者', '13800000003', '四川省', '成都市', '龙泉驿区',
       '大面街道成龙大道二段 888 号（区县不支持冷链演示）', 0, 0,
       30.650000, 104.180000, NOW(), NOW()
WHERE NOT EXISTS (SELECT 1 FROM address WHERE user_id = 3 AND detail LIKE '%区县不支持冷链演示%');

-- ------------------------------------------------------------------
-- 22. 订单详情演示：多规格商品 + 优惠明细（小盒 250g ×2，会员优惠 2 元）
--     账实同步：商品/批次各减 2，写 ORDER_RESERVE 流水，券计数不受影响
-- ------------------------------------------------------------------
INSERT INTO `order` (order_no, group_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
                     status, delivery_type, delivery_mode, delivery_distance_km, eta_minutes,
                     receiver_name, receiver_phone, receiver_address, pay_time, ship_time, receive_time,
                     created_at, updated_at, order_type, member_discount, discount_amount,
                     refund_status, partial_refund_amount, fulfillment_mode, delivery_channel)
SELECT 'FDEMO0010SPEC', 'FDEMO0010SPEC', 3, 1, 1, 79.80, 0.00, 79.80,
       'COMPLETED', 'NORMAL', 'STANDARD', 12.96, 45,
       '演示消费者', '13800000003', '四川省成都市武侯区天府大道北段 100 号 鲜达大厦 808 室',
       '2026-11-07 22:55:00', '2026-11-07 23:10:00', '2026-11-07 23:40:00',
       '2026-11-07 22:55:00', '2026-11-07 23:40:00', 'NORMAL', 2.00, 2.00,
       'NONE', 0.00, 'HOLD', 'SELF'
WHERE NOT EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0010SPEC');

SET @demo_oid = (SELECT id FROM `order` WHERE order_no = 'FDEMO0010SPEC' LIMIT 1);

INSERT INTO order_item (order_id, product_id, spec_id, spec_name, spec_weight, product_name, price,
                        discount_amount, promo_type, quantity, freshness_level, created_at)
SELECT @demo_oid, 3, 6, '小盒 250g', 250, '丹东 99 草莓 2盒装', 39.90, 1.00, 'MEMBER', 2, 'FRESH',
       '2026-11-07 22:55:00'
WHERE NOT EXISTS (SELECT 1 FROM order_item WHERE order_id = @demo_oid AND product_id = 3 AND spec_id = 6);

SET @demo_item = (SELECT id FROM order_item WHERE order_id = @demo_oid ORDER BY id LIMIT 1);

INSERT INTO order_item_promo (order_id, order_item_id, promo_type, discount_amount, sort_no, created_at)
SELECT @demo_oid, @demo_item, 'MEMBER', 2.00, 0, '2026-11-07 22:55:00'
WHERE NOT EXISTS (SELECT 1 FROM order_item_promo WHERE order_id = @demo_oid);

INSERT INTO order_item_batch (order_id, order_item_id, product_id, batch_id, quantity, created_at)
SELECT @demo_oid, @demo_item, 3, 3, 2, '2026-11-07 22:55:00'
WHERE NOT EXISTS (SELECT 1 FROM order_item_batch WHERE order_id = @demo_oid);

INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, transaction_id, created_at, paid_at)
SELECT 'PFDEMO0010SPEC', @demo_oid, 3, 'WECHAT', 79.80, 'SUCCESS', 1, 'WECHATDEMO0010SPEC',
       '2026-11-07 22:55:00', '2026-11-07 22:55:05'
WHERE NOT EXISTS (SELECT 1 FROM payment WHERE pay_no = 'PFDEMO0010SPEC');

UPDATE product SET stock = stock - 2 WHERE id = 3 AND stock >= 2
  AND EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0010SPEC')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'FDEMO0010SPEC');

INSERT INTO stock_log (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock, biz_type, biz_no, remark, created_at)
SELECT 1, 3, 3, -2, 79, 77, 'ORDER_RESERVE', 'FDEMO0010SPEC', '演示订单：多规格商品下单扣减', '2026-11-07 22:55:00'
WHERE EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0010SPEC')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'FDEMO0010SPEC');

UPDATE product_batch SET available_qty = available_qty - 2 WHERE id = 3 AND available_qty = 79
  AND EXISTS (SELECT 1 FROM `order` WHERE order_no = 'FDEMO0010SPEC')
  AND EXISTS (SELECT 1 FROM stock_log WHERE biz_no = 'FDEMO0010SPEC');

-- ------------------------------------------------------------------
-- 23. 同一商品同时具备「手动改价 + 智能定价 + 低于毛利告警」，供价格变更页首屏演示
-- ------------------------------------------------------------------
INSERT INTO product_price_log (product_id, merchant_id, old_price, new_price, source, operator_id, ref_id, created_at)
SELECT 7, 1, 35.80, 29.00, 'DYNAMIC_PRICING', NULL, 1, '2026-11-06 10:00:00'
WHERE NOT EXISTS (
  SELECT 1 FROM product_price_log
  WHERE product_id = 7 AND source = 'DYNAMIC_PRICING' AND created_at = '2026-11-06 10:00:00'
);

COMMIT;
