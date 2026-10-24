-- ============================================================
-- 演示数据种子脚本（幂等，可重复执行；由 seed.bat / demo.bat 自动调用）
-- 说明：不破坏现有业务数据，仅补齐演示缺口：
--   1. 补货缺货商品（榴莲/草莓/蓝莓/菠菜/大闸蟹等 stock<=5 的商品）
--   2. 促销场次：幂等补建 7 个演示场次（已结束/预订中/进行中/即将开抢），时间对齐整点
--   3. 补充一条 SHIPPED（配送中）订单 + 支付 + 冷链物流轨迹（订单号固定，幂等）
--   4. 补充一条 CREATED（待支付）订单，演示支付 / 超时取消
--   5. 修复骑手姓名乱码
--   6. 补充演示评价（含图片、不同星级）
--   7. 会员等级 + 积分 + 成长值 + 积分流水（会员卡 / 结算页积分抵扣）
--   8. 优惠券模板 4 张 + 每人券包（领券中心 / 我的优惠券 / 下单抵扣）
--   9. 站内信通知（顶部铃铛未读数 / 消息中心 / 商家 SLA 提醒）
--  10. 用户行为埋点（首页「猜你喜欢」个性化推荐数据源）
--  11. 销量日报近 30 天滚动刷新（销量预测 / 热销排行 / 数据分析）
--  12. 秒杀与预售剩余库存回补
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/seed_demo_data.sql
-- ============================================================

-- ---------- 1. 补货缺货商品（让「加购/下单」演示可全流程走通） ----------
-- 注意：系统有「到期商品自动报废」定时任务（每5分钟扫描），过期商品库存会被清零。
-- 因此这里先刷新保质期到未来，再补库存，否则演示中途库存又被自动报废。
UPDATE product SET
  production_date = CURDATE(),
  expiry_date     = DATE_ADD(CURDATE(), INTERVAL shelf_life_days DAY),
  stock           = 200
WHERE id = 2 AND stock <= 5;   -- 榴莲

UPDATE product SET
  production_date = CURDATE(),
  expiry_date     = DATE_ADD(CURDATE(), INTERVAL shelf_life_days DAY),
  stock           = 180
WHERE id = 3 AND stock <= 5;   -- 草莓

UPDATE product SET
  production_date = CURDATE(),
  expiry_date     = DATE_ADD(CURDATE(), INTERVAL shelf_life_days DAY),
  stock           = 150
WHERE id = 4 AND stock <= 5;   -- 蓝莓

UPDATE product SET
  production_date = CURDATE(),
  expiry_date     = DATE_ADD(CURDATE(), INTERVAL shelf_life_days DAY),
  stock           = 300
WHERE id = 12 AND stock <= 5;  -- 菠菜

-- 其余商品若临近到期（3 天内）也统一顺延，保证答辩当天演示稳定
UPDATE product
   SET production_date = CURDATE(),
       expiry_date     = DATE_ADD(CURDATE(), INTERVAL shelf_life_days DAY)
 WHERE expiry_date <= DATE_ADD(CURDATE(), INTERVAL 3 DAY);

-- 其它缺货商品（stock<=5，含被 migration_presale_stock_logistics 重置为 5 的大闸蟹）
-- 统一补到 60，避免「秒杀 / 加购 / 下单」演示因缺货中断；保质期同步顺延
UPDATE product
   SET production_date = CURDATE(),
       expiry_date     = DATE_ADD(CURDATE(), INTERVAL shelf_life_days DAY),
       stock           = 60
 WHERE stock <= 5;

-- ---------- 2. 促销场次：幂等补建 + 时间对齐整点 ----------
-- 设计（一次解决「场次少 / 时间对不齐 / 品类筛不起作用」三个问题）：
--   a) 前端把「同一天、同一开始小时」的多个活动合并展示为一场（场次时间轴），
--      因此每场挂 2~3 个商品，品类筛选（鲜活/冷藏/冷冻）才有内容可筛；
--   b) 所有场次时间对齐整点：「17点场」就是 17:00:00 开抢，倒计时与页签才对得上，
--      不再出现「现在2点了还剩13分钟才开始」；秒杀「进行中」场与「即将开始」场首尾相接，
--      任何时刻只有一个秒杀场在抢，即将开始的场倒计时 1~2 小时；
--   c) 幂等：按标题判重，缺失则 INSERT（商品按名称模糊匹配，匹配不到自动跳过），
--      已存在则按场次重置时间，demo.bat 反复执行不产生脏数据。
--
-- 场次一览（以种子执行时刻为基准，共 7 场；前端页签：预订中/进行中/即将开抢/已结束）：
--   昨天22点场   已结束   晚间秒杀：菠菜 / 羔羊腿（含历史参与记录，演示「已结束」态）
--   昨天10点场   预订中   榴莲 / 西红柿
--   今天X点场   进行中   草莓 / 蓝莓 / 白虾
--   今天X+2点场 即将开抢 大闸蟹 / 鲜牛奶 / 土鸡蛋
--   明天10点场   即将开抢 早市秒杀：红富士苹果 / 库尔勒香梨 / 虾饺皇
--   明天14点场   即将开抢 草原羔羊腿（预售）
--   后天10点场   即将开抢 清远鸡（预售）
SET @h0                = DATE_FORMAT(NOW(), '%Y-%m-%d %H:00:00');   -- 当前整点
SET @sk_now_start      = @h0;                                          -- 秒杀：进行中
SET @sk_next_start     = DATE_ADD(@h0, INTERVAL 2 HOUR);               -- 秒杀：即将开始（接棒）
SET @sk_tomorrow_start = DATE_ADD(DATE_ADD(CURDATE(), INTERVAL 1 DAY), INTERVAL 10 HOUR);  -- 明天 10:00
SET @sk_end_start      = DATE_SUB(CURDATE(), INTERVAL 2 HOUR);         -- 昨天 22:00（已结束）
SET @ps_now_start      = DATE_SUB(CURDATE(), INTERVAL 14 HOUR);        -- 预售：预订中（昨天 10:00 起）
SET @ps_tomorrow_start = DATE_ADD(DATE_ADD(CURDATE(), INTERVAL 1 DAY), INTERVAL 14 HOUR);  -- 明天 14:00
SET @ps_dayafter_start = DATE_ADD(DATE_ADD(CURDATE(), INTERVAL 2 DAY), INTERVAL 10 HOUR);  -- 后天 10:00

