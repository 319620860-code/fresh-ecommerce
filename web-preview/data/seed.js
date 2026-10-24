'use strict';
/** 种子数据：与后端 DataInitializer / DemoDataInitializer / seed_demo_data.sql 对齐的演示数据集 */
const U = require('../lib/util');

const DAY = U.DAY;
const NOW = Date.now();

function buildSeed() {
  const rng = U.mulberry32(20261022);
  const seq = {};
  const nid = (t) => (seq[t] = (seq[t] || 0) + 1);
  const st = { version: 1, createdAt: NOW, seq };
  const T = (name) => (st[name] = []);
  T('users'); T('merchants'); T('categories'); T('products'); T('seckills'); T('presales');
  T('seckillOrders'); T('presaleOrders'); T('couponTemplates'); T('userCoupons');
  T('orders'); T('orderItems'); T('payments'); T('refunds'); T('refundItems'); T('traces');
  T('addresses'); T('cartItems'); T('notifications'); T('reviews'); T('behaviors');
  T('stockLogs'); T('stockAlerts'); T('temperatureRecords'); T('suppliers'); T('purchases');
  T('invoices'); T('withdrawals'); T('settlements'); T('riders'); T('deliveryZones');
  T('memberLevels'); T('salesDaily'); T('pointsLogs'); T('slaAlerts'); T('aftersaleTickets');
  T('captchas'); T('smsCodes');

  /* ---------- 用户 ---------- */
  const mkUser = (username, nickname, role, phone, extra = {}) => {
    const id = nid('users');
    st.users.push({
      id, username, password: '123456', nickname, phone, email: `${username}@fresh.local`,
      avatar: null, role, status: 1, points: 0, growth: 0, memberLevelId: 1,
      createdAt: U.daysAgo(90), revokedAt: null, ...extra
    });
    return id;
  };
  const ADMIN = mkUser('admin', '平台管理员', 'ADMIN', '13800000001');
  const SHOP = mkUser('shop', '优选生鲜旗舰店', 'MERCHANT', '13800000002');
  const DEMO_USER = mkUser('user', '鲜达用户', 'USER', '13800000003', { points: 200, growth: 600, memberLevelId: 2 });
  const SHOP2 = mkUser('shop2', '冷鲜世家', 'MERCHANT', '13800000004');
  for (let i = 1; i <= 6; i++) mkUser(`user0${i}`, `鲜达用户0${i}`, 'USER', `1380010000${i}`);

  /* ---------- 商家 ---------- */
  st.merchants.push({
    id: nid('merchants'), userId: SHOP, shopName: '优选生鲜旗舰店', logo: '🏪',
    description: '产地直供，全程冷链，当日采当日发。', contactName: '王店长', contactPhone: '13800000002',
    address: '四川省成都市双流区航空港南路 88 号', coldChainCertified: 1, auditStatus: 'APPROVED',
    auditRemark: null, latitude: 30.5789, longitude: 103.9476, deliveryRadiusKm: 30.0,
    halfHourEnabled: 1, businessStart: '08:00', businessEnd: '22:00', commissionRate: 0.05,
    fund: { balance: 0, frozenBalance: 0, totalSettled: 0, totalCommission: 0, totalWithdrawn: 0 },
    createdAt: U.daysAgo(60), updatedAt: U.daysAgo(60)
  });
  st.merchants.push({
    id: nid('merchants'), userId: SHOP2, shopName: '冷鲜世家', logo: '🧊',
    description: '专注冻品冻肉供应链。', contactName: '李冷链', contactPhone: '13800000004',
    address: '四川省成都市郫都区蜀新大道 6 号', coldChainCertified: 1, auditStatus: 'PENDING',
    auditRemark: null, latitude: 30.7462, longitude: 103.9002, deliveryRadiusKm: 20.0,
    halfHourEnabled: 0, businessStart: '09:00', businessEnd: '20:00', commissionRate: 0.05,
    fund: { balance: 0, frozenBalance: 0, totalSettled: 0, totalCommission: 0, totalWithdrawn: 0 },
    createdAt: U.daysAgo(2), updatedAt: U.daysAgo(2)
  });

  /* ---------- 分类 ---------- */
  const cats = [
    [1, '时令水果', '🍎', 0, 1], [2, '肉禽蛋品', '🥩', 0, 2], [3, '海鲜水产', '🦐', 0, 3],
    [4, '冷冻面点', '🥟', 0, 4], [5, '蔬菜豆制品', '🥬', 0, 5], [6, '乳品烘焙', '🥛', 0, 6],
    [11, '苹果梨', '🍐', 1, 7], [12, '浆果类', '🫐', 1, 8], [17, '热带水果', '🥭', 1, 9],
    [13, '牛排羊肉', '🥩', 2, 10], [15, '禽类', '🐔', 2, 11], [16, '禽蛋', '🥚', 2, 12],
    [14, '虾蟹贝类', '🦐', 3, 13], [18, '鱼类', '🐟', 3, 14]
  ];
  for (const [id, name, icon, parentId, sort] of cats) {
    st.categories.push({ id, name, icon, parentId, sort, createdAt: U.daysAgo(90) });
  }
  const catName = (id) => st.categories.find((c) => c.id === id)?.name || '';

  /* ---------- 商品 ---------- */
  // [id, 名称, 副标题, 分类, 价, 原价, 库存, 单位, 产地, 保质期, 新鲜度, 冷链, 销量, 图片, 描述]
  const productDefs = [
    [1, '山东烟台红富士苹果 5kg 礼盒装', '脆甜多汁 · 礼盒标配', 11, 39.90, 59.90, 200, '箱', '山东烟台', 30, 'FRESH', 0, 1520, '/products/apple.jpg', '烟台栖霞核心产区，糖度 14+，果径 80mm 以上，礼盒装送礼自用两相宜。'],
    [2, '泰国金枕榴莲 1个（约3-4斤）', '干包黄肉 · 自然树熟', 17, 89.90, 109.90, 56, '个', '泰国东部', 7, 'FRESH', 0, 320, '/products/durian.jpg', '泰国东部老树果，干包黄肉，甜度高纤维细，到货即食。'],
    [3, '丹东 99 草莓 2盒装', '当日采摘 · 顺丰冷链', 12, 69.90, 99.90, 80, '组', '辽宁丹东', 5, 'FRESH', 1, 890, '/products/strawberry.jpg', '丹东东港九九草莓，单果 20g+，酸甜比恰到好处。'],
    [4, '云南蓝莓 12盒（中大果）', '澄江高原蓝 · 14mm 大果', 12, 79.90, 99.90, 40, '组', '云南澄江', 5, 'FRESH', 1, 210, '/products/blueberry.jpg', '高原昼夜温差大，果粉厚、花青素足，当前七折临期特惠。'],
    [5, '新疆库尔勒香梨 5kg', '香水梨 · 皮薄多汁', 11, 29.90, 39.90, 150, '箱', '新疆库尔勒', 45, 'FRESH', 0, 760, '/products/pear.jpg', '库尔勒核心产区香梨，香气浓郁，渣少汁多。'],
    [6, '内蒙古草原羔羊腿 2kg', '草原放牧 · 排酸工艺', 13, 168.00, 199.00, 30, '件', '内蒙古锡林郭勒', 365, 'FROZEN', 1, 96, '/products/lamb.jpg', '锡林郭勒草原羔羊，低温排酸 24 小时，膻味轻肉感嫩。'],
    [7, '散养土鸡蛋 30枚', '林下散养 · 蛋黄橙红', 16, 35.80, 42.80, 300, '盒', '湖北黄冈', 30, 'FRESH', 0, 2300, '/products/egg.jpg', '林下散养土鸡产蛋，蛋清浓稠蛋黄橙红，30 枚防震装。'],
    [8, '清远鸡 1只（约2.2斤）', '现宰直发 · 冰鲜到家', 15, 68.00, 78.00, 60, '只', '广东清远', 7, 'COLD', 1, 450, '/products/chicken.jpg', '清远麻鸡，冰鲜排酸，皮爽肉嫩，适合白切煲汤。'],
    [9, '厄瓜多尔冻白虾 2kg（40/50规格）', '活冻锁鲜 · 壳薄肉厚', 14, 139.00, 169.00, 45, '箱', '厄瓜多尔', 365, 'FROZEN', 1, 610, '/products/shrimp.jpg', '厄瓜多尔盐田白虾，船上 -45℃ 活冻，解冻几乎无冰衣。'],
    [10, '阳澄湖大闸蟹 8只礼盒（公3.5母2.5）', '阳澄湖产区 · 蟹扣可查', 14, 398.00, 458.00, 20, '盒', '江苏苏州阳澄湖', 7, 'COLD', 1, 88, '/products/crab.jpg', '阳澄湖围网养殖，公 3.5 两母 2.5 两，蟹黄饱满，配礼品袋。'],
    [11, '手工虾饺皇 1袋（24只）', '水晶皮 · 整虾入馅', 4, 39.90, 49.90, 120, '袋', '广东广州', 180, 'FROZEN', 1, 340, '/products/dumpling.jpg', '粤式点心师傅手工包制，整虾入馅，蒸 8 分钟即食。'],
    [12, '有机菠菜 300g', '彭州基地 · 当日采收', 5, 9.90, 13.90, 80, '份', '四川彭州', 3, 'FRESH', 0, 990, '/products/spinach.jpg', '有机认证基地菠菜，农残检测合格，叶片厚实。'],
    [13, '有机西红柿 2kg', '沙瓤多汁 · 自然熟', 5, 19.90, 29.90, 100, '箱', '山东寿光', 10, 'FRESH', 0, 1200, '/products/tomato.jpg', '寿光日光温室自然熟西红柿，沙瓤酸甜，做菜生吃两宜。'],
    [14, '低温鲜牛奶 2提（12盒）', '巴氏杀菌 · 21 天短保', 6, 59.90, 69.90, 70, '提', '四川眉山', 15, 'COLD', 1, 540, '/products/milk.jpg', '75℃ 巴氏杀菌，保留乳铁蛋白与活性物质，全程 2-6℃ 冷链。']
  ];
  const tempZoneOf = (f) => (f === 'FROZEN' ? 'FROZEN' : f === 'COLD' ? 'COLD' : 'NORMAL');
  // 冷链必需的商品不允许落在常温温区：否则「冷链配送」订单的在途温度会采出 17℃/常温，与拦截口径自相矛盾
  const zoneOf = (f, cold) => (tempZoneOf(f) === 'NORMAL' && Number(cold) === 1 ? 'COLD' : tempZoneOf(f));
  for (const [id, name, subtitle, categoryId, price, originalPrice, stock, unit, originPlace, shelfLifeDays, freshnessLevel, coldChainRequired, sales, mainImage, description] of productDefs) {
    const discount = id === 4 ? { discountPrice: U.round2(79.90 * 0.7), discountRate: 0.70 } : {};
    const tempZone = zoneOf(freshnessLevel, coldChainRequired);
    st.products.push({
      id, merchantId: 1, categoryId, name, subtitle, mainImage, images: mainImage,
      price, originalPrice, stock, alertThreshold: id === 2 ? 20 : 10, unit, originPlace,
      shelfLifeDays, productionDate: U.fmtDate(U.daysAgo(1)), expiryDate: U.fmtDate(U.daysAfter(shelfLifeDays - 1)),
      freshnessLevel, coldChainRequired, tempZone, sales, status: 1,
      description, dynamicRate: null, dynamicPrice: null, dynamicExpireAt: null,
      createdAt: U.daysAgo(60), updatedAt: U.daysAgo(1), ...discount
    });
  }
  const P = (id) => st.products.find((p) => p.id === id);

  /* ---------- D2/D3/D6 竞争力优化演示字段：标重/允许偏差/份量标签/质检报告 ---------- */
  // specWeight 标重(g) · weightTolerance 允许偏差率 · servingTag SMALL-一人份 FAMILY-家庭装
  const specDefs = {
    1: { specWeight: 5000, weightTolerance: 0.05, servingTag: 'FAMILY' },
    3: { specWeight: 500, weightTolerance: 0.08, servingTag: 'SMALL' },
    4: { specWeight: 1440, weightTolerance: 0.06, servingTag: 'FAMILY' },
    5: { specWeight: 5000, weightTolerance: 0.05, servingTag: 'FAMILY' },
    6: { specWeight: 2000, weightTolerance: 0.05, servingTag: 'FAMILY' },
    7: { specWeight: 1650, weightTolerance: 0.06, servingTag: 'FAMILY' },
    8: { specWeight: 1100, weightTolerance: 0.08, servingTag: 'SMALL' },
    9: { specWeight: 2000, weightTolerance: 0.04, servingTag: 'FAMILY' },
    11: { specWeight: 480, weightTolerance: 0.06, servingTag: 'FAMILY' },
    12: { specWeight: 300, weightTolerance: 0.08, servingTag: 'SMALL' },
    13: { specWeight: 2000, weightTolerance: 0.06, servingTag: 'FAMILY' },
    14: { specWeight: 1956, weightTolerance: 0.03, servingTag: 'FAMILY' }
  };
  const reportDefs = {
    3: ['2026-10 批次农残检测报告（丹东 99 草莓）', '/products/strawberry.jpg'],
    9: ['2026-Q4 出入境检验检疫报告（冻白虾）', '/products/shrimp.jpg'],
    12: ['有机产品认证与农残检测报告（菠菜）', '/products/spinach.jpg'],
    14: ['乳品蛋白质与微生物检测报告（鲜牛奶）', '/products/milk.jpg']
  };
  for (const [pid, spec] of Object.entries(specDefs)) {
    const p = P(Number(pid));
    if (p) Object.assign(p, spec);
  }
  for (const [pid, [name, url]] of Object.entries(reportDefs)) {
    const p = P(Number(pid));
    if (p) { p.qualityReportName = name; p.qualityReportUrl = url; }
  }

  /* ---------- 秒杀活动（11 场） ---------- */
  const hourFloor = NOW - (U.shift8(NOW).getUTCMinutes() * 60 + U.shift8(NOW).getUTCSeconds()) * 1000;
  const seckillDefs = [
    ['草莓秒杀 · 丹东99 直降 20 元', 3, 49.90, 100, hourFloor - 30 * 60e3, hourFloor + 90 * 60e3],
    ['蓝莓秒杀 · 云南12盒中大果', 4, 59.90, 80, hourFloor - 30 * 60e3, hourFloor + 90 * 60e3],
    ['白虾秒杀 · 厄瓜多尔40/50大规格', 9, 99.00, 60, hourFloor - 30 * 60e3, hourFloor + 90 * 60e3],
    ['大闸蟹早鸟秒杀 · 限时预约', 10, 299.00, 100, NOW + 2 * 3600e3, NOW + 6 * 3600e3],
    ['鲜牛奶秒杀 · 低温醇香2提', 14, 39.90, 100, NOW + 2 * 3600e3, NOW + 6 * 3600e3],
    ['土鸡蛋秒杀 · 散养30枚', 7, 25.90, 100, NOW + 2 * 3600e3, NOW + 6 * 3600e3],
    ['早市秒杀 · 红富士苹果礼盒', 1, 29.90, 100, U.startOfDayOffset(U.daysAfter(1)) + 10 * 3600e3, U.startOfDayOffset(U.daysAfter(1)) + 14 * 3600e3],
    ['早市秒杀 · 库尔勒香梨5kg', 5, 19.90, 100, U.startOfDayOffset(U.daysAfter(1)) + 10 * 3600e3, U.startOfDayOffset(U.daysAfter(1)) + 14 * 3600e3],
    ['早市秒杀 · 手工虾饺皇24只', 11, 29.90, 100, U.startOfDayOffset(U.daysAfter(1)) + 10 * 3600e3, U.startOfDayOffset(U.daysAfter(1)) + 14 * 3600e3],
    ['晚间秒杀 · 有机菠菜300g', 12, 6.90, 20, U.startOfDayOffset(U.daysAgo(1)) + 22 * 3600e3, U.startOfDayOffset(U.daysAgo(1)) + 23 * 3600e3],
    ['晚间秒杀 · 草原羔羊腿2kg', 6, 99.00, 20, U.startOfDayOffset(U.daysAgo(1)) + 22 * 3600e3, U.startOfDayOffset(U.daysAgo(1)) + 23 * 3600e3]
  ];
  for (const [title, productId, seckillPrice, seckillStock, startTime, endTime] of seckillDefs) {
    st.seckills.push({
      id: nid('seckills'), title, productId, seckillPrice, seckillStock, soldCount: 0,
      limitPerUser: 1, startTime: U.fmt(startTime), endTime: U.fmt(endTime), status: 1,
      createdAt: U.daysAgo(3)
    });
  }
  // 已结束场次：每位 USER 有一条参与记录（与后端种子一致）
  for (const sk of st.seckills) {
    if (new Date(sk.endTime.replace(' ', 'T') + '+08:00').getTime() >= NOW) continue;
    for (const u of st.users.filter((x) => x.role === 'USER')) {
      st.seckillOrders.push({ id: nid('seckillOrders'), activityId: sk.id, userId: u.id, orderId: null, createdAt: U.daysAgo(1) });
    }
  }

  /* ---------- 预售活动（4 场） ---------- */
  const presaleDefs = [
    ['金枕榴莲整箱预售 · 产地直发', 2, 79.90, 50, 2, U.startOfDayOffset(U.daysAgo(1)) + 10 * 3600e3, U.startOfDayOffset(U.daysAgo(1)) + 3 * DAY, null],
    ['有机西红柿预售 · 沙瓤多汁2kg', 13, 12.90, 60, 3, U.startOfDayOffset(U.daysAgo(1)) + 10 * 3600e3, U.startOfDayOffset(U.daysAgo(1)) + 3 * DAY, null],
    ['草原羔羊腿年货预售 · 提前锁价', 6, 148.00, 20, 3, U.startOfDayOffset(U.daysAfter(1)) + 14 * 3600e3, U.startOfDayOffset(U.daysAfter(1)) + 5 * DAY + 14 * 3600e3, U.startOfDayOffset(U.daysAfter(1)) + 6 * DAY + 14 * 3600e3],
    ['清远鸡预售 · 现宰直发1只', 8, 49.90, 30, 2, U.startOfDayOffset(U.daysAfter(2)) + 10 * 3600e3, U.startOfDayOffset(U.daysAfter(2)) + 5 * DAY + 10 * 3600e3, U.startOfDayOffset(U.daysAfter(2)) + 6 * DAY + 10 * 3600e3]
  ];
  for (const [title, productId, presalePrice, presaleStock, limitPerUser, startTime, endTime, deliveryTime] of presaleDefs) {
    st.presales.push({
      id: nid('presales'), title, productId, presalePrice, presaleStock, soldCount: 0,
      limitPerUser, startTime: U.fmt(startTime), endTime: U.fmt(endTime),
      deliveryTime: deliveryTime ? U.fmt(deliveryTime) : null, status: 1, createdAt: U.daysAgo(2)
    });
  }

  /* ---------- 优惠券 ---------- */
  const couponDefs = [
    ['NEW30_10', '新人专享 满30减10', 'FULL_REDUCTION', 30, 10, null, null, 1, 9999],
    ['FULL99_15', '满99减15 全场券', 'FULL_REDUCTION', 99, 15, null, null, 2, 9999],
    ['FULL199_40', '满199减40 全场券', 'FULL_REDUCTION', 199, 40, null, null, 1, 2000],
    ['DISCOUNT90', '全场9折券（无门槛）', 'DISCOUNT', 0, 0, 0.90, 30, 1, 9999],
    ['FULL299_50', '满299减50 大额券', 'FULL_REDUCTION', 299, 50, null, null, 1, 2000],
    // 会员等级专属：memberLevelId 2=银卡及以上 3=金卡及以上（0/缺省=全员可领）
    ['SILVER59_12', '银卡专享 满59减12', 'FULL_REDUCTION', 59, 12, null, null, 1, 3000, 2],
    ['GOLD29_8', '金卡专享 满29减8', 'FULL_REDUCTION', 29, 8, null, null, 1, 2000, 3]
  ];
  for (const [templateCode, name, type, threshold, amount, discountRate, discountCap, perLimit, totalCount, memberLevelId] of couponDefs) {
    st.couponTemplates.push({
      id: nid('couponTemplates'), templateCode, name, type, threshold, amount, discountRate, discountCap,
      scope: 'ALL', perLimit, totalCount, claimedCount: 0, validDays: 30, status: 1,
      memberLevelId: memberLevelId || 0,
      startTime: U.fmt(U.daysAgo(1)), endTime: U.fmt(U.daysAfter(30))
    });
  }
  const demoUserCoupons = [
    [1, 'UNUSED'], [2, 'UNUSED'], [4, 'UNUSED'], [3, 'EXPIRED']
  ];
  for (const [templateId, status] of demoUserCoupons) {
    st.userCoupons.push({
      id: nid('userCoupons'), userId: DEMO_USER, templateId,
      couponCode: `DEMO${templateId}-${DEMO_USER}-${U.randCode(5, rng)}`, status,
      claimedAt: U.fmt(U.daysAgo(20)), expireAt: U.fmt(status === 'EXPIRED' ? U.daysAgo(1) : U.daysAfter(30)),
      usedAt: null, orderNo: null
    });
  }

  /* ---------- 会员等级 / 配送区域 / 骑手 ---------- */
  st.memberLevels.push(
    { id: 1, name: '普通会员', growthMin: 0, discountRate: 1.00, pointsRate: 1.00 },
    { id: 2, name: '银卡会员', growthMin: 500, discountRate: 0.95, pointsRate: 1.20 },
    { id: 3, name: '金卡会员', growthMin: 2000, discountRate: 0.90, pointsRate: 1.50 }
  );
  st.deliveryZones.push(
    { id: 1, zoneName: '成都市主城区（五城区+高新）', city: '成都', coldChainSupported: 1, halfHourSupported: 1, deliveryFee: 0.00, minOrderAmount: 29.00, createdAt: U.daysAgo(90) },
    { id: 2, zoneName: '成都市近郊（双流/温江/郫都）', city: '成都', coldChainSupported: 0, halfHourSupported: 0, deliveryFee: 6.00, minOrderAmount: 39.00, createdAt: U.daysAgo(90) },
    { id: 3, zoneName: '北京市朝阳区', city: '北京', coldChainSupported: 1, halfHourSupported: 0, deliveryFee: 8.00, minOrderAmount: 49.00, createdAt: U.daysAgo(90) }
  );
  st.riders.push(
    { id: 1, name: '骑手小鲜', phone: '13800000001', latitude: 30.6000, longitude: 103.9800, status: 'IDLE' },
    { id: 2, name: '骑手阿冷', phone: '13800000002', latitude: 30.6200, longitude: 104.0200, status: 'IDLE' },
    { id: 3, name: '骑手老周', phone: '13800000003', latitude: 30.5700, longitude: 103.9300, status: 'IDLE' }
  );

  /* ---------- 收货地址（演示用户 3 个，均在冷链区） ---------- */
  st.addresses.push(
    { id: nid('addresses'), userId: DEMO_USER, receiver: '张三', phone: '13800000003', province: '四川省', city: '成都市', district: '武侯区', detail: '科华北路 66 号', isDefault: 1, inColdZone: 1, latitude: 30.6394, longitude: 104.0633, createdAt: U.daysAgo(60), updatedAt: U.daysAgo(60) },
    { id: nid('addresses'), userId: DEMO_USER, receiver: '张三', phone: '13800000003', province: '四川省', city: '成都市', district: '武侯区', detail: '天府大道北段 1288 号', isDefault: 0, inColdZone: 1, latitude: 30.6394, longitude: 104.0633, createdAt: U.daysAgo(60), updatedAt: U.daysAgo(60) },
    { id: nid('addresses'), userId: DEMO_USER, receiver: '张三', phone: '13800000003', province: '四川省', city: '成都市', district: '双流区', detail: '航空港南路 88 号', isDefault: 0, inColdZone: 1, latitude: 30.5789, longitude: 103.9476, createdAt: U.daysAgo(60), updatedAt: U.daysAgo(60) }
  );
  const ADDR = st.addresses[0];

  /* ---------- 供应商 / 采购 ---------- */
  st.suppliers.push(
    {
      id: nid('suppliers'), merchantId: 1, name: '海南果业合作社', contact: '李四', phone: '13700002222',
      remark: '主营热带水果', createdAt: U.daysAgo(60),
      creditCode: '93460000MA5T1X8K2B', licenseNo: '460000120260A1234', foodLicenseNo: 'JY14601001234567',
      licenseExpiry: U.fmtDate(U.daysAfter(400, NOW)), foodLicenseExpiry: U.fmtDate(U.daysAfter(25, NOW)),
      qualificationStatus: 'VERIFIED'
    },
    {
      id: nid('suppliers'), merchantId: 1, name: '彭州有机蔬菜基地', contact: '王菜农', phone: '13700003333',
      remark: '当日采当日发', createdAt: U.daysAgo(60),
      creditCode: '92510182MA6CP3Q77D', licenseNo: '510182120250B8899', foodLicenseNo: 'JY25101820887654',
      licenseExpiry: U.fmtDate(U.daysAgo(12, NOW)), foodLicenseExpiry: U.fmtDate(U.daysAfter(300, NOW)),
      qualificationStatus: 'EXPIRED'
    }
  );
  st.purchases.push(
    { id: nid('purchases'), purchaseNo: `CG${U.daysAgo(30)}K3T9`, merchantId: 1, productId: 1, quantity: 100, supplierId: 1, supplier: '海南果业合作社', unitPrice: 18.00, status: 'STOCKED', batchNo: 'BX-P1-01', producedAt: U.fmtDate(U.daysAgo(28)), expiresAt: U.fmtDate(U.daysAfter(12)), remark: '首批备货', createdAt: U.daysAgo(30), stockedAt: U.daysAgo(30) },
    // 同一商品再压两个批次，到期日更早 → 「临期批次」弹窗按到期日升序演示先到期先出
    { id: nid('purchases'), purchaseNo: `CG${U.daysAgo(12)}J5R1`, merchantId: 1, productId: 1, quantity: 60, supplierId: 1, supplier: '海南果业合作社', unitPrice: 17.50, status: 'STOCKED', batchNo: 'BX-P1-02', producedAt: U.fmtDate(U.daysAgo(11)), expiresAt: U.fmtDate(U.daysAfter(3)), remark: '短期周转批次', createdAt: U.daysAgo(12), stockedAt: U.daysAgo(12) },
    { id: nid('purchases'), purchaseNo: `CG${U.daysAgo(5)}T7Q4`, merchantId: 1, productId: 1, quantity: 40, supplierId: 1, supplier: '海南果业合作社', unitPrice: 18.20, status: 'STOCKED', batchNo: 'BX-P1-03', producedAt: U.fmtDate(U.daysAgo(4)), expiresAt: U.fmtDate(U.daysAfter(20)), remark: '礼盒加单', createdAt: U.daysAgo(5), stockedAt: U.daysAgo(5) },
    { id: nid('purchases'), purchaseNo: `CG${U.daysAgo(1)}M8X2`, merchantId: 1, productId: 7, quantity: 200, supplierId: 2, supplier: '彭州有机蔬菜基地', unitPrice: 0.80, status: 'PENDING', remark: '周一补货', createdAt: U.daysAgo(1), stockedAt: null }
  );

  /* ---------- 库存流水 ---------- */
  for (const p of st.products) {
    st.stockLogs.push({ id: nid('stockLogs'), merchantId: p.merchantId, productId: p.id, changeQty: p.stock, beforeStock: 0, afterStock: p.stock, bizType: 'MANUAL', bizNo: 'SEED', remark: '初始库存建档', operatorId: null, createdAt: U.daysAgo(60) });
  }
  st.stockLogs.push({ id: nid('stockLogs'), merchantId: 1, productId: 1, changeQty: 100, beforeStock: 100, afterStock: 200, bizType: 'PURCHASE_IN', bizNo: 'CG-SEED-1', remark: '采购入库', operatorId: null, createdAt: U.daysAgo(30) });
  st.stockLogs.push({ id: nid('stockLogs'), merchantId: 1, productId: 12, changeQty: -3, beforeStock: 83, afterStock: 80, bizType: 'DAMAGE', bizNo: 'LOSS-SEED-1', remark: '运输挤压破损', operatorId: null, createdAt: U.daysAgo(2) });

  /* ---------- 冷链温度采样：每商品 30 个历史点（10 分钟间隔 ≈ 近 5 小时），供温度曲线渲染 ---------- */
  const ZONE_BOUNDS = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] };
  const ZONE_CENTER = { COLD: 2.0, FROZEN: -18.0, NORMAL: 18.0, AMBIENT: 22.0 };
  let tempIdx = 0;
  for (const p of st.products.filter((x) => x.coldChainRequired === 1)) {
    tempIdx++;
    const bounds = ZONE_BOUNDS[p.tempZone] || ZONE_BOUNDS.NORMAL;
    const center = ZONE_CENTER[p.tempZone] != null ? ZONE_CENTER[p.tempZone] : (bounds[0] + bounds[1]) / 2;
    const amp = (bounds[1] - bounds[0]) * 0.18; // 波动幅度为温区跨度的 18%，配合钳制确保不出界
    const POINTS = 30;
    for (let k = POINTS; k >= 1; k--) {
      // 确定性正弦波 + 小幅随机抖动，形态接近真实探针曲线
      const wave = Math.sin((POINTS - k) * 0.55 + tempIdx * 1.3) * amp + (Math.random() - 0.5) * amp * 0.6;
      let t = Math.round((center + wave) * 10) / 10;
      t = Math.min(bounds[1], Math.max(bounds[0], t));
      const at = U.fmt(NOW - k * 10 * 60e3);
      st.temperatureRecords.push({
        id: nid('temperatureRecords'), productId: p.id, merchantId: p.merchantId, zone: p.tempZone,
        temp: t, source: 'IOT_MOCK', status: 'OK', recordedAt: at, createdAt: at
      });
    }
  }

  /* ---------- 库存预警 ---------- */
  const daysToExpiry = (p) => Math.max(0, Math.ceil((new Date(p.expiryDate + 'T00:00:00+08:00').getTime() - U.startOfDayOffset(NOW)) / DAY));
  st.stockAlerts.push({
    id: nid('stockAlerts'), productId: 10, alertType: 'LOW_STOCK', alertThreshold: 10, currentStock: 5,
    remark: '库存低于预警阈值', status: 'PENDING', handledBy: null, handledAt: null, createdAt: U.daysAgo(1)
  });
  for (const p of st.products) {
    const dte = daysToExpiry(p);
    if (dte > 0 && dte <= 7) {
      st.stockAlerts.push({
        id: nid('stockAlerts'), productId: p.id, alertType: 'EXPIRING', alertThreshold: p.alertThreshold,
        currentStock: p.stock, remark: `距到期 ${dte} 天`, status: 'PENDING', handledBy: null, handledAt: null,
        createdAt: U.daysAgo(1)
      });
    }
  }

  /* ---------- 历史订单（近 14 天，覆盖各状态） ---------- */
  const histPlan = [
    { d: 12, status: 'COMPLETED', items: [[1, 2], [7, 1]] },
    { d: 10, status: 'COMPLETED', items: [[3, 1], [13, 2]], late: true },
    { d: 8, status: 'COMPLETED', items: [[5, 1]] },
    { d: 6, status: 'COMPLETED', items: [[9, 1], [11, 1]] },
    { d: 4, status: 'COMPLETED', items: [[12, 2], [14, 1]] },
    { d: 2, status: 'COMPLETED', items: [[2, 1], [7, 2]] },
    { d: 3, status: 'PAID', items: [[1, 1], [13, 1]] },
    { d: 1, status: 'PAID', items: [[6, 1]] }
  ];
  let balance = 0;
  const merchant = st.merchants[0];
  for (const plan of histPlan) {
    const created = U.startOfDayOffset(U.daysAgo(plan.d)) + 9 * 3600e3 + Math.floor(rng() * 3600e3);
    const total = U.round2(plan.items.reduce((s, [pid, q]) => s + P(pid).price * q, 0));
    const freight = total >= 49 ? 0 : st.deliveryZones[0].deliveryFee;
    // D5 演示：银卡 95 折会员折扣 + 部分订单叠加满减券（会员中心「已省金额」的数据来源）
    const memberDiscount = U.round2(total * 0.05);
    const couponDiscount = plan.d % 4 === 0 ? 5 : 0;
    const payAmount = U.round2(Math.max(0.01, total + freight - memberDiscount - couponDiscount));
    const orderNo = `F${U.fmt(created).replace(/[-:]/g, '').replace(' ', '')}${U.randCode(6, rng)}`;
    const orderId = nid('orders');
    const coldChain = plan.items.some(([pid]) => P(pid).coldChainRequired === 1);
    const shipTime = created + 3 * 3600e3;
    const expectedArrival = shipTime + 40 * 60e3;
    const receiveTime = plan.late ? expectedArrival + 5 * 3600e3 : expectedArrival + 25 * 60e3;
    st.orders.push({
      id: orderId, orderNo, userId: DEMO_USER, merchantId: 1, addressId: ADDR.id,
      totalAmount: total, freightAmount: freight, payAmount, status: plan.status,
      orderType: 'NORMAL', expectedDeliveryTime: null,
      deliveryType: coldChain ? 'COLD_CHAIN' : 'NORMAL', deliveryMode: 'STANDARD',
      expectedArrivalTime: U.fmt(expectedArrival), deliveryDistanceKm: 3.5, etaMinutes: 40,
      riderId: 1, riderName: '骑手小鲜',
      receiverName: ADDR.receiver, receiverPhone: ADDR.phone, receiverAddress: `${ADDR.province}${ADDR.city}${ADDR.district}${ADDR.detail}`,
      remark: '', deliveryDate: null, deliverySlot: null,
      couponId: null, couponIds: null, couponDiscount, memberDiscount, pointsDiscount: 0,
      discountAmount: U.round2(memberDiscount + couponDiscount), pointsUsed: 0,
      payTime: U.fmt(created + 20 * 60e3), shipTime: U.fmt(shipTime), receiveTime: plan.status === 'COMPLETED' ? U.fmt(receiveTime) : null,
      createdAt: U.fmt(created), cancelReason: null,
      refundStatus: 'NONE', refundNo: null, refundReason: null, refundAmount: null, partialRefundAmount: null,
      refundTime: null, refundAuditRemark: null, refundApplyTime: null,
      slaStatus: plan.status === 'COMPLETED' ? (plan.late ? 'LATE' : 'ON_TIME') : 'NORMAL',
      delayMinutes: plan.late ? 300 : 0, pickingStarted: 1, updatedAt: U.fmt(shipTime)
    });
    for (const [pid, q] of plan.items) {
      st.orderItems.push({
        id: nid('orderItems'), orderId, productId: pid, productName: P(pid).name,
        productImage: P(pid).mainImage, price: P(pid).price, quantity: q,
        subtotal: U.round2(P(pid).price * q), freshnessLevel: P(pid).freshnessLevel, createdAt: U.fmt(created)
      });
      st.stockLogs.push({ id: nid('stockLogs'), merchantId: 1, productId: pid, changeQty: -q, beforeStock: P(pid).stock + q, afterStock: P(pid).stock, bizType: 'ORDER_RESERVE', bizNo: orderNo, remark: '下单预占', operatorId: DEMO_USER, createdAt: U.fmt(created) });
    }
    st.payments.push({
      id: nid('payments'), payNo: `P${U.fmt(created).replace(/[-:]/g, '').replace(' ', '')}${U.randCode(8, rng)}`,
      orderId, channel: 'MOCK', amount: payAmount, status: 'SUCCESS', mock: 1,
      transactionId: 'MOCK' + U.randCode(16, rng), codeUrl: null,
      createdAt: U.fmt(created), paidAt: U.fmt(created + 20 * 60e3), refundNo: null, refundAmount: null, refundTime: null
    });
    if (plan.status === 'COMPLETED') {
      // 物流轨迹
      const traceBase = [
        ['拣货中', '门店开始分拣拣货', merchant.address, 3.5],
        ['已打包', '商品已完成分拣打包', merchant.address, 3.2],
        ['已发货', '商品已从门店发出', merchant.address, 2.8],
        ['运输中', '冷链运输中，车厢温度正常', '成都中转站', 2.8],
        ['已签收', '用户已签收，感谢您的信任', ADDR.detail, 4.0]
      ];
      let tOff = 0;
      for (const [node, desc, loc, temp] of traceBase) {
        tOff += 45 * 60e3;
        st.traces.push({
          id: nid('traces'), orderId, node, description: desc, location: loc,
          coldTemp: coldChain ? temp : null, traceTime: U.fmt(shipTime + tOff)
        });
      }
      // 结算
      const commission = U.round2(payAmount * 0.05);
      const net = U.round2(payAmount - commission);
      balance = U.round2(balance + net);
      merchant.fund.balance = balance;
      merchant.fund.totalSettled = U.round2(merchant.fund.totalSettled + payAmount);
      merchant.fund.totalCommission = U.round2(merchant.fund.totalCommission + commission);
      st.settlements.push({
        id: nid('settlements'), merchantId: 1, orderNo, type: 'SETTLE', refundNo: '',
        amount: net, commission, balanceAfter: balance,
        remark: `订单确认收货结算（实付 ¥${payAmount.toFixed(2)}，佣金 5%）`, createdAt: U.fmt(receiveTime)
      });
    }
  }

  /* ---------- 四个标志性演示订单 ---------- */
  // 1) 已发货冷链单（超时 → SLA 告警）
  {
    const created = NOW - 4 * 3600e3;
    const total = 69.90;
    const orderNo = 'FDEMO0001SHIP';
    const orderId = nid('orders');
    const shipTime = NOW - 3 * 3600e3;
    const expectedArrival = NOW - 2 * 3600e3 - 15 * 60e3;
    st.orders.push({
      id: orderId, orderNo, userId: DEMO_USER, merchantId: 1, addressId: ADDR.id,
      totalAmount: total, freightAmount: 0, payAmount: total, status: 'SHIPPED', orderType: 'NORMAL',
      expectedDeliveryTime: null, deliveryType: 'COLD_CHAIN', deliveryMode: 'STANDARD',
      expectedArrivalTime: U.fmt(expectedArrival), deliveryDistanceKm: 3.5, etaMinutes: 40,
      riderId: 1, riderName: '骑手小鲜', receiverName: ADDR.receiver, receiverPhone: ADDR.phone,
      receiverAddress: `${ADDR.province}${ADDR.city}${ADDR.district}${ADDR.detail}`, remark: '放快递柜',
      deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null, couponDiscount: 0,
      memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0,
      payTime: U.fmt(created + 15 * 60e3), shipTime: U.fmt(shipTime), receiveTime: null,
      createdAt: U.fmt(created), cancelReason: null, refundStatus: 'NONE', refundNo: null,
      refundReason: null, refundAmount: null, partialRefundAmount: null, refundTime: null,
      refundAuditRemark: null, refundApplyTime: null, slaStatus: 'AT_RISK', delayMinutes: 135,
      pickingStarted: 1, updatedAt: U.fmt(shipTime)
    });
    st.orderItems.push({ id: nid('orderItems'), orderId, productId: 3, productName: P(3).name, productImage: P(3).mainImage, price: 69.90, quantity: 1, subtotal: 69.90, freshnessLevel: 'FRESH', createdAt: U.fmt(created) });
    st.payments.push({ id: nid('payments'), payNo: 'PDEMO0001SHIP', orderId, channel: 'WECHAT', amount: total, status: 'SUCCESS', mock: 1, transactionId: 'MOCK' + U.randCode(16, rng), codeUrl: null, createdAt: U.fmt(created), paidAt: U.fmt(created + 15 * 60e3), refundNo: null, refundAmount: null, refundTime: null });
    st.notifications.push({ id: nid('notifications'), userId: DEMO_USER, type: 'ORDER', title: '订单已发货', content: `您的订单 ${orderNo} 已发货，冷链运输中，预计 40 分钟送达`, readFlag: 0, link: `/orders?orderNo=${orderNo}`, bizNo: `SHIP:${orderNo}`, createdAt: U.fmt(shipTime) });
    st.slaAlerts.push({ id: nid('slaAlerts'), orderId, orderNo, merchantId: 1, expectedArrivalTime: U.fmt(expectedArrival), overdueMinutes: 135, status: 'PENDING', createdAt: NOW - 2 * 3600e3, handledAt: null });
    st.notifications.push({ id: nid('notifications'), userId: SHOP, type: 'SLA_ALERT', title: '订单履约超时提醒', content: `订单 ${orderNo} 已超预计送达 135 分钟，请及时跟进配送`, readFlag: 0, link: `/merchant/orders?orderNo=${orderNo}`, bizNo: `SLA_ALERT:${orderId}`, createdAt: NOW - 2 * 3600e3 });
    // 物流轨迹（拣货 → 打包 → 发货 → 运输中）
    const demoTrace = [
      ['拣货中', '门店开始分拣拣货', merchant.address, 3.5, created + 16 * 60e3],
      ['已打包', '冷链商品已完成分拣打包', merchant.address, 3.2, created + 22 * 60e3],
      ['已发货', '商品已从门店发出', merchant.address, 2.8, shipTime],
      ['运输中', '冷链运输中，车厢温度正常', '成都中转站', 2.8, shipTime + 20 * 60e3]
    ];
    for (const [node, desc, loc, temp, t] of demoTrace) {
      st.traces.push({ id: nid('traces'), orderId, node, description: desc, location: loc, coldTemp: temp, traceTime: U.fmt(t) });
    }
  }
  // 2) 待支付单
  {
    const created = NOW - 10 * 60e3;
    const orderId = nid('orders');
    st.orders.push({
      id: orderId, orderNo: 'FDEMO0002CREA', userId: DEMO_USER, merchantId: 1, addressId: ADDR.id,
      totalAmount: 39.90, freightAmount: 0, payAmount: 39.90, status: 'CREATED', orderType: 'NORMAL',
      expectedDeliveryTime: null, deliveryType: 'NORMAL', deliveryMode: 'HALF_HOUR',
      expectedArrivalTime: U.fmt(created + 30 * 60e3), deliveryDistanceKm: 3.5, etaMinutes: 30,
      riderId: 1, riderName: '骑手小鲜', receiverName: ADDR.receiver, receiverPhone: ADDR.phone,
      receiverAddress: `${ADDR.province}${ADDR.city}${ADDR.district}${ADDR.detail}`, remark: '',
      deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null, couponDiscount: 0,
      memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0, payTime: null,
      shipTime: null, receiveTime: null, createdAt: U.fmt(created), cancelReason: null,
      refundStatus: 'NONE', refundNo: null, refundReason: null, refundAmount: null, partialRefundAmount: null,
      refundTime: null, refundAuditRemark: null, refundApplyTime: null, slaStatus: 'NORMAL',
      delayMinutes: 0, pickingStarted: 0, updatedAt: U.fmt(created)
    });
    st.orderItems.push({ id: nid('orderItems'), orderId, productId: 1, productName: P(1).name, productImage: P(1).mainImage, price: 39.90, quantity: 1, subtotal: 39.90, freshnessLevel: 'FRESH', createdAt: U.fmt(created) });
    st.stockLogs.push({ id: nid('stockLogs'), merchantId: 1, productId: 1, changeQty: -1, beforeStock: P(1).stock + 1, afterStock: P(1).stock, bizType: 'ORDER_RESERVE', bizNo: 'FDEMO0002CREA', remark: '下单预占', operatorId: DEMO_USER, createdAt: U.fmt(created) });
  }
  // 3) 已全额退款单
  {
    const created = U.daysAgo(5) + 10 * 3600e3;
    const total = U.round2(P(7).price * 2 + P(1).price);
    const orderId = nid('orders');
    st.orders.push({
      id: orderId, orderNo: 'FDEMO0003REFD', userId: DEMO_USER, merchantId: 1, addressId: ADDR.id,
      totalAmount: total, freightAmount: 0, payAmount: total, status: 'CANCELLED', orderType: 'NORMAL',
      expectedDeliveryTime: null, deliveryType: 'NORMAL', deliveryMode: 'STANDARD',
      expectedArrivalTime: U.fmt(created + 4 * 3600e3), deliveryDistanceKm: 3.5, etaMinutes: 40,
      riderId: null, riderName: null, receiverName: ADDR.receiver, receiverPhone: ADDR.phone,
      receiverAddress: `${ADDR.province}${ADDR.city}${ADDR.district}${ADDR.detail}`, remark: '',
      deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null, couponDiscount: 0,
      memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0,
      payTime: U.fmt(created + 20 * 60e3), shipTime: null, receiveTime: null, createdAt: U.fmt(created),
      cancelReason: '用户申请全额退款', refundStatus: 'REFUNDED', refundNo: 'RDEMO0001',
      refundReason: '商品不新鲜', refundAmount: total, partialRefundAmount: null,
      refundTime: U.fmt(U.daysAgo(4)), refundAuditRemark: '同意退款', refundApplyTime: U.fmt(U.daysAgo(5)),
      slaStatus: 'NORMAL', delayMinutes: 0, pickingStarted: 0, updatedAt: U.fmt(U.daysAgo(4))
    });
    st.orderItems.push({ id: nid('orderItems'), orderId, productId: 7, productName: P(7).name, productImage: P(7).mainImage, price: 35.80, quantity: 2, subtotal: 71.60, freshnessLevel: 'FRESH', createdAt: U.fmt(created) });
    st.orderItems.push({ id: nid('orderItems'), orderId, productId: 1, productName: P(1).name, productImage: P(1).mainImage, price: 39.90, quantity: 1, subtotal: 39.90, freshnessLevel: 'FRESH', createdAt: U.fmt(created) });
    st.payments.push({ id: nid('payments'), payNo: 'PDEMO0001', orderId, channel: 'MOCK', amount: total, status: 'REFUNDED', mock: 1, transactionId: 'MOCK' + U.randCode(16, rng), codeUrl: null, createdAt: U.fmt(created), paidAt: U.fmt(created + 20 * 60e3), refundNo: 'RDEMO0001', refundAmount: total, refundTime: U.fmt(U.daysAgo(4)) });
    st.refunds.push({ id: nid('refunds'), refundNo: 'RDEMO0001', orderId, orderNo: 'FDEMO0003REFD', userId: DEMO_USER, merchantId: 1, kind: 'FULL', amount: total, reason: '商品不新鲜', status: 'REFUNDED', auditRemark: '同意退款', applyTime: U.fmt(U.daysAgo(5)), auditTime: U.fmt(U.daysAgo(4)), refundTime: U.fmt(U.daysAgo(4)), createdAt: U.fmt(U.daysAgo(5)) });
  }
  // 4) 已支付 + 部分退款审核中
  {
    const created = U.daysAgo(3) + 11 * 3600e3;
    const total = U.round2(P(12).price * 3);
    const orderId = nid('orders');
    st.orders.push({
      id: orderId, orderNo: 'FDEMO0004RFAP', userId: DEMO_USER, merchantId: 1, addressId: ADDR.id,
      totalAmount: total, freightAmount: 0, payAmount: total, status: 'PAID', orderType: 'NORMAL',
      expectedDeliveryTime: null, deliveryType: 'NORMAL', deliveryMode: 'STANDARD',
      expectedArrivalTime: U.fmt(created + 5 * 3600e3), deliveryDistanceKm: 3.5, etaMinutes: 40,
      riderId: null, riderName: null, receiverName: ADDR.receiver, receiverPhone: ADDR.phone,
      receiverAddress: `${ADDR.province}${ADDR.city}${ADDR.district}${ADDR.detail}`, remark: '',
      deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null, couponDiscount: 0,
      memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0,
      payTime: U.fmt(created + 10 * 60e3), shipTime: null, receiveTime: null, createdAt: U.fmt(created),
      cancelReason: null, refundStatus: 'APPLIED', refundNo: 'RDEMO0002', refundReason: '菠菜发黄',
      refundAmount: 9.90, partialRefundAmount: null, refundTime: null, refundAuditRemark: null,
      refundApplyTime: U.fmt(U.daysAgo(2)), slaStatus: 'NORMAL', delayMinutes: 0, pickingStarted: 0,
      updatedAt: U.fmt(U.daysAgo(2))
    });
    st.orderItems.push({ id: nid('orderItems'), orderId, productId: 12, productName: P(12).name, productImage: P(12).mainImage, price: 9.90, quantity: 3, subtotal: 29.70, freshnessLevel: 'FRESH', createdAt: U.fmt(created) });
    st.payments.push({ id: nid('payments'), payNo: 'PDEMO0002', orderId, channel: 'MOCK', amount: total, status: 'SUCCESS', mock: 1, transactionId: 'MOCK' + U.randCode(16, rng), codeUrl: null, createdAt: U.fmt(created), paidAt: U.fmt(created + 10 * 60e3), refundNo: null, refundAmount: null, refundTime: null });
    st.refunds.push({ id: nid('refunds'), refundNo: 'RDEMO0002', orderId, orderNo: 'FDEMO0004RFAP', userId: DEMO_USER, merchantId: 1, kind: 'PARTIAL', amount: 9.90, reason: '菠菜发黄', status: 'APPLIED', auditRemark: null, applyTime: U.fmt(U.daysAgo(2)), auditTime: null, refundTime: null, createdAt: U.fmt(U.daysAgo(2)) });
    st.refundItems.push({ id: nid('refundItems'), refundId: st.refunds[st.refunds.length - 1].id, orderItemId: st.orderItems[st.orderItems.length - 1].id, productId: 12, productName: P(12).name, price: 9.90, quantity: 1, amount: 9.90 });
    st.invoices.push({
      id: nid('invoices'), invoiceNo: null, orderId, orderNo: 'FDEMO0004RFAP', userId: DEMO_USER,
      merchantId: 1, type: 'COMPANY', title: '成都鲜达餐饮有限公司', taxNo: '91510100MA6XXXXXX',
      content: '生鲜商品', amount: total, status: 'APPLIED', remark: '', applyTime: U.fmt(U.daysAgo(2)),
      issueTime: null, cancelTime: null, createdAt: U.fmt(U.daysAgo(2))
    });
  }

  /* ---------- 评价（6 条） ---------- */
  const reviewDefs = [
    [1, 5, '苹果很脆甜，礼盒包装也上档次，送人很有面子', 0, null, 11, null],
    [1, 4, '个头均匀，物流稍慢但新鲜度不错', 0, ['/products/apple.jpg'], 9, null],
    [3, 5, '丹东99草莓果然名不虚传，孩子很喜欢', 0, null, 7, '感谢支持，会持续把控品质！'],
    [9, 5, '白虾个头大，解冻后几乎没有冰衣，好评', 0, null, 5, null],
    [7, 4, '土鸡蛋蛋黄很黄，快递无破损', 0, null, 3, null],
    [2, 5, '榴莲干包黄肉，甜度够，开箱就能吃', 1, null, 1, null]
  ];
  for (const [productId, rating, content, anonymous, images, daysAgo_, reply] of reviewDefs) {
    const item = st.orderItems.find((it) => it.productId === productId);
    st.reviews.push({
      id: nid('reviews'), orderItemId: item ? item.id : null, productId, userId: DEMO_USER,
      rating, content, images: images || [], anonymous, reply,
      createdAt: U.fmt(U.daysAgo(daysAgo_))
    });
  }

  /* ---------- 购物车 / 行为埋点 ---------- */
  st.cartItems.push(
    { id: nid('cartItems'), userId: DEMO_USER, productId: 1, quantity: 1, checked: 1, createdAt: U.daysAgo(1), updatedAt: U.daysAgo(1) },
    { id: nid('cartItems'), userId: DEMO_USER, productId: 3, quantity: 1, checked: 1, createdAt: U.daysAgo(1), updatedAt: U.daysAgo(1) }
  );
  const behaviorProducts = [1, 3, 4, 7, 9, 13, 14];
  behaviorProducts.forEach((pid, i) => {
    st.behaviors.push({ id: nid('behaviors'), userId: DEMO_USER, productId: pid, type: 'VIEW', source: 'home', createdAt: U.fmt(U.daysAgo(i % 7)) });
  });
  st.behaviors.push({ id: nid('behaviors'), userId: DEMO_USER, productId: 3, type: 'CART', source: 'detail', createdAt: U.fmt(U.daysAgo(1)) });
  st.behaviors.push({ id: nid('behaviors'), userId: DEMO_USER, productId: 7, type: 'CART', source: 'detail', createdAt: U.fmt(U.daysAgo(1)) });

  /* 推荐归因演示链路：为已支付订单补「曝光 → 点击」，点击先于支付 30 分钟，
     使管理端推荐看板具备可核对的曝光/点击/成交/GMV 归因数据（口径见 /api/admin/stats/recommend-funnel） */
  {
    const sources = ['rec:home', 'rec:detail', 'rec:cart'];
    let n = 0;
    let oi = 0;
    for (const o of st.orders.filter((x) => x.userId === DEMO_USER && x.payTime)) {
      oi++;
      // 只让约 2/3 的订单可归因，保留自然流量成交，避免推荐 GMV 占比恒为 100%
      if (oi % 3 === 0) continue;
      const payMs = new Date(o.payTime.replace(' ', 'T') + '+08:00').getTime();
      for (const it of st.orderItems.filter((i) => i.orderId === o.id)) {
        const source = sources[n++ % sources.length];
        for (let k = 0; k < 6; k++) {
          st.behaviors.push({
            id: nid('behaviors'), userId: DEMO_USER, productId: it.productId, type: 'EXPOSE', source,
            createdAt: U.fmt(new Date(payMs - (120 + k * 10) * 60e3))
          });
        }
        st.behaviors.push({
          id: nid('behaviors'), userId: DEMO_USER, productId: it.productId, type: 'CLICK', source,
          createdAt: U.fmt(new Date(payMs - 30 * 60e3))
        });
      }
    }
  }

  /* ---------- 通知 / 积分流水 / 提现 ---------- */
  st.notifications.push({ id: nid('notifications'), userId: DEMO_USER, type: 'COUPON', title: '优惠券到账', content: '新人专享 满30减10 已放入您的卡包', readFlag: 1, link: '/profile', bizNo: 'COUPON:1', createdAt: U.fmt(U.daysAgo(20)) });
  st.pointsLogs.push({ id: nid('pointsLogs'), userId: DEMO_USER, type: 'EARN', points: 200, bizNo: 'DEMO_POINTS_3', remark: '演示数据：新人积分发放', expireAt: U.fmt(U.daysAfter(365)), createdAt: U.fmt(U.daysAgo(30)) });
  st.withdrawals.push({
    id: nid('withdrawals'), withdrawalNo: `W${U.fmt(U.daysAgo(1)).replace(/[-:]/g, '').replace(' ', '')}${U.randCode(8, rng)}`,
    merchantId: 1, amount: 500.00, status: 'APPLIED', remark: '对公账户 6222****8888', auditRemark: null,
    applyTime: U.fmt(U.daysAgo(1)), auditTime: null, createdAt: U.fmt(U.daysAgo(1))
  });
  // 提现冻结：余额 -500，冻结 +500
  merchant.fund.balance = U.round2(merchant.fund.balance - 500);
  merchant.fund.frozenBalance = U.round2(merchant.fund.frozenBalance + 500);

  /* ---------- 销量日报（60 天，供趋势/预测/补货/定价使用） ---------- */
  for (const p of st.products) {
    const base = Math.max(1, Math.round(p.sales / 45));
    for (let i = 59; i >= 0; i--) {
      const dayMs = U.startOfDayOffset(U.daysAgo(i));
      const wd = U.shift8(dayMs).getUTCDay();
      const weekend = wd === 0 || wd === 6 ? 1.25 : 1;
      const trend = 1 + 0.003 * (59 - i);
      const jitter = 0.7 + 0.6 * rng();
      const qty = Math.max(0, Math.round(base * trend * weekend * jitter));
      st.salesDaily.push({
        id: nid('salesDaily'), productId: p.id, merchantId: p.merchantId, statDate: U.fmtDate(dayMs),
        qty, amount: U.round2(qty * p.price)
      });
    }
  }

  return st;
}

module.exports = { buildSeed };
