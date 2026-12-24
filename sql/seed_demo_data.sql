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
--  13. 演示消费者账号 user01/user02（活动参与类种子的落点，避免顶掉演示账号限购）
--  14. 退款单留痕 order_refund(+item)：与第 16 节的订单退款快照对齐
--  15. 店铺宣传页配置 merchant_promo（只播进店链接，上传件不落库）
--  16. 产地预售预约单 presale_order + 订单/支付（挂 user01/user02）
--  17. 临期折扣提醒 discount_reminder（锚定「在售且有货、到期最近」的商品）
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/seed_demo_data.sql
--       （下一行的 SET NAMES 让脚本自带字符集：漏传上面那个参数时，中文字面量会在
--         第 2 节 UNION 派生表处撞 ERROR 1267 并半途而废，前面几节已写进库里。）
-- ============================================================

SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

-- 本次播种的流水/批次标识：微秒级时间戳，重复执行时增量恒为 0，不会重复补货或重复造流水
SET @seed_stock_run = DATE_FORMAT(NOW(6), '%Y%m%d%H%i%s%f');

-- 补货前快照：后续每段补库存都按「当前库存 - 本段前库存」算增量，并同步写 PURCHASE_IN 流水
-- 临时表只在本次连接内有效，gate 的 run_sql_file 与 mysql 客户端都是单连接顺序执行
DROP TEMPORARY TABLE IF EXISTS tmp_seed_stock_snap;
CREATE TEMPORARY TABLE tmp_seed_stock_snap (
  product_id INT PRIMARY KEY,
  stock_before INT NOT NULL
) ENGINE=InnoDB;
INSERT INTO tmp_seed_stock_snap SELECT id, COALESCE(stock, 0) FROM product;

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

-- 1.5 批次到期日跟随商品顺延：上面只刷新了 product.expiry_date，历史 product_batch.expires_at
--     仍停在旧日期时，下单批次校验会报「可售批次库存不足（过期批次不可出库）」。
--     把已过期但仍有可用量的批次到期日同步为商品的新到期日（已清零的报废批次不动）。
UPDATE product_batch b JOIN product p ON p.id = b.product_id
   SET b.expires_at = p.expiry_date,
       b.produced_at = p.production_date,
       b.status = 1
 WHERE b.expires_at < CURDATE()
   AND b.available_qty > 0
   AND p.expiry_date >= CURDATE();

-- 1.6 播种补货记账：把第 1 段产生的库存增量写成 PURCHASE_IN 流水，并同步补出对应批次可售量
--     口径：before_stock = 本段开始前的快照，after_stock = 当前商品库存，change_qty = 两者差额；
--     bizNo 前缀 SEEDSTOCK 可识别；已有库存充足时增量为 0，天然幂等（不补货也不造流水）。
DROP TEMPORARY TABLE IF EXISTS tmp_seed_stock_delta;
CREATE TEMPORARY TABLE tmp_seed_stock_delta (
  product_id INT PRIMARY KEY, before_stock INT NOT NULL, delta INT NOT NULL, batch_id INT NULL
) ENGINE=InnoDB;
INSERT INTO tmp_seed_stock_delta (product_id, before_stock, delta)
SELECT p.id, s.stock_before, p.stock - s.stock_before
  FROM product p JOIN tmp_seed_stock_snap s ON s.product_id = p.id
 WHERE p.stock > s.stock_before;

-- 每个补货商品建一条 SEEDSTOCK 批次（数量先置 0，统一由下一步累加），到期日跟随商品刷新后的日期，
-- 避免把新补的货挂到已过期批次上、5 分钟后又被报废任务清掉。
INSERT INTO product_batch
  (merchant_id, product_id, batch_no, quantity, available_qty, produced_at, expires_at, unit_cost, status)
SELECT p.merchant_id, p.id, CONCAT('SEEDSTOCK-', @seed_stock_run, '-', p.id), 0, 0,
       COALESCE(p.production_date, CURDATE()),
       COALESCE(p.expiry_date, DATE_ADD(CURDATE(), INTERVAL 30 DAY)),
       p.cost_price, 1
  FROM product p JOIN tmp_seed_stock_delta d ON d.product_id = p.id
 WHERE NOT EXISTS (
     SELECT 1 FROM product_batch b
      WHERE b.product_id = p.id
        AND b.batch_no = CONCAT('SEEDSTOCK-', @seed_stock_run, '-', p.id));

-- 流水挂批次：优先挂本次新建的 SEEDSTOCK 批次；没有则挂现有 ACTIVE 中到期最早的一批
UPDATE tmp_seed_stock_delta d
   SET d.batch_id = (
       SELECT b.id FROM product_batch b
        WHERE b.product_id = d.product_id AND b.status = 1
        ORDER BY (b.batch_no = CONCAT('SEEDSTOCK-', @seed_stock_run, '-', d.product_id)) DESC,
                 b.expires_at ASC, b.id ASC
        LIMIT 1);

UPDATE product_batch b JOIN tmp_seed_stock_delta d ON d.batch_id = b.id
   SET b.quantity = b.quantity + d.delta,
       b.available_qty = b.available_qty + d.delta;

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT p.merchant_id, d.product_id, d.batch_id, d.delta, d.before_stock, d.before_stock + d.delta,
       'PURCHASE_IN', CONCAT('SEEDSTOCK-', @seed_stock_run, '-', d.product_id),
       '播种补货（演示种子脚本自动回填，非真实采购）：售罄商品补回演示库存，同步批次可售量，保证库存=流水累计',
       NULL, NULL, NOW()
  FROM tmp_seed_stock_delta d JOIN product p ON p.id = d.product_id;