-- 2.1 补建缺失的秒杀活动（标题判重 + 商品名模糊匹配，匹配不到的商品自动跳过）
INSERT INTO seckill_activity
  (title, product_id, seckill_price, seckill_stock, limit_per_user, start_time, end_time, status)
SELECT d.title,
       (SELECT p.id FROM product p WHERE p.status = 1 AND p.name LIKE CONCAT('%', d.kw, '%') ORDER BY p.id LIMIT 1),
       d.price, d.stock, d.limit_per_user, d.start_time, d.end_time, 1
  FROM (
        SELECT '草莓秒杀 · 丹东99 直降 20 元'   AS title, '草莓'   AS kw, 49.90 AS price, 100 AS stock, 1 AS limit_per_user, @sk_now_start      AS start_time, DATE_ADD(@sk_now_start,      INTERVAL 2 HOUR) AS end_time
  UNION SELECT '蓝莓秒杀 · 云南12盒中大果',        '蓝莓',           59.90,         80,                 1,                        @sk_now_start,                   DATE_ADD(@sk_now_start,      INTERVAL 2 HOUR)
  UNION SELECT '白虾秒杀 · 厄瓜多尔40/50大规格',   '白虾',           99.00,         60,                 1,                        @sk_now_start,                   DATE_ADD(@sk_now_start,      INTERVAL 2 HOUR)
  UNION SELECT '大闸蟹早鸟秒杀 · 限时预约',        '大闸蟹',        299.00,        100,                 1,                        @sk_next_start,                  DATE_ADD(@sk_next_start,     INTERVAL 4 HOUR)
  UNION SELECT '鲜牛奶秒杀 · 低温醇香2提',         '鲜牛奶',         39.90,        100,                 1,                        @sk_next_start,                  DATE_ADD(@sk_next_start,     INTERVAL 4 HOUR)
  UNION SELECT '土鸡蛋秒杀 · 散养30枚',            '土鸡蛋',         25.90,        100,                 1,                        @sk_next_start,                  DATE_ADD(@sk_next_start,     INTERVAL 4 HOUR)
  UNION SELECT '早市秒杀 · 红富士苹果礼盒',        '苹果',           29.90,        100,                 1,                        @sk_tomorrow_start,              DATE_ADD(@sk_tomorrow_start, INTERVAL 4 HOUR)
  UNION SELECT '早市秒杀 · 库尔勒香梨5kg',         '香梨',           19.90,        100,                 1,                        @sk_tomorrow_start,              DATE_ADD(@sk_tomorrow_start, INTERVAL 4 HOUR)
  UNION SELECT '早市秒杀 · 手工虾饺皇24只',        '虾饺',           29.90,        100,                 1,                        @sk_tomorrow_start,              DATE_ADD(@sk_tomorrow_start, INTERVAL 4 HOUR)
  UNION SELECT '晚间秒杀 · 有机菠菜300g',          '菠菜',            6.90,         20,                 1,                        @sk_end_start,                   DATE_ADD(@sk_end_start,      INTERVAL 1 HOUR)
  UNION SELECT '晚间秒杀 · 草原羔羊腿2kg',         '羔羊腿',         99.00,         20,                 1,                        @sk_end_start,                   DATE_ADD(@sk_end_start,      INTERVAL 1 HOUR)
       ) d
 WHERE NOT EXISTS (SELECT 1 FROM seckill_activity a WHERE a.title = d.title)
   AND EXISTS (SELECT 1 FROM product p WHERE p.status = 1 AND p.name LIKE CONCAT('%', d.kw, '%'));

