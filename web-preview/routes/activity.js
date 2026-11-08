'use strict';
/** 营销活动：秒杀 / 产地预售 */
const db = require('../lib/store');
const U = require('../lib/util');
const DL = require('../lib/delivery');
const TS = require('../lib/traffic-source');
const D = require('../lib/domain');
const RC = require('../lib/rider-capacity');
const ST = require('../lib/solar-term');
const { biz } = require('../lib/core');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const compact = (d = Date.now()) => U.fmt(d).replace(/[-:]/g, '').replace(' ', '');

function activityWindow(startTime, endTime) {
  const now = Date.now();
  const s = parseTime(startTime);
  const e = parseTime(endTime);
  if (now < s) return { activityStatus: 'UPCOMING', statusText: '即将开始', remainSeconds: Math.floor((s - now) / 1000) };
  if (now >= e) return { activityStatus: 'ENDED', statusText: '已结束', remainSeconds: 0 };
  return { activityStatus: 'ONGOING', statusText: '进行中', remainSeconds: Math.floor((e - now) / 1000) };
}

function seckillVO(sk, user) {
  const p = D.P(sk.productId);
  const w = activityWindow(sk.startTime, sk.endTime);
  return {
    id: sk.id, title: sk.title, productId: sk.productId,
    productName: p ? p.name : '', productSubtitle: p ? p.subtitle : '',
    productImage: p ? p.mainImage : '', originalPrice: p ? p.originalPrice : null,
    seckillPrice: sk.seckillPrice, soldCount: sk.soldCount, seckillStock: sk.seckillStock,
    progressPercent: sk.seckillStock > 0 ? Math.round((sk.soldCount / sk.seckillStock) * 100) : 0,
    limitPerUser: sk.limitPerUser, startTime: sk.startTime, endTime: sk.endTime,
    ...w, freshnessLevel: p ? p.freshnessLevel : null, coldChainRequired: p ? p.coldChainRequired : 0,
    source: sk.source || null,
    myKilledCount: user ? db.state.seckillOrders.filter((s) => s.activityId === sk.id && s.userId === user.id).length : 0
  };
}

function presaleVO(ps, user) {
  const p = D.P(ps.productId);
  const w = activityWindow(ps.startTime, ps.endTime);
  return {
    id: ps.id, title: ps.title, productId: ps.productId,
    productName: p ? p.name : '', productSubtitle: p ? p.subtitle : '',
    productImage: p ? p.mainImage : '', originalPrice: p ? p.originalPrice : null,
    presalePrice: ps.presalePrice, soldCount: ps.soldCount, presaleStock: ps.presaleStock,
    progressPercent: ps.presaleStock > 0 ? Math.round((ps.soldCount / ps.presaleStock) * 100) : 0,
    limitPerUser: ps.limitPerUser, startTime: ps.startTime, endTime: ps.endTime,
    deliveryTime: ps.deliveryTime, ...w,
    freshnessLevel: p ? p.freshnessLevel : null, coldChainRequired: p ? p.coldChainRequired : 0,
    myReservedCount: user ? db.state.presaleOrders.filter((s) => s.activityId === ps.id && s.userId === user.id).length : 0
  };
}