-- 快照刷新到当前值，后续补货段只记新增量
UPDATE tmp_seed_stock_snap s JOIN product p ON p.id = s.product_id SET s.stock_before = p.stock;
DROP TEMPORARY TABLE IF EXISTS tmp_seed_stock_delta;

-- ---------- 1.5 演示消费者账号 user01 ~ user05（活动参与类种子的落点） ----------
-- 为什么要单独建账号：预售/秒杀的「每人限购」是按用户已参与数判定的，且订单号留空的参与记录
-- 也会被后端保守计数（PresaleServiceImpl.countActiveParticipations / SeckillServiceImpl 同口径）。
-- 把预约单、抢拍记录播到演示主账号 user 名下，等于答辩现场亲手把「预约」「抢购」按钮顶成
-- 「您已参与过本场」；播到 qa_*/e2e_tester 这类自动化测试自生自灭的账号名下，又会被测试清掉，
-- 而且这些账号名会直接出现在商家/管理端的参与列表里（演示时非常难看）。
-- 所以后续所有「按用户播参与记录」的种子，一律点名这个固定名单，不按 role='USER' 全表扫。
-- 口令与 user 相同（BCrypt 哈希直接复用 user 那一行）。幂等：按 username 判重。
INSERT INTO user (username, password, nickname, phone, email, role, status, points, growth, member_level_id, created_at)
SELECT CONCAT('user0', n.x), u.password,
       CONCAT('鲜达演示', ELT(n.x, '一', '二', '三', '四', '五'), '号'),
       CONCAT('1370000000', n.x), CONCAT('user0', n.x, '@fresh.local'),
       'USER', 1, 0, 0, 1, NOW()
  FROM (SELECT 1 AS x UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5) n
  JOIN user u ON u.username = 'user'
 WHERE NOT EXISTS (SELECT 1 FROM user x WHERE x.username = CONCAT('user0', n.x));

-- 五个账号各带一条默认收货地址（预售预约下单要地址；坐标留给后端 backfillAddressCoords 回填）
INSERT INTO address (user_id, receiver, phone, province, city, district, detail, is_default, in_cold_zone, created_at, updated_at)
SELECT u.id, u.nickname, u.phone, '四川省', '成都市', '锦江区', '春熙路 88 号 鲜达演示点', 1, 1, NOW(), NOW()
  FROM user u
 WHERE u.username IN ('user01', 'user02', 'user03', 'user04', 'user05')
   AND NOT EXISTS (SELECT 1 FROM address a WHERE a.user_id = u.id);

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

-- 2.2b 节气秒杀专场三场（进行中，来源标记 solar-term）
--   与 Java 侧 DemoDataInitializer.initSeckillActivities 末尾三行、镜像侧
--   lib/demo-extras.js 的 SOLAR_SECKILL_DEFS 用同一组标题/窗口/来源值：
--   消费者端「节气秒杀专场」页与卡片角标只认 source 字段，不靠标题里出现「节气」二字判类
--   （标题是商家可改字段，据此判类会随改名漂移）。
INSERT INTO seckill_activity
  (title, product_id, seckill_price, seckill_stock, limit_per_user, start_time, end_time, status, source)
SELECT d.title,
       (SELECT p.id FROM product p WHERE p.status = 1 AND p.name LIKE CONCAT('%', d.kw, '%') ORDER BY p.id LIMIT 1),
       d.price, d.stock, 1, @sk_now_start, DATE_ADD(@sk_now_start, INTERVAL 2 HOUR), 1, 'solar-term'
  FROM (
        SELECT '节气专场 · 秋果红富士苹果礼盒'  AS title, '苹果' AS kw, 29.90 AS price, 60 AS stock
  UNION SELECT '节气专场 · 冬储厄瓜多尔白虾40/50',    '白虾',          89.00,          40
  UNION SELECT '节气专场 · 温补草原羔羊腿2kg',        '羔羊腿',        89.00,          30
       ) d
 WHERE NOT EXISTS (SELECT 1 FROM seckill_activity a WHERE a.title = d.title)
   AND EXISTS (SELECT 1 FROM product p WHERE p.status = 1 AND p.name LIKE CONCAT('%', d.kw, '%'));

-- 已存在则把窗口续回「今天整点场」（只动时间，不动商家采纳时写入的来源与余量）
UPDATE seckill_activity
   SET start_time = @sk_now_start,
       end_time   = DATE_ADD(@sk_now_start, INTERVAL 2 HOUR),
       status     = 1
 WHERE title IN ('节气专场 · 秋果红富士苹果礼盒', '节气专场 · 冬储厄瓜多尔白虾40/50',
                 '节气专场 · 温补草原羔羊腿2kg')
   AND end_time < NOW();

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