-- 2.2 重置秒杀场次时间（按场次整组更新到整点；库存由第 12 节兜底回补）
UPDATE seckill_activity
   SET start_time = @sk_now_start,
       end_time   = DATE_ADD(@sk_now_start, INTERVAL 2 HOUR),
       status     = 1
 WHERE title IN ('草莓秒杀 · 丹东99 直降 20 元', '蓝莓秒杀 · 云南12盒中大果', '白虾秒杀 · 厄瓜多尔40/50大规格');

UPDATE seckill_activity
   SET start_time = @sk_next_start,
       end_time   = DATE_ADD(@sk_next_start, INTERVAL 4 HOUR),
       status     = 1
 WHERE title IN ('大闸蟹早鸟秒杀 · 限时预约', '鲜牛奶秒杀 · 低温醇香2提', '土鸡蛋秒杀 · 散养30枚');

UPDATE seckill_activity
   SET start_time = @sk_tomorrow_start,
       end_time   = DATE_ADD(@sk_tomorrow_start, INTERVAL 4 HOUR),
       status     = 1
 WHERE title IN ('早市秒杀 · 红富士苹果礼盒', '早市秒杀 · 库尔勒香梨5kg', '早市秒杀 · 手工虾饺皇24只');

-- 已结束场：固定重置到昨天 22 点，保持「已结束」供演示（不纳入后端启动续期自愈）
UPDATE seckill_activity
   SET start_time = @sk_end_start,
       end_time   = DATE_ADD(@sk_end_start, INTERVAL 1 HOUR),
       status     = 1
 WHERE title IN ('晚间秒杀 · 有机菠菜300g', '晚间秒杀 · 草原羔羊腿2kg');

-- 2.3 补建缺失的预售活动（标题判重 + 商品名模糊匹配）
INSERT INTO presale_activity
  (title, product_id, presale_price, presale_stock, limit_per_user, start_time, end_time, delivery_time, status)
SELECT d.title,
       (SELECT p.id FROM product p WHERE p.status = 1 AND p.name LIKE CONCAT('%', d.kw, '%') ORDER BY p.id LIMIT 1),
       d.price, d.stock, d.limit_per_user, d.start_time, d.end_time, d.delivery_time, 1
  FROM (
        SELECT '金枕榴莲整箱预售 · 产地直发'  AS title, '榴莲'   AS kw,  79.90 AS price, 50 AS stock, 2 AS limit_per_user, @ps_now_start      AS start_time, DATE_ADD(@ps_now_start,      INTERVAL 3 DAY) AS end_time, DATE_ADD(@ps_now_start,      INTERVAL 3 DAY) AS delivery_time
  UNION SELECT '有机西红柿预售 · 沙瓤多汁2kg',   '西红柿',          12.90,         60,                3,                      @ps_now_start,                    DATE_ADD(@ps_now_start,      INTERVAL 3 DAY),                    DATE_ADD(@ps_now_start,      INTERVAL 3 DAY)
  UNION SELECT '草原羔羊腿年货预售 · 提前锁价',   '羔羊腿',        148.00,         20,                3,                      @ps_tomorrow_start,               DATE_ADD(@ps_tomorrow_start, INTERVAL 5 DAY),                    DATE_ADD(@ps_tomorrow_start, INTERVAL 6 DAY)
  UNION SELECT '清远鸡预售 · 现宰直发1只',       '清远鸡',          49.90,         30,                2,                      @ps_dayafter_start,               DATE_ADD(@ps_dayafter_start, INTERVAL 5 DAY),                    DATE_ADD(@ps_dayafter_start, INTERVAL 6 DAY)
       ) d
 WHERE NOT EXISTS (SELECT 1 FROM presale_activity a WHERE a.title = d.title)
   AND EXISTS (SELECT 1 FROM product p WHERE p.status = 1 AND p.name LIKE CONCAT('%', d.kw, '%'));

-- 2.4 重置预售场次时间（按场次整组更新；发货日期只展示到「日」，无需对齐整点）
UPDATE presale_activity
   SET start_time    = @ps_now_start,
       end_time      = DATE_ADD(@ps_now_start, INTERVAL 3 DAY),
       delivery_time = DATE_ADD(@ps_now_start, INTERVAL 3 DAY),
       status        = 1
 WHERE title IN ('金枕榴莲整箱预售 · 产地直发', '有机西红柿预售 · 沙瓤多汁2kg');

UPDATE presale_activity
   SET start_time    = @ps_tomorrow_start,
       end_time      = DATE_ADD(@ps_tomorrow_start, INTERVAL 5 DAY),
       delivery_time = DATE_ADD(@ps_tomorrow_start, INTERVAL 6 DAY),
       status        = 1
 WHERE title = '草原羔羊腿年货预售 · 提前锁价';

UPDATE presale_activity
   SET start_time    = @ps_dayafter_start,
       end_time      = DATE_ADD(@ps_dayafter_start, INTERVAL 5 DAY),
       delivery_time = DATE_ADD(@ps_dayafter_start, INTERVAL 6 DAY),
       status        = 1
 WHERE title = '清远鸡预售 · 现宰直发1只';