/** 活动下单（秒杀/预售共用）：固定活动价，不叠加会员折扣与优惠券 */
function createActivityOrder(ctx, u, activity, product, price, orderType, expectedDeliveryTime, remark) {
  const addressId = Number(ctx.q('addressId'));
  const addr = addressId
    ? db.state.addresses.find((a) => a.id === addressId && a.userId === u.id)
    : db.state.addresses.find((a) => a.userId === u.id && a.isDefault === 1);
  if (!addr) throw biz('暂无收货地址，请先在个人中心添加');

  // 与订单主链路同一套判定：城市 + 区县对照配送区域表，不采信地址上的 inColdZone
  if (product.coldChainRequired === 1 && !DL.evaluate(addr.city, addr.district).covered) {
    throw biz('收货地址不在冷链配送区域，请更换支持冷链的地址');
  }
  if (product.stock < 1) throw biz('商品库存不足');

  // 以下三道门主链有、活动单曾整体漏掉（同一失效模式只修了一半）：
  // ① 冷链温控前置拦截——付款后才发现门店发不了货，等于把拦截成本转嫁给用户；
  const coldIssue = D.coldChainIssue([product.id]);
  if (coldIssue) {
    throw biz(`冷链温控异常：「${coldIssue.productName}」当前 ${coldIssue.temp}℃，合规区间 ${coldIssue.zoneMin}~${coldIssue.zoneMax}℃，门店复检中；请稍后重试`);
  }
  const merchant = db.state.merchants.find((m) => m.id === product.merchantId);
  // ② 地理围栏——超出商家配送半径的地址不该能占活动名额；
  if (merchant && merchant.latitude != null && addr.latitude != null && merchant.deliveryRadiusKm) {
    const far = U.distanceKm(merchant.latitude, merchant.longitude, addr.latitude, addr.longitude);
    if (far > merchant.deliveryRadiusKm) throw biz('收货地址超出商家配送范围，请更换地址');
  }
  // ③ 配送区域本身——活动单只豁免起送价，城市不在任何区域必须拒绝（否则外地地址可零运费抢本地场次）
  const zone = D.zoneFor(addr.city, price, true);
  if (!zone) throw biz('当前收货地址不在配送范围内，请更换地址后再下单');
  const freight = D.freightFor(zone, price);
  const payAmount = U.round2(price + freight);
  const now = Date.now();

  // 库存预占挪到全部门控之后：原先先扣库存再算运费，被地址/半径拒掉的单会把库存悄悄吃掉不回补
  D.pushStockLog(product, -1, 'ORDER_RESERVE', null, `${orderType === 'SECKILL' ? '秒杀' : '预售'}下单预占`, u.id);

  const dist = merchant && merchant.latitude != null && addr.latitude != null
    ? U.distanceKm(merchant.latitude, merchant.longitude, addr.latitude, addr.longitude) : 3.5;
  const halfHour = orderType === 'SECKILL' && merchant && merchant.halfHourEnabled === 1 && zone && zone.halfHourSupported === 1
    && U.fmtClock(now) >= (merchant.businessStart || '08:00') && U.fmtClock(now) <= (merchant.businessEnd || '22:00');
  const etaMinutes = halfHour ? 30 : Math.min(90, Math.max(20, Math.round(dist / 20 * 60) + 15));

  const orderNo = `F${compact(now)}${U.randCode(6)}`;
  const orderId = db.nextId('orders');
  db.state.orders.push({
    id: orderId, orderNo, userId: u.id, merchantId: product.merchantId, addressId: addr.id,
    totalAmount: price, freightAmount: freight, payAmount, status: 'CREATED', orderType,
    expectedDeliveryTime, deliveryType: product.coldChainRequired === 1 ? 'COLD_CHAIN' : 'NORMAL',
    deliveryMode: halfHour ? 'HALF_HOUR' : 'STANDARD',
    expectedArrivalTime: U.fmt(now + etaMinutes * 60e3), deliveryDistanceKm: U.round2(dist), etaMinutes,
    riderId: null, riderName: null, receiverName: addr.receiver, receiverPhone: addr.phone,
    receiverAddress: `${addr.province}${addr.city}${addr.district}${addr.detail}`, remark,
    // 秒杀/预售共用这条建单：渠道标记同样从请求头收，一处覆盖两条流
    trafficSource: TS.fromCtx(ctx),
    deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null,
    couponDiscount: 0, memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0,
    payTime: null, shipTime: null, receiveTime: null, createdAt: U.fmt(now), cancelReason: null,
    refundStatus: 'NONE', refundNo: null, refundReason: null, refundAmount: null, partialRefundAmount: null,
    refundTime: null, refundAuditRemark: null, refundApplyTime: null,
    slaStatus: 'NORMAL', delayMinutes: 0, pickingStarted: 0, updatedAt: U.fmt(now)
  });
  db.state.orderItems.push({
    id: db.nextId('orderItems'), orderId, productId: product.id, productName: product.name,
    productImage: product.mainImage, price, quantity: 1, subtotal: price,
    freshnessLevel: product.freshnessLevel, createdAt: U.fmt(now)
  });
  const actOrder = db.state.orders.find((o) => o.id === orderId);
  RC.attach(actOrder, addr.latitude, addr.longitude);
  db.save();
  return D.orderVO(actOrder);
}