-- 2.5 秒杀「已抢」进度（让场次进度条不是 0%，商家/管理端参与列表也有内容）
-- order_id 为空 = 只播参与记录（后端对空订单号按「已参与」保守计数），因此四条硬约束：
--   a) 进行中场次只播第 1.5 节的固定名单，不播演示主账号 user —— 播到它名下会顶掉「每人限购 1 件」，
--      答辩现场点「立即抢购」直接被拒；已结束的场次再把 user 也计进去（与镜像 seed.js 同口径，
--      且已结束场无法再抢，不影响限购）；
--   b) 不按 role='USER' 全表扫 —— 自动化测试自生的 qa_*/e2e_tester/rt_probe_* 账号会混进参与列表，
--      且每次跑测试数量都在变，进度条不可复现；
--   c) created_at 必须落在场次窗口内，否则出现「开场前就抢了」的时间穿帮；
--   d) 只覆盖已开抢的场次（进行中 + 已结束），未开始的场不播。
-- 幂等：按（活动, 用户）判重。唯一键 uk_activity_user_order 含 order_id，而 order_id 为 NULL
--       时 MySQL 不参与唯一性判定，所以数据库层面挡不住重复，必须靠 NOT EXISTS。
INSERT INTO seckill_order (activity_id, user_id, order_id, created_at)
SELECT a.id, u.id, NULL,
       LEAST(GREATEST(a.start_time, DATE_SUB(NOW(), INTERVAL 30 MINUTE)), LEAST(a.end_time, NOW()))
  FROM seckill_activity a
  JOIN user u ON u.role = 'USER'
 WHERE a.status = 1
   AND a.start_time <= NOW()
   AND (u.username IN ('user01', 'user02', 'user03', 'user04', 'user05')
        OR (a.end_time < NOW() AND u.username = 'user'))
   AND NOT EXISTS (SELECT 1 FROM seckill_order so WHERE so.activity_id = a.id AND so.user_id = u.id);

-- ---------- 3. 补充一条 SHIPPED（配送中）订单，演示冷链物流轨迹 ----------
-- 幂等：订单号固定，已存在则不再新增（种子脚本会被 demo.bat 反复执行）
-- 预计送达刻意插在「已过 135 分钟」而不是未来：这条单同时是履约超时链路的锚点，
-- 商家侧 SLA 告警页与平台介入「严重超时按运费保底补偿」（tests/platform_intervention_e2e PT11
-- 断言 delayMinutes>=60）都依赖它一进库就是超时态。原先写成 NOW()+40 分钟，
-- 种子完立刻演示时这两屏都是空的，要等应用挂着超时 40 分钟才有内容，答辩现场不可复现。
-- 口径与镜像 data/seed.js 的 FDEMO0001SHIP（故意超时 135 分钟）一致。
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
       DATE_SUB(NOW(), INTERVAL 135 MINUTE), 3.50, 40,
       1, '骑手小鲜', a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail),
       '冷链配送 · 请当面签收', DATE_SUB(NOW(), INTERVAL 4 HOUR), DATE_SUB(NOW(), INTERVAL 3 HOUR),
       DATE_SUB(NOW(), INTERVAL 4 HOUR), NOW(), 'NORMAL', DATE_SUB(NOW(), INTERVAL 135 MINUTE)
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
-- 时间轴与 3.1 对齐：支付 -4h → 打包 -3.5h → 发货 -3h → 配送中 -2h（预计送达已过 135 分钟）
INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'PAID', '订单支付成功，等待商家备货', '成都仓', 3.5,
       DATE_SUB(NOW(), INTERVAL 4 HOUR), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'PAID');

INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'PACKED', '商品已完成打包，冷链锁鲜', '成都仓', 3.2,
       DATE_SUB(NOW(), INTERVAL 210 MINUTE), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'PACKED');

INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'SHIPPED', '冷链车已装车出发，全程 0-4℃ 控温', '成都仓 → 锦江区', 2.8,
       DATE_SUB(NOW(), INTERVAL 3 HOUR), NOW()
  FROM DUAL
 WHERE @ship_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt WHERE lt.order_id = @ship_order_id AND lt.node = 'SHIPPED');

INSERT INTO logistics_trace (order_id, node, description, location, cold_temp, trace_time, created_at)
SELECT @ship_order_id, 'DELIVERING', '骑手配送中，已超预计送达时间，全程 0-4℃ 控温', '锦江区东大街', 4.0,
       DATE_SUB(NOW(), INTERVAL 120 MINUTE), NOW()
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

-- ---------- 6. 演示评价（评价管理页 + 订单详情「查看评价」） ----------
-- 旧写法是「从任意一笔 COMPLETED 单里 LIMIT 1 挑明细挂评价」，实测有两个问题：
--   ① 没有 ORDER BY，每轮挑中的明细不同，review 行数每跑一次 +1，直到把 COMPLETED 明细耗尽
--      （2026-10-28 主库连跑两轮：5 → 6）；
--   ② 挑中的往往是测试脚本留下的单，演示文案挂在测试订单上，买家侧「我的评价」与
--      商家侧「评价管理」互相看不见；库里没有 COMPLETED 单时（冷装）评价页还会整页空白。
-- 现改为：先自建一笔已签收演示单 FDEMO0007REVK，评价只往它自己的明细上挂。
-- 目标行固定 → 第二轮起 NOT EXISTS 直接挡住（重跑零增长）；明细取库里在售的前 3 个商品，
-- 文案按商品分类取，商品增减都不会让评价页空掉或挂错。
SET @rev_total = (SELECT COALESCE(SUM(t.price), 0)
                    FROM (SELECT price FROM product WHERE status = 1 ORDER BY id LIMIT 3) t);