-- 2.5 昨晚秒杀场的历史参与记录（让「已结束」场有真实的已抢进度，而不是 0%）
-- order_id 为空 = 仅参与记录（后端 countActiveParticipations 对空订单号保守计数）；
-- 每个消费者用户一条，与「每人限购 1 件」一致；幂等：按（活动, 用户）判重。
INSERT INTO seckill_order (activity_id, user_id, order_id, created_at)
SELECT a.id, u.id, NULL, DATE_ADD(@sk_end_start, INTERVAL 30 MINUTE)
  FROM seckill_activity a
  JOIN user u ON u.username = 'user' OR u.username LIKE 'c%'
 WHERE a.title LIKE '%晚间秒杀%'
   AND NOT EXISTS (SELECT 1 FROM seckill_order so WHERE so.activity_id = a.id AND so.user_id = u.id);

-- ---------- 3. 补充一条 SHIPPED（配送中）订单，演示冷链物流轨迹 ----------
-- 幂等：订单号固定，已存在则不再新增（种子脚本会被 demo.bat 反复执行）
SET @ship_order_id = (SELECT id FROM `order` WHERE order_no = 'FDEMO0001SHIP' LIMIT 1);

-- 3.1 订单（用户3，商家1，冷链配送）
INSERT INTO `order`
  (order_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
   status, delivery_type, delivery_mode, expected_arrival_time, delivery_distance_km,
   eta_minutes, rider_id, rider_name, receiver_name, receiver_phone, receiver_address,
   remark, pay_time, ship_time, created_at, updated_at, order_type, expected_delivery_time)
SELECT 'FDEMO0001SHIP',
       3, 1, a.id, 89.90, 0.00, 89.90,
       'SHIPPED', 'COLD_CHAIN', 'RIDER',
       DATE_ADD(NOW(), INTERVAL 40 MINUTE), 3.50, 40,
       1, '骑手小鲜', a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail),
       '冷链配送 · 请当面签收', DATE_SUB(NOW(), INTERVAL 2 HOUR), DATE_SUB(NOW(), INTERVAL 1 HOUR),
       DATE_SUB(NOW(), INTERVAL 2 HOUR), NOW(), 'NORMAL', DATE_ADD(NOW(), INTERVAL 40 MINUTE)
  FROM address a
 WHERE a.user_id = 3 AND a.is_default = 1
   AND @ship_order_id IS NULL
 LIMIT 1;

SET @ship_order_id = (SELECT id FROM `order` WHERE order_no = 'FDEMO0001SHIP' LIMIT 1);

-- 3.2 订单明细（榴莲，冷链）
INSERT INTO order_item (order_id, product_id, product_name, product_image, price, quantity, freshness_level, created_at)
SELECT @ship_order_id, id, name, main_image, price, 1, freshness_level, NOW()
  FROM product WHERE id = 2
   AND @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = @ship_order_id);

-- 3.3 支付记录（pay_no 固定，幂等）
INSERT INTO payment (pay_no, order_id, channel, amount, status, mock, transaction_id, created_at, paid_at)
SELECT 'PDEMO0001SHIP', @ship_order_id, 'WECHAT', 89.90, 'SUCCESS', 1,
       CONCAT('MOCK', @ship_order_id), DATE_SUB(NOW(), INTERVAL 2 HOUR), DATE_SUB(NOW(), INTERVAL 2 HOUR)
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM payment p WHERE p.pay_no = 'PDEMO0001SHIP');

-- 3.4 物流轨迹（冷链：已打包→已装车→配送中，含温度；按节点幂等）
INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'PAID', '订单支付成功，等待商家备货', '成都仓', 3.5,
       DATE_SUB(NOW(), INTERVAL 2 HOUR), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'PAID');

INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'PACKED', '商品已完成打包，冷链锁鲜', '成都仓', 3.2,
       DATE_SUB(NOW(), INTERVAL 90 MINUTE), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'PACKED');

INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'SHIPPED', '冷链车已装车出发，全程 0-4℃ 控温', '成都仓 → 锦江区', 2.8,
       DATE_SUB(NOW(), INTERVAL 1 HOUR), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'SHIPPED');

INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'DELIVERING', '骑手配送中，预计 40 分钟后送达', '锦江区东大街', 4.0,
       NOW(), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'DELIVERING');

-- ---------- 4. 补充一条 CREATED（待支付）订单，演示支付/超时取消 ----------
SET @cre_order_id = (SELECT id FROM `order` WHERE order_no = 'FDEMO0002CREA' LIMIT 1);

INSERT INTO `order`
  (order_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
   status, delivery_type, delivery_mode, expected_arrival_time, delivery_distance_km,
   eta_minutes, receiver_name, receiver_phone, receiver_address, remark,
   created_at, updated_at, order_type)