module.exports = function register(app) {
  /* ---------- 秒杀 ---------- */
  app.get('/api/seckills', (ctx) => {
    const user = ctx.user;
    // status===1 与 Java 的 SeckillServiceImpl#listActivities 同口径：商家在「我的活动」里
    // 停用（软删）的场次不能再出现在前台。此前镜像漏了这道过滤，演示站会多出 Java 上没有的场次。
    const list = db.state.seckills.filter((sk) => sk.status === 1)
      .sort((a, b) => (a.startTime < b.startTime ? 1 : -1));
    ctx.ok(list.map((sk) => seckillVO(sk, user)));
  });

  // 必须注册在 '/api/seckills/:id' 之前：本仓库路由器按声明顺序匹配，
  // 否则 'solar-term' 会被当 :id 吃掉（Number('solar-term')=NaN → 查无此行）。
  // 形态与 Java 的 SolarTermSeckillVO 逐字段一致。
  app.get('/api/seckills/solar-term', (ctx) => {
    const t = ST.currentTerm(Date.now());
    const items = db.state.seckills
      .filter((sk) => sk.status === 1 && (sk.source || null) === 'solar-term')
      .sort((a, b) => (a.startTime < b.startTime ? 1 : -1))
      .map((sk) => seckillVO(sk, ctx.user))
      .filter((x) => x.activityStatus !== 'ENDED');
    ctx.ok({
      termName: t.name, season: t.season, seasonLabel: t.seasonLabel,
      theme: t.theme, tip: t.tip, nextTermName: t.nextName,
      displayName: `${t.name} · ${t.theme}`,
      items, matchedCount: items.length
    });
  });

  app.get('/api/seckills/:id', (ctx) => {
    const sk = db.state.seckills.find((x) => x.id === Number(ctx.params.id));
    if (!sk || sk.status !== 1) throw biz('秒杀活动不存在或已停用');
    ctx.ok(seckillVO(sk, ctx.user));
  });

  app.post('/api/seckills/:id/kill', (ctx) => {
    const u = ctx.requireUser();
    const sk = db.state.seckills.find((x) => x.id === Number(ctx.params.id));
    if (!sk || sk.status !== 1) throw biz('秒杀活动不存在');
    const w = activityWindow(sk.startTime, sk.endTime);
    if (w.activityStatus !== 'ONGOING') throw biz('活动未在进行中');
    const product = D.P(sk.productId);
    if (!product || product.status !== 1) throw biz('商品已下架');
    const mine = db.state.seckillOrders.filter((s) => s.activityId === sk.id && s.userId === u.id).length;
    if (mine >= sk.limitPerUser) throw biz(`每人限购 ${sk.limitPerUser} 件，请勿重复抢购`);
    if (sk.soldCount >= sk.seckillStock) throw biz('活动商品已抢光，下次请赶早');
    // 注意：soldCount 自增必须在下单成功之后。若提前自增而 createActivityOrder 抛错
    // （无地址/冷链不达/库存不足），名额会被凭空消耗且无法恢复。
    const order = createActivityOrder(ctx, u, sk, product, sk.seckillPrice, 'SECKILL', null, `秒杀活动：${sk.title}`);
    sk.soldCount += 1;
    db.state.seckillOrders.push({ id: db.nextId('seckillOrders'), activityId: sk.id, userId: u.id, orderId: order.id, createdAt: U.fmt(Date.now()) });
    db.save();
    ctx.ok(order);
  });

  /* ---------- 预售 ---------- */
  app.get('/api/presales', (ctx) => {
    const user = ctx.user;
    const list = [...db.state.presales].sort((a, b) => (a.startTime < b.startTime ? 1 : -1));
    ctx.ok(list.map((ps) => presaleVO(ps, user)));
  });

  app.get('/api/presales/:id', (ctx) => {
    const ps = db.state.presales.find((x) => x.id === Number(ctx.params.id));
    if (!ps) throw biz('预售活动不存在');
    ctx.ok(presaleVO(ps, ctx.user));
  });

  app.post('/api/presales/:id/reserve', (ctx) => {
    const u = ctx.requireUser();
    const ps = db.state.presales.find((x) => x.id === Number(ctx.params.id));
    if (!ps || ps.status !== 1) throw biz('预售活动不存在');
    const w = activityWindow(ps.startTime, ps.endTime);
    // 产地预售 = 开售前锁价预约：UPCOMING 阶段也允许预约，只有活动结束才拒绝。
    // 秒杀仍严格限定 ONGOING（见上方 /seckills/:id/kill），两种活动的开售口径不同。
    if (w.activityStatus === 'ENDED') throw biz('活动已结束');
    const product = D.P(ps.productId);
    if (!product || product.status !== 1) throw biz('商品已下架');
    const mine = db.state.presaleOrders.filter((s) => s.activityId === ps.id && s.userId === u.id).length;
    if (mine >= ps.limitPerUser) throw biz(`每人限购 ${ps.limitPerUser} 件，请勿重复预约`);
    if (ps.soldCount >= ps.presaleStock) throw biz('预售名额已约满');
    // soldCount 自增同秒杀：必须等下单成功，避免校验失败时名额凭空消耗
    const deliveryTime = ps.deliveryTime || ps.endTime;
    const order = createActivityOrder(ctx, u, ps, product, ps.presalePrice, 'PRESALE', deliveryTime, `产地预售：${ps.title}`);
    ps.soldCount += 1;
    db.state.presaleOrders.push({ id: db.nextId('presaleOrders'), activityId: ps.id, userId: u.id, orderId: order.id, createdAt: U.fmt(Date.now()) });
    db.save();
    ctx.ok(order);
  });
};