SET @rev_merchant = (SELECT merchant_id FROM product WHERE status = 1 ORDER BY id LIMIT 1);
SET @rev_user_id = (SELECT id FROM user WHERE username = 'user' LIMIT 1);
-- 地址取「默认优先、没有默认就退而取任一」：只认 is_default=1 会让跑过下单测试、默认地址被改掉的库整段跳过
-- （2026-10-28 在 iso 库实测踩到：user 无默认地址 → 评价种子静默不落地）
SET @rev_addr_id = (SELECT a.id FROM address a
                     WHERE a.user_id = @rev_user_id
                     ORDER BY a.is_default DESC, a.id ASC LIMIT 1);

-- 6.1 已签收演示单（挂在演示账号 user 上，与第 16 节退款单同一买家）
INSERT INTO `order` (order_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
  status, order_type, delivery_type, delivery_mode,
  receiver_name, receiver_phone, receiver_address, remark,
  pay_time, ship_time, receive_time, created_at, updated_at)
SELECT 'FDEMO0007REVK', @rev_user_id, @rev_merchant, a.id, @rev_total, 6.00, @rev_total + 6.00,
  'COMPLETED', 'NORMAL', 'COLD_CHAIN', 'RIDER',
  a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail), '冷链配送 · 已当面签收',
  DATE_SUB(NOW(), INTERVAL 5 DAY), DATE_SUB(NOW(), INTERVAL 4 DAY), DATE_SUB(NOW(), INTERVAL 2 DAY),
  DATE_SUB(NOW(), INTERVAL 5 DAY), NOW()
  FROM address a
 WHERE a.id = @rev_addr_id
   AND @rev_user_id IS NOT NULL
   AND @rev_total > 0
   AND NOT EXISTS (SELECT 1 FROM `order` o WHERE o.order_no = 'FDEMO0007REVK');

SET @rev_order_id = (SELECT id FROM `order` WHERE order_no = 'FDEMO0007REVK' LIMIT 1);

-- 6.2 订单明细（在售前 3 个商品，各 1 件；价格取下单时的商品售价快照）
INSERT INTO order_item (order_id, product_id, product_name, product_image, price, quantity, freshness_level, created_at)
SELECT @rev_order_id, id, name, main_image, price, 1, freshness_level, DATE_SUB(NOW(), INTERVAL 5 DAY)
  FROM (SELECT * FROM product WHERE status = 1 ORDER BY id LIMIT 3) p
 WHERE @rev_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = @rev_order_id)
 ORDER BY p.id;

-- 6.3 支付流水（已签收单必须有成功支付，否则详情页「已支付」与流水自相矛盾）
INSERT INTO payment (pay_no, order_id, channel, amount, status, mock, transaction_id, code_url, created_at, paid_at)
SELECT 'PDEMO0003REVK', @rev_order_id, 'WECHAT', @rev_total + 6.00, 'SUCCESS', 1,
       'MOCKDEMO0003REVKTX', CONCAT('mockpay://pay/PDEMO0003REVK'),
       DATE_SUB(NOW(), INTERVAL 5 DAY), DATE_SUB(NOW(), INTERVAL 5 DAY)
  FROM DUAL
 WHERE @rev_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM payment pm WHERE pm.pay_no = 'PDEMO0003REVK');

-- 6.4 物流轨迹（已签收全程：支付→打包→揽收→签收，按节点幂等）
INSERT INTO logistics_trace (order_id, node, description, location, trace_time, created_at)
SELECT @rev_order_id, x.node, x.description, '成都仓 → 锦江区',
       DATE_SUB(NOW(), INTERVAL x.mins MINUTE), NOW()
  FROM (SELECT 'PAID' AS node, '订单支付成功，等待商家备货' AS description, 7200 AS mins
        UNION ALL SELECT 'PACKED', '商品已完成打包，冷链锁鲜出库', 5040
        UNION ALL SELECT 'SHIPPED', '冷链车已揽收发出，全程 0-4℃ 控温', 3600
        UNION ALL SELECT 'SIGNED', '收件人已当面签收，订单完成', 2880) x
 WHERE @rev_order_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM logistics_trace lt
                    WHERE lt.order_id = @rev_order_id AND lt.node = x.node);

-- 6.5 评价（每行明细一条：星级/文案/图片/匿名/商家回复按商品分类取）
INSERT INTO review (order_id, order_item_id, product_id, user_id, rating, content, images, anonymous, reply, created_at)
SELECT o.id, oi.id, oi.product_id, o.user_id,
       CASE oi.product_id WHEN 1 THEN 5 WHEN 2 THEN 5 ELSE 4 END,
       CASE oi.product_id
         WHEN 1 THEN '苹果非常新鲜，又大又甜，包装也很好，物流很快，冷链配送很到位！'
         WHEN 2 THEN '干苞黄肉，榴莲味浓郁，开了四房肉，值得。'
         WHEN 3 THEN '草莓个头挺大，甜度可以，就是有点压痕，希望包装再加强。'
         ELSE '生鲜品质不错，生产日期新鲜，包装也到位，会考虑回购。' END,
       CASE oi.product_id WHEN 1 THEN '/products/apple.jpg' ELSE NULL END,
       CASE oi.product_id WHEN 3 THEN 1 ELSE 0 END,
       CASE oi.product_id WHEN 3 THEN '感谢支持，会持续把控品质！' ELSE NULL END,
       -- 评价时间必须晚于签收时间，否则评价页时间早于订单完成时间，两侧自相矛盾
       DATE_ADD(o.receive_time, INTERVAL CASE oi.product_id WHEN 1 THEN 2 WHEN 2 THEN 8 ELSE 20 END HOUR)
  FROM `order` o JOIN order_item oi ON oi.order_id = o.id
 WHERE o.order_no = 'FDEMO0007REVK'
   AND NOT EXISTS (SELECT 1 FROM review r WHERE r.order_item_id = oi.id);