SELECT 'FDEMO0002CREA',
       3, 1, a.id, 39.90, 0.00, 39.90,
       'CREATED', 'NORMAL', 'RIDER',
       DATE_ADD(NOW(), INTERVAL 60 MINUTE), 2.80, 60,
       a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail),
       '普通配送', NOW(), NOW(), 'NORMAL'
  FROM address a
 WHERE a.user_id = 3 AND a.is_default = 1
   AND @cre_order_id IS NULL
 LIMIT 1;

SET @cre_order_id = (SELECT id FROM `order` WHERE order_no = 'FDEMO0002CREA' LIMIT 1);

INSERT INTO order_item (order_id, product_id, product_name, product_image, price, quantity, freshness_level, created_at)
SELECT @cre_order_id, id, name, main_image, price, 1, freshness_level, NOW()
  FROM product WHERE id = 1
   AND @cre_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = @cre_order_id);

-- ---------- 5. 修复骑手姓名乱码 ----------
UPDATE rider SET name = '骑手小鲜' WHERE id = 1;
UPDATE rider SET name = '骑手阿冷' WHERE id = 2;
UPDATE rider SET name = '骑手老周' WHERE id = 3;

-- ---------- 6. 补充几条演示评价（丰富评价管理页：含图片、不同星级） ----------
-- 使用 INSERT IGNORE + 尚未评价的 order_item，避免 uk_order_item 冲突
INSERT IGNORE INTO review (order_id, order_item_id, product_id, user_id, rating, content, images, anonymous, created_at)
SELECT o.id, oi.id, oi.product_id, o.user_id, 5,
       '苹果非常新鲜，又大又甜，包装也很好，物流很快，冷链配送很到位！',
       '/products/apple.jpg', 0, DATE_SUB(NOW(), INTERVAL 3 DAY)
  FROM `order` o JOIN order_item oi ON oi.order_id = o.id
 WHERE o.status = 'COMPLETED' AND oi.product_id = 1
   AND NOT EXISTS (SELECT 1 FROM review r WHERE r.order_item_id = oi.id)
 LIMIT 1;

INSERT IGNORE INTO review (order_id, order_item_id, product_id, user_id, rating, content, images, anonymous, created_at)
SELECT o.id, oi.id, oi.product_id, o.user_id, 4,
       '草莓个头挺大，甜度可以，就是有点压痕，希望包装再加强。',
       NULL, 1, DATE_SUB(NOW(), INTERVAL 2 DAY)
  FROM `order` o JOIN order_item oi ON oi.order_id = o.id
 WHERE o.status = 'COMPLETED' AND oi.product_id = 3
   AND NOT EXISTS (SELECT 1 FROM review r WHERE r.order_item_id = oi.id)
 LIMIT 1;

INSERT IGNORE INTO review (order_id, order_item_id, product_id, user_id, rating, content, images, anonymous, created_at)
SELECT o.id, oi.id, oi.product_id, o.user_id, 3,
       '整体还行，虾的新鲜度一般，希望冰鲜能再加强。',
       NULL, 0, DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM `order` o JOIN order_item oi ON oi.order_id = o.id
 WHERE o.status = 'COMPLETED' AND oi.product_id = 9
   AND NOT EXISTS (SELECT 1 FROM review r WHERE r.order_item_id = oi.id)
 LIMIT 1;

-- ---------- 7. 会员等级 / 积分（个人中心会员卡、结算页积分抵扣） ----------
INSERT INTO member_level (level, name, growth_min, discount_rate, points_rate) VALUES
    (1, '普通会员', 0,    1.00, 1.00),
    (2, '银卡会员', 500,  0.95, 1.20),
    (3, '金卡会员', 2000, 0.90, 1.50)
ON DUPLICATE KEY UPDATE name = VALUES(name), growth_min = VALUES(growth_min),
    discount_rate = VALUES(discount_rate), points_rate = VALUES(points_rate);

-- 消费者统一置为「银卡 + 200 积分 + 600 成长值」：
-- 个人中心可展示等级、折扣率与「还差 1400 成长值升金卡」进度，结算页可演示积分抵扣。
-- 仅补零值（已消费过积分的账号不被重置）
UPDATE user
   SET points = 200, growth = 600, member_level_id = 2
 WHERE role = 'USER' AND points = 0;

-- 积分流水补账：有积分余额却没有流水的账号补一条「系统发放」，
-- 避免「积分明细」页空白（points_ledger 无唯一键，用 NOT EXISTS 保证幂等）
-- expire_at：与线上发放口径一致（365 天有效期），否则演示数据永远不会过期
INSERT INTO points_ledger (user_id, change_type, points, balance, biz_no, remark, expire_at, expired, created_at)
SELECT u.id, 'EARN', u.points, u.points, CONCAT('SEED_POINTS_', u.id),
       '演示数据：新人积分发放', DATE_ADD(NOW(), INTERVAL 365 DAY), 0, DATE_SUB(NOW(), INTERVAL 7 DAY)
  FROM user u
 WHERE u.role = 'USER' AND u.points > 0
   AND NOT EXISTS (SELECT 1 FROM points_ledger pl WHERE pl.user_id = u.id);