-- 6.6 清理无主评价：早期 Java 初始化器把评价挂在自造的 order_id 900001~900004 上，
-- 而这些订单行根本不存在 → 评价管理页「订单号」整列空白，订单详情又查不到这条评价。
-- 判据只看事实（订单不存在即删），不挑内容，因此重复执行只影响同一批残留行。
DELETE FROM review
 WHERE NOT EXISTS (SELECT 1 FROM `order` o WHERE o.id = review.order_id);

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

-- 推荐位曝光/点击：管理端「推荐效果」漏斗的演示数据源
-- 曝光覆盖每个消费者 × 3 个推荐商品；点击时间早于种子冷链订单的支付时间，保证可归因
INSERT INTO user_behavior (user_id, product_id, behavior_type, source, created_at)
SELECT u.id, p.id, 'EXPOSE', 'rec:home', DATE_SUB(NOW(), INTERVAL 2 DAY)
  FROM user u
  JOIN product p ON p.id IN (1, 2, 3)
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_behavior b
                    WHERE b.user_id = u.id AND b.product_id = p.id
                      AND b.behavior_type = 'EXPOSE' AND b.source = 'rec:home');

INSERT INTO user_behavior (user_id, product_id, behavior_type, source, created_at)
SELECT u.id, 2, 'EXPOSE', 'rec:repurchase', DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM user u
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_behavior b
                    WHERE b.user_id = u.id AND b.product_id = 2
                      AND b.behavior_type = 'EXPOSE' AND b.source = 'rec:repurchase');

INSERT INTO user_behavior (user_id, product_id, behavior_type, source, created_at)
SELECT u.id, 2, 'CLICK', 'rec:home', DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM user u
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_behavior b
                    WHERE b.user_id = u.id AND b.product_id = 2
                      AND b.behavior_type = 'CLICK' AND b.source = 'rec:home');

INSERT INTO user_behavior (user_id, product_id, behavior_type, source, created_at)
SELECT u.id, 1, 'CLICK', 'rec:home', DATE_SUB(NOW(), INTERVAL 1 DAY)
  FROM user u
 WHERE u.role = 'USER'
   AND NOT EXISTS (SELECT 1 FROM user_behavior b
                    WHERE b.user_id = u.id AND b.product_id = 1
                      AND b.behavior_type = 'CLICK' AND b.source = 'rec:home');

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

-- 13.1 第二段播种补货记账：与 1.6 同口径，只记本段新增量（6~9 件的商品补到 80）
DROP TEMPORARY TABLE IF EXISTS tmp_seed_stock_delta;
CREATE TEMPORARY TABLE tmp_seed_stock_delta (
  product_id INT PRIMARY KEY, before_stock INT NOT NULL, delta INT NOT NULL, batch_id INT NULL
) ENGINE=InnoDB;
INSERT INTO tmp_seed_stock_delta (product_id, before_stock, delta)
SELECT p.id, s.stock_before, p.stock - s.stock_before
  FROM product p JOIN tmp_seed_stock_snap s ON s.product_id = p.id
 WHERE p.stock > s.stock_before;

INSERT INTO product_batch
  (merchant_id, product_id, batch_no, quantity, available_qty, produced_at, expires_at, unit_cost, status)
SELECT p.merchant_id, p.id, CONCAT('SEEDSTOCK-', @seed_stock_run, '-', p.id), 0, 0,
       COALESCE(p.production_date, CURDATE()),
       COALESCE(p.expiry_date, DATE_ADD(CURDATE(), INTERVAL 30 DAY)),
       p.cost_price, 1
  FROM product p JOIN tmp_seed_stock_delta d ON d.product_id = p.id
 WHERE NOT EXISTS (
     SELECT 1 FROM product_batch b
      WHERE b.product_id = p.id
        AND b.batch_no = CONCAT('SEEDSTOCK-', @seed_stock_run, '-', p.id));

UPDATE tmp_seed_stock_delta d
   SET d.batch_id = (
       SELECT b.id FROM product_batch b
        WHERE b.product_id = d.product_id AND b.status = 1
        ORDER BY (b.batch_no = CONCAT('SEEDSTOCK-', @seed_stock_run, '-', d.product_id)) DESC,
                 b.expires_at ASC, b.id ASC
        LIMIT 1);

UPDATE product_batch b JOIN tmp_seed_stock_delta d ON d.batch_id = b.id
   SET b.quantity = b.quantity + d.delta,
       b.available_qty = b.available_qty + d.delta;

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT p.merchant_id, d.product_id, d.batch_id, d.delta, d.before_stock, d.before_stock + d.delta,
       'PURCHASE_IN', CONCAT('SEEDSTOCK-', @seed_stock_run, '-', d.product_id),
       '播种补货（演示种子脚本自动回填，非真实采购）：售罄商品补回演示库存，同步批次可售量，保证库存=流水累计',
       NULL, NULL, NOW()
  FROM tmp_seed_stock_delta d JOIN product p ON p.id = d.product_id;

UPDATE tmp_seed_stock_snap s JOIN product p ON p.id = s.product_id SET s.stock_before = p.stock;
DROP TEMPORARY TABLE IF EXISTS tmp_seed_stock_delta;
DROP TEMPORARY TABLE IF EXISTS tmp_seed_stock_snap;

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

-- ---------- 17. 退款单留痕（order_refund + order_refund_item）----------
-- 第 16 节只写了订单上的退款快照列（refund_status/refund_no/refund_amount），没有对应的退款单行，
-- 于是「售后与退款」列表整页空白，而订单详情却显示「退款单号 RDEMO0001」——两侧自相矛盾。
-- 这里按同一批业务单号补留痕，字段全部从订单快照反取，保证重跑或改数都不会打脸。
-- 幂等：order_refund.refund_no 有唯一键，仍用 NOT EXISTS 挡住重复执行。

-- 17.1 RDEMO0001 = 全额退款成功（订单 FDEMO0003REFD 已 CANCELLED、快照 refund_status=REFUNDED）
INSERT INTO order_refund (refund_no, order_id, order_no, user_id, merchant_id, kind, amount, reason,
                          status, audit_remark, apply_time, audit_time, refund_time, created_at)
SELECT o.refund_no, o.id, o.order_no, o.user_id, o.merchant_id, 'FULL', o.refund_amount,
       IFNULL(o.refund_reason, '用户申请退款'), 'REFUNDED',
       IFNULL(o.refund_audit_remark, '同意退款，货款原路退回'),
       IFNULL(o.refund_apply_time, o.pay_time), o.refund_time, o.refund_time,
       IFNULL(o.refund_apply_time, o.pay_time)
  FROM `order` o
 WHERE o.order_no = 'FDEMO0003REFD'
   AND o.refund_status = 'REFUNDED' AND o.refund_no IS NOT NULL AND o.refund_amount IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM order_refund r WHERE r.refund_no = o.refund_no);

-- 17.2 RDEMO0002 = 待商家审核（订单 FDEMO0004RFAP 仍 PAID、快照 refund_status=APPLIED）
-- kind 判定与后端一致：退款额==实付额即为 FULL（OrderServiceImpl 按 full→FULL 落库）。
INSERT INTO order_refund (refund_no, order_id, order_no, user_id, merchant_id, kind, amount, reason,
                          status, apply_time, created_at)
SELECT o.refund_no, o.id, o.order_no, o.user_id, o.merchant_id, 'FULL', o.refund_amount,
       IFNULL(o.refund_reason, '用户申请退款'), 'APPLIED',
       IFNULL(o.refund_apply_time, o.pay_time), IFNULL(o.refund_apply_time, o.pay_time)
  FROM `order` o
 WHERE o.order_no = 'FDEMO0004RFAP'
   AND o.refund_status = 'APPLIED' AND o.refund_no IS NOT NULL AND o.refund_amount IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM order_refund r WHERE r.refund_no = o.refund_no);

-- 17.3 退款明细行（单行订单才播：后端全额退款走「末行补差」，唯一一行的明细金额=退款总额（含运费），
-- 与多行按比例分摊的形态不同；一旦这两张演示单变成多行，宁可少播也不播一张对不上账的明细）
INSERT INTO order_refund_item (refund_id, order_item_id, product_id, product_name, price, quantity, amount)
SELECT r.id, oi.id, oi.product_id, oi.product_name, oi.price, oi.quantity, r.amount
  FROM order_refund r
  JOIN `order` o ON o.id = r.order_id
  JOIN order_item oi ON oi.order_id = o.id
 WHERE r.refund_no IN ('RDEMO0001', 'RDEMO0002')
   AND (SELECT COUNT(*) FROM order_item c WHERE c.order_id = o.id) = 1
   AND NOT EXISTS (SELECT 1 FROM order_refund_item ri
                     WHERE ri.refund_id = r.id AND ri.order_item_id = oi.id);

-- ---------- 18. 店铺宣传页配置（merchant_promo）----------
-- 只播「进店链接」：二维码与分槽宣传图是商家上传件（落 uploads/promo/ 磁盘目录），
-- 库里单播一行 JSON 而磁盘没有文件，/api/public/promo-img 会 404，把品牌馆打成碎图。
-- 链接取消费者端品牌馆深链（/brand-hall?shop=商家id），不写 localhost、不指向不存在的 /promo 路由。
-- 历史坑：早期种的是 http://localhost:8081/promo?shop=N，前端没有 /promo 这条路由 → 线上 404。
-- 域名固定为当前线上站点；换域名部署时同步替换这一处。
-- 可见面：品牌馆去掉「通用版」标签、商家中心「店铺宣传页」链接框有值。
-- 幂等：uk_merchant_promo_merchant(merchant_id) 一店一行。
INSERT INTO merchant_promo (merchant_id, link, updated_at)
SELECT m.id, CONCAT('https://www.xianda.me/brand-hall?shop=', m.id), NOW()
  FROM merchant m
 WHERE m.audit_status = 'APPROVED'
   AND NOT EXISTS (SELECT 1 FROM merchant_promo p WHERE p.merchant_id = m.id);