-- ---------- 8. 优惠券模板 + 券包（领券中心、我的优惠券、下单抵扣） ----------
INSERT INTO coupon_template
  (template_code, name, type, threshold, amount, discount_rate, discount_cap,
   total_count, claimed_count, per_limit, scope, start_time, end_time, valid_days, status) VALUES
  ('NEW30_10',   '新人专享 满30减10', 'FULL_REDUCTION', 30,  10, 1.00, 0,  9999, 0, 1, 'ALL',
   DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 30 DAY), 30, 1),
  ('FULL99_15',  '满99减15 全场券',   'FULL_REDUCTION', 99,  15, 1.00, 0,  9999, 0, 2, 'ALL',
   DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 30 DAY), 30, 1),
  ('FULL199_40', '满199减40 全场券',  'FULL_REDUCTION', 199, 40, 1.00, 0,  9999, 0, 1, 'ALL',
   DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 30 DAY), 30, 1),
  ('DISCOUNT90', '全场9折券（无门槛）', 'DISCOUNT',      0,    0, 0.90, 30, 9999, 0, 1, 'ALL',
   DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 30 DAY), 30, 1)
ON DUPLICATE KEY UPDATE name = VALUES(name), type = VALUES(type), threshold = VALUES(threshold),
    amount = VALUES(amount), discount_rate = VALUES(discount_rate),
    discount_cap = VALUES(discount_cap), per_limit = VALUES(per_limit),
    start_time = VALUES(start_time), end_time = VALUES(end_time),
    valid_days = VALUES(valid_days), status = VALUES(status);

-- 给每个消费者发 3 张可用券（新人券 / 满99减15 / 全场9折），已领过则跳过
INSERT INTO user_coupon (user_id, template_id, coupon_code, status, claimed_at, expire_at)
SELECT u.id, t.id, CONCAT('SEED', t.id, '-', u.id), 'UNUSED',
       DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL t.valid_days DAY)
  FROM user u
  JOIN coupon_template t ON t.template_code IN ('NEW30_10', 'FULL99_15', 'DISCOUNT90')
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_coupon uc
                    WHERE uc.user_id = u.id AND uc.template_id = t.id);

-- 再发一张「已过期」券，用于券包「已过期」分组演示
INSERT INTO user_coupon (user_id, template_id, coupon_code, status, claimed_at, expire_at)
SELECT u.id, t.id, CONCAT('SEEDEXP', t.id, '-', u.id), 'EXPIRED',
       DATE_SUB(NOW(), INTERVAL 40 DAY), DATE_SUB(NOW(), INTERVAL 10 DAY)
  FROM user u
  JOIN coupon_template t ON t.template_code = 'FULL199_40'
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_coupon uc
                    WHERE uc.user_id = u.id AND uc.template_id = t.id
                      AND uc.coupon_code = CONCAT('SEEDEXP', t.id, '-', u.id));

-- ---------- 9. 站内信通知（顶部铃铛 + 消息中心 + 商家 SLA 告警） ----------
INSERT INTO notification (user_id, type, title, content, read_flag, biz_no, link, created_at)
SELECT u.id, 'ORDER', '订单已发货', '您的订单已由骑手取货，冷链配送中，请注意接听电话。',
       0, CONCAT('SEED_MSG_SHIP_', u.id), '/orders', DATE_SUB(NOW(), INTERVAL 90 MINUTE)
  FROM user u
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.biz_no = CONCAT('SEED_MSG_SHIP_', u.id));

INSERT INTO notification (user_id, type, title, content, read_flag, biz_no, link, created_at)
SELECT u.id, 'COUPON', '优惠券到账提醒', '「满99减15 全场券」已存入您的券包，有效期内下单可直接抵扣。',
       1, CONCAT('SEED_MSG_COUPON_', u.id), '/profile', DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM user u
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.biz_no = CONCAT('SEED_MSG_COUPON_', u.id));

INSERT INTO notification (user_id, type, title, content, read_flag, biz_no, link, created_at)
SELECT u.id, 'SLA_ALERT', '订单履约超时提醒', '有 1 笔配送中的订单已超过预计送达时间，请及时联系骑手处理。',
       0, CONCAT('SEED_MSG_SLA_', u.id), '/merchant/orders', DATE_SUB(NOW(), INTERVAL 30 MINUTE)
  FROM user u
 WHERE u.role = 'MERCHANT'
   AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.biz_no = CONCAT('SEED_MSG_SLA_', u.id));

-- ---------- 10. 行为埋点（首页「猜你喜欢」个性化推荐数据源） ----------
-- 每个消费者对 6 个不同品类商品留下浏览记录（近 7 天，按商品 id 错开天数）
INSERT INTO user_behavior (user_id, product_id, behavior_type, source, created_at)
SELECT u.id, p.id, 'VIEW', 'home', DATE_SUB(NOW(), INTERVAL (p.id % 6) DAY)
  FROM user u
  JOIN product p ON p.id IN (1, 3, 4, 7, 9, 13, 14)
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_behavior b
                    WHERE b.user_id = u.id AND b.product_id = p.id
                      AND b.behavior_type = 'VIEW');