-- ---------- 19. 产地预售预约单（presale_order + 对应订单/支付）----------
-- 可见面：预售详情页的「已抢 N 件 / 剩余名额」进度，以及预约人自己的订单列表。
-- 三条硬约束：
--   a) 挂 user01/user02（见 1.5 节），绝不挂 user —— soldCount 直接数行，
--      countMyActive 又按未取消订单判限购，挂错账号等于当场把「立即预约」按钮顶死；
--   b) 只挂未取消的真实订单：已取消订单后端不计参与，且会被 ParticipationCleaner 删行；
--   c) 预售语义是「先付款、到期统一发货」，所以状态给 PAID 且不发货。
SET @ps_act_id = (SELECT id FROM presale_activity
                   WHERE status = 1 AND start_time <= NOW() AND end_time >= NOW()
                   ORDER BY id LIMIT 1);
SET @ps_prod_id = (SELECT product_id FROM presale_activity WHERE id = @ps_act_id);
SET @ps_price   = (SELECT presale_price FROM presale_activity WHERE id = @ps_act_id);
SET @ps_title   = (SELECT title FROM presale_activity WHERE id = @ps_act_id);
SET @ps_deliver = (SELECT delivery_time FROM presale_activity WHERE id = @ps_act_id);

-- 19.1 先扣名额（与后端 reserve 的「扣名额 → 下单 → 记参与」同序；只按本轮真正新增的单数扣）
SET @ps_new = (SELECT COUNT(*) FROM (SELECT 'FDEMO0005PRES' AS order_no
                                     UNION ALL SELECT 'FDEMO0006PRES') x
                WHERE NOT EXISTS (SELECT 1 FROM `order` o WHERE o.order_no = x.order_no));
UPDATE presale_activity
   SET presale_stock = GREATEST(presale_stock - @ps_new, 0)
 WHERE id = @ps_act_id AND @ps_new > 0;

-- 19.2 预约订单
INSERT INTO `order` (order_no, user_id, merchant_id, address_id, total_amount, freight_amount, pay_amount,
  status, order_type, delivery_type, delivery_mode, expected_delivery_time,
  receiver_name, receiver_phone, receiver_address, remark, pay_time, created_at, updated_at, refund_status)
SELECT x.order_no, u.id, p.merchant_id, a.id, @ps_price, 0.00, @ps_price,
  'PAID', 'PRESALE', IF(p.cold_chain_required = 1, 'COLD_CHAIN', 'NORMAL'), 'STANDARD', @ps_deliver,
  a.receiver, a.phone, CONCAT(a.province, a.city, a.district, a.detail),
  CONCAT('产地预售：', @ps_title), DATE_SUB(NOW(), INTERVAL 3 HOUR),
  DATE_SUB(NOW(), INTERVAL 3 HOUR), NOW(), 'NONE'
  FROM (SELECT 'user01' AS uname, 'FDEMO0005PRES' AS order_no
        UNION ALL SELECT 'user02', 'FDEMO0006PRES') x
  JOIN user u ON u.username = x.uname
  JOIN address a ON a.user_id = u.id
  JOIN product p ON p.id = @ps_prod_id
 WHERE @ps_act_id IS NOT NULL AND @ps_price IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM `order` o WHERE o.order_no = x.order_no)
 ORDER BY x.order_no
 LIMIT 2;

-- 19.3 订单明细（预售价、1 件）
INSERT INTO order_item (order_id, product_id, product_name, product_image, price, quantity, freshness_level, created_at)
SELECT o.id, p.id, p.name, p.main_image, @ps_price, 1, p.freshness_level, o.created_at
  FROM `order` o JOIN product p ON p.id = @ps_prod_id
 WHERE o.order_no IN ('FDEMO0005PRES', 'FDEMO0006PRES')
   AND NOT EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.id);

-- 19.4 支付记录（pay_no = 订单号前加 P，与其余演示单同构）
INSERT INTO payment (pay_no, order_id, channel, amount, status, mock, transaction_id, created_at, paid_at)
SELECT CONCAT('P', SUBSTRING(o.order_no, 2)), o.id, 'WECHAT', o.pay_amount, 'SUCCESS', 1,
       CONCAT('MOCK', o.id), o.created_at, o.pay_time
  FROM `order` o
 WHERE o.order_no IN ('FDEMO0005PRES', 'FDEMO0006PRES')
   AND NOT EXISTS (SELECT 1 FROM payment pm WHERE pm.order_id = o.id);

-- 19.5 参与记录（唯一键含 order_id，这里 order_id 非空，NOT EXISTS 仍能挡住重跑）
INSERT INTO presale_order (activity_id, user_id, order_id, created_at)
SELECT @ps_act_id, o.user_id, o.id, o.created_at
  FROM `order` o
 WHERE o.order_no IN ('FDEMO0005PRES', 'FDEMO0006PRES')
   AND o.status <> 'CANCELLED' AND @ps_act_id IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM presale_order po
                     WHERE po.activity_id = @ps_act_id AND po.order_id = o.id);

-- ---------- 20. 临期折扣提醒（discount_reminder）----------
-- 后端 DemoDataInitializer.initDiscountReminder 锚死「浆果类 + 蓝莓」，商品被裁剪过的库永远
-- 匹配不到，且它的表级门禁（selectCount>0 即跳过）让老库再也不会补这一行；这里改成
-- 「在售、有货、到期最近」的那一个商品，谁临期提醒谁，品类名不再成为前提。
-- 折扣价同时是购物车与结算的到手价来源（PromotionServiceImpl.activeDiscounts），
-- 因此全站只保留一条生效提醒，避免整站在打折、演示金额失控。
-- 窗口与后端「一键采纳」同口径：结束时间取「两天后」与「到期日 23:59」中更早者。
-- 幂等：已有生效中的提醒就整段跳过（NOT EXISTS 全表判定 + status=1 + 时间窗包住当前时刻）。
INSERT INTO discount_reminder (product_id, original_price, discount_rate, discount_price, reason,
                               start_time, end_time, status, created_at)