-- 加购行为权重更高（VIEW/CLICK=1、CART=3、ORDER=5），让推荐位有区分度
INSERT INTO user_behavior (user_id, product_id, behavior_type, source, created_at)
SELECT u.id, p.id, 'CART', 'detail', DATE_SUB(NOW(), INTERVAL 2 DAY)
  FROM user u
  JOIN product p ON p.id IN (3, 7)
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_behavior b
                    WHERE b.user_id = u.id AND b.product_id = p.id
                      AND b.behavior_type = 'CART');

-- ---------- 11. 销量日报滚动刷新（近 30 天，供销量预测 / 热销排行 / 数据分析） ----------
-- 幂等：uk_date_product 冲突时覆盖，保证「最近 30 天一定有数据」
INSERT INTO sales_daily (stat_date, product_id, merchant_id, quantity, amount)
SELECT DATE_SUB(CURDATE(), INTERVAL d.n DAY), p.id, p.merchant_id,
       5 + ((p.id * 13 + d.n * 7) % 20),
       ROUND((5 + ((p.id * 13 + d.n * 7) % 20)) * p.price, 2)
  FROM product p
  CROSS JOIN (
    SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
    UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
    UNION ALL SELECT 8 UNION ALL SELECT 9 UNION ALL SELECT 10 UNION ALL SELECT 11
    UNION ALL SELECT 12 UNION ALL SELECT 13 UNION ALL SELECT 14 UNION ALL SELECT 15
    UNION ALL SELECT 16 UNION ALL SELECT 17 UNION ALL SELECT 18 UNION ALL SELECT 19
    UNION ALL SELECT 20 UNION ALL SELECT 21 UNION ALL SELECT 22 UNION ALL SELECT 23
    UNION ALL SELECT 24 UNION ALL SELECT 25 UNION ALL SELECT 26 UNION ALL SELECT 27
    UNION ALL SELECT 28 UNION ALL SELECT 29
  ) d
 WHERE p.status = 1
ON DUPLICATE KEY UPDATE quantity = VALUES(quantity), amount = VALUES(amount);

-- ---------- 12. 秒杀 / 预售库存重置（保证演示可抢、可预约） ----------
-- 库存字段是「剩余可售」，被历史测试消耗后需回补，否则演示时提示已售罄
UPDATE seckill_activity SET seckill_stock = 100 WHERE seckill_stock < 20;
UPDATE presale_activity SET presale_stock = 50 WHERE presale_stock < 10;

-- 首页轮播图统一启用（避免历史测试误停用导致首页 banner 空白）
UPDATE banner SET status = 1;

-- ---------- 13. 全量在售商品补货（历史测试下单会把库存打到 0，演示时变成「无货」） ----------
UPDATE product SET stock = 80 WHERE status = 1 AND stock < 10;

-- ---------- 14. 领券中心保留可领券（否则演示账号把券全领完，领券流程无从演示） ----------
INSERT INTO coupon_template
  (template_code, name, type, threshold, amount, discount_rate, discount_cap,
   total_count, claimed_count, per_limit, scope, start_time, end_time, valid_days, status) VALUES
  ('FULL299_50', '满299减50 大额券', 'FULL_REDUCTION', 299, 50, 1.00, 0, 2000, 0, 1, 'ALL',
   DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 30 DAY), 30, 1)
ON DUPLICATE KEY UPDATE name = VALUES(name), type = VALUES(type), threshold = VALUES(threshold),
    amount = VALUES(amount), discount_rate = VALUES(discount_rate),
    start_time = VALUES(start_time), end_time = VALUES(end_time),
    valid_days = VALUES(valid_days), status = VALUES(status);

-- 同一模板只保留一张未使用券，避免券包出现两张一模一样的票券
DELETE uc FROM user_coupon uc
  JOIN (
    SELECT user_id, template_id, MIN(id) AS keep_id
      FROM user_coupon
     WHERE status = 'UNUSED'
     GROUP BY user_id, template_id
    HAVING COUNT(*) > 1
  ) d ON d.user_id = uc.user_id AND d.template_id = uc.template_id
 WHERE uc.status = 'UNUSED' AND uc.id <> d.keep_id;

-- ---------- 15. 演示购物车（清掉自动化测试累加的数量，固定 2 件单件规格） ----------
DELETE FROM cart_item WHERE user_id IN (SELECT id FROM user WHERE role = 'USER');

INSERT INTO cart_item (user_id, product_id, quantity, checked, created_at, updated_at)
SELECT u.id, p.id, 1, 1, NOW(), NOW()
  FROM user u
  JOIN product p ON p.id IN (1, 3)
 WHERE u.role = 'USER' AND p.status = 1 AND p.stock >= 1;