SELECT p.id, p.price, 0.70, ROUND(p.price * 0.70, 2),
       CASE WHEN p.expiry_date IS NULL OR p.expiry_date > DATE_ADD(CURDATE(), INTERVAL 7 DAY)
            THEN 'DYNAMIC' ELSE 'NEAR_EXPIRY' END,
       DATE_SUB(NOW(), INTERVAL 1 HOUR),
       GREATEST(DATE_ADD(NOW(), INTERVAL 2 HOUR),
                LEAST(DATE_ADD(NOW(), INTERVAL 2 DAY),
                      IFNULL(TIMESTAMP(p.expiry_date, '23:59:59'), DATE_ADD(NOW(), INTERVAL 2 DAY)))),
       1, NOW()
  FROM product p
 WHERE p.status = 1 AND p.stock > 0
   AND (SELECT COUNT(*) FROM discount_reminder d
         WHERE d.status = 1 AND d.start_time <= NOW() AND d.end_time >= NOW()) = 0
 ORDER BY ISNULL(p.expiry_date), p.expiry_date ASC, p.id ASC
 LIMIT 1;

-- ---------- 回归夹具：SELF 渠道商家（ui_flows 履约链路） ----------
-- 背景：DemoDataInitializer 只造 PLATFORM 渠道的两个商家，全新库上没有任何 SELF 商家，
--      ui_flows 的「商家手动履约 → 用户确认收货 → 评价」三条断言必然假红（2026-12-24 实测：
--      CI 全新库只有 merchant 1/2 且都是 PLATFORM）。
--      merchant 显式写 id=3：ui_flows 按 merchantId=3 取店，靠自增拿不到稳定值。
-- category / member_level 也要兜底：种子在后端 ready 后立即执行，而 DemoDataInitializer 的楼层是
-- 并发灌的（CI 实测此刻 category 仍 0 行，子查询取 id 得到 NULL → ERROR 1048 category_id cannot be null）。
INSERT INTO `member_level` (`level`, `name`)
SELECT 1, '普通会员' WHERE NOT EXISTS (SELECT 1 FROM `member_level`);

INSERT INTO `category` (`name`, `parent_id`, `sort`)
SELECT '冷鲜肉禽', 0, 99 WHERE NOT EXISTS (SELECT 1 FROM `category`);

INSERT INTO `user` (`username`, `password`, `nickname`, `phone`, `role`, `status`, `member_level_id`, `created_at`, `updated_at`)
SELECT 'shop_b', '$2a$10$LrkZJzBGCm85xEUYjlmcouiwVeChS9w3KCKYz0BUUYjpnwMdrmwFq', '绿色冷鲜坊', '13800000098',
       'MERCHANT', 1, (SELECT `id` FROM `member_level` ORDER BY `id` LIMIT 1), NOW(), NOW()
 WHERE NOT EXISTS (SELECT 1 FROM `user` WHERE `username` = 'shop_b');

INSERT INTO `merchant`
  (`id`, `user_id`, `shop_name`, `description`, `contact_name`, `contact_phone`, `address`,
   `cold_chain_certified`, `half_hour_enabled`, `business_start`, `business_end`,
   `latitude`, `longitude`, `delivery_radius_km`, `audit_status`, `balance`, `frozen_balance`,
   `delivery_channel`, `coord_status`, `created_at`, `updated_at`)
SELECT 3, u.`id`, '绿色冷鲜坊', '演示用第二商家：冷鲜类目小店（答辩演示夹具）', '李老板', '13800000098',
       '四川省成都市高新区演示路 98 号', 1, 1, '00:00:00', '23:59:59',
       30.586900, 103.955600, 30.00, 'APPROVED', 0.00, 0.00,
       'SELF', 'OK', NOW(), NOW()
  FROM `user` u
 WHERE u.`username` = 'shop_b'
   AND NOT EXISTS (SELECT 1 FROM `merchant` m WHERE m.`id` = 3);

INSERT INTO `product`
  (`merchant_id`, `category_id`, `name`, `subtitle`, `main_image`, `price`, `cost_price`, `original_price`,
   `stock`, `unit`, `origin_place`, `shelf_life_days`, `freshness_level`, `cold_chain_required`,
   `temp_zone`, `status`, `description`, `alert_threshold`, `fulfillment_mode`, `created_at`, `updated_at`)
SELECT 3, (SELECT `id` FROM `category` ORDER BY `id` LIMIT 1), '冷鲜鸡胸肉 500g', '冷链直配 每日新鲜',
       '/products/chicken.jpg', 25.90, 18.00, 29.90, 200, '盒', '四川成都', 5, 'FRESH', 1, 'COLD', 1,
       '演示用商品：归商家B（绿色冷鲜坊）所有，用于跨商家越权演示。', 10, 'HOLD', NOW(), NOW()
  FROM DUAL
 WHERE EXISTS (SELECT 1 FROM `merchant` m WHERE m.`id` = 3)
   AND NOT EXISTS (SELECT 1 FROM `product` p WHERE p.`merchant_id` = 3);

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