-- ---------- 16. 退款演示数据（P2-2：一条已退款 + 一条审核中，供答辩演示） ----------
-- 幂等：固定业务单号 + NOT EXISTS 判重；重复执行不会造重复数据。
INSERT INTO `order` (
  order_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
  status, order_type, delivery_type, delivery_mode,
  receiver_name, receiver_phone, receiver_address, remark,
  pay_time, ship_time, receive_time, cancel_reason,
  refund_status, refund_no, refund_reason, refund_amount, refund_time, refund_audit_remark, refund_apply_time,
  created_at, updated_at)
SELECT 'FDEMO0003REFD', 3, 1, a.id, 79.80, 6.00, 85.80,
  'CANCELLED', 'NORMAL', 'NORMAL', 'STANDARD',
  a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail), '礼盒收到时外包装破损',
  DATE_SUB(NOW(), INTERVAL 2 DAY), DATE_SUB(NOW(), INTERVAL 2 DAY), DATE_SUB(NOW(), INTERVAL 2 DAY),
  '退款：多颗苹果表皮磕碰变质',
  'REFUNDED', 'RDEMO0001', '收到时多颗苹果磕碰变质', 85.80,
  DATE_SUB(NOW(), INTERVAL 1 DAY), '同意退款，货款原路退回', DATE_SUB(NOW(), INTERVAL 2 DAY),
  DATE_SUB(NOW(), INTERVAL 3 DAY), NOW()
  FROM address a
 WHERE a.user_id = 3 AND a.id = 1
   AND NOT EXISTS (SELECT 1 FROM `order` o WHERE o.order_no = 'FDEMO0003REFD');

INSERT INTO `order` (
  order_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
  status, order_type, delivery_type, delivery_mode,
  receiver_name, receiver_phone, receiver_address, remark,
  pay_time,
  refund_status, refund_no, refund_reason, refund_amount, refund_apply_time,
  created_at, updated_at)
SELECT 'FDEMO0004RFAP', 3, 1, a.id, 79.80, 6.00, 85.80,
  'PAID', 'NORMAL', 'NORMAL', 'STANDARD',
  a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail), '礼盒封条被拆开',
  DATE_SUB(NOW(), INTERVAL 1 DAY),
  'APPLIED', 'RDEMO0002', '礼盒封条被拆开，疑似二次销售', 85.80, DATE_SUB(NOW(), INTERVAL 2 HOUR),
  DATE_SUB(NOW(), INTERVAL 2 DAY), NOW()
  FROM address a
 WHERE a.user_id = 3 AND a.id = 1
   AND NOT EXISTS (SELECT 1 FROM `order` o WHERE o.order_no = 'FDEMO0004RFAP');

INSERT INTO order_item (order_id, product_id, product_name, product_image, price, quantity, freshness_level)
SELECT o.id, p.id, p.name, p.main_image, 39.90, 2, p.freshness_level
  FROM `order` o JOIN product p ON p.id = 1
 WHERE o.order_no IN ('FDEMO0003REFD', 'FDEMO0004RFAP')
   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.id);

INSERT INTO payment (pay_no, order_id, channel, amount, status, mock, transaction_id, code_url,
  created_at, paid_at, refund_no, refund_amount, refund_time)
SELECT 'PDEMO0001', o.id, 'MOCK', 85.80, 'REFUNDED', 1, 'MOCKDEMO0001TX', CONCAT('mockpay://pay/PDEMO0001'),
  DATE_SUB(NOW(), INTERVAL 2 DAY), DATE_SUB(NOW(), INTERVAL 2 DAY), 'RDEMO0001', 85.80, DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM `order` o
 WHERE o.order_no = 'FDEMO0003REFD'
   AND NOT EXISTS (SELECT 1 FROM payment pm WHERE pm.pay_no = 'PDEMO0001');

INSERT INTO payment (pay_no, order_id, channel, amount, status, mock, transaction_id, code_url,
  created_at, paid_at)
SELECT 'PDEMO0002', o.id, 'MOCK', 85.80, 'SUCCESS', 1, 'MOCKDEMO0002TX', CONCAT('mockpay://pay/PDEMO0002'),
  DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM `order` o
 WHERE o.order_no = 'FDEMO0004RFAP'
   AND NOT EXISTS (SELECT 1 FROM payment pm WHERE pm.pay_no = 'PDEMO0002');

-- ---------- 批次库存回填（种子商品库存 → INIT 批次） ----------
INSERT INTO `product_batch`
  (`merchant_id`, `product_id`, `batch_no`, `quantity`, `available_qty`,
   `produced_at`, `expires_at`, `status`)
SELECT p.`merchant_id`, p.`id`, 'INIT', p.`stock`, p.`stock`,
       p.`production_date`, p.`expiry_date`, 1
FROM `product` p
WHERE p.`stock` > 0
  AND NOT EXISTS (SELECT 1 FROM `product_batch` b WHERE b.`product_id` = p.`id`);

-- ---------- 完成 ----------
SELECT '演示数据补充完成' AS result;
