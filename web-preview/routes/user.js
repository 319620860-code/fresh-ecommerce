'use strict';
/** 用户中心：地址 / 购物车 / 会员 / 通知 / 优惠券 / 评价 / 行为 / 发票 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const AM = require('../lib/amap');
const DL = require('../lib/delivery');
const { biz } = require('../lib/core');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();

/** 领取频控（与 Java CouponServiceImpl 同口径）：用户级 800ms 窗口，只在发券成功后写入 */
const LAST_CLAIM_AT = new Map();

function ledgerTypeText(type) {
  if (type === 'EARN') return '消费得积分';
  if (type === 'USE' || type === 'SPEND') return '积分抵扣';
  if (type === 'REFUND') return '退款退还积分';
  if (type === 'EXPIRE') return '积分过期';
  return '积分变动';
}

/* ===== 会员日 / 复购指标：计算下沉到 lib，与真实后端同口径 ===== */
const MD = require('../lib/member-day');
const R = require('../lib/refund');
const MM = require('../lib/member-metrics');
const RC = require('../lib/recipes');
const BC = require('../lib/barcode');
const CK = require('../lib/cardkey');
const GRN = require('../lib/green');
const IV2 = require('../lib/invite');

/**
 * 收货地址坐标范围校验，与后端 AddressForm 的 @DecimalMin/@DecimalMax 同口径。
 * 越界坐标会让就近派单与配送半径算出荒谬距离，这里直接拒；null/undefined 表示留空，不参与派单。
 */
function checkGeo(body) {
  const out = {};
  for (const key of ['latitude', 'longitude']) {
    const raw = body ? body[key] : undefined;
    if (raw === undefined || raw === null || raw === '') continue;
    const v = Number(raw);
    const limit = key === 'latitude' ? 90 : 180;
    if (!Number.isFinite(v) || v < -limit || v > limit) {
      throw biz((key === 'latitude' ? '纬度' : '经度') + '取值应在 ' + -limit + ' ~ ' + limit);
    }
    out[key] = v;
  }
  return out;
}

/**
 * 用高德结构化行政区校准省/市/区：用户手填「武侯」→ 权威的「武侯区」。
 * 冷链与配送判定吃的是区县字符串，校准后不再依赖别名表兜底；
 * 只在高德确实返回了值且与手填不同才改写，并记 regionSource 供前端标注。
 */
function calibrateRegion(addr, point) {
  if (!point) return false;
  const norm = (v) => String(v || '').replace(/\s/g, '');
  let changed = false;
  for (const key of ['province', 'city', 'district']) {
    const v = point[key];
    if (v && norm(v) !== norm(addr[key])) {
      addr[key] = v;
      changed = true;
    }
  }
  if (changed) addr.regionSource = 'amap';
  return changed;
}

module.exports = function register(app) {
  /* ---------- 收货地址 ---------- */
  /* 冷链覆盖判定（只读）：前端据此显示「是否在冷链配送范围内」，不再让用户自己勾 */
  app.get('/api/addresses/cold-chain', (ctx) => {
    ctx.ok(DL.evaluate(ctx.query.city, ctx.query.district));
  });

  app.get('/api/addresses', (ctx) => {
    const u = ctx.requireUser();
    const list = db.state.addresses.filter((a) => a.userId === u.id)
      .sort((a, b) => (b.isDefault - a.isDefault) || (b.updatedAt - a.updatedAt));
    ctx.ok(list.map((a) => ({ ...a })));
  });

  app.post('/api/addresses', async (ctx) => {
    const u = ctx.requireUser();
    const { receiver, phone, province, city, district, detail, inColdZone, isDefault } = ctx.body;
    if (!receiver) throw biz('请填写收货人');
    if (!phone) throw biz('请填写联系电话');
    if (!detail) throw biz('请填写详细地址');
    const geo = checkGeo(ctx.body);
    // 高德地理编码：既补坐标，也用结构化行政区校准省/市/区（结果带 24h 缓存，重复地址不重复出网）
    const point = await AM.geocode([province, city, district, detail].filter(Boolean).join('').trim());
    if (point && point.latitude != null && (geo.latitude == null || geo.longitude == null)) {
      geo.latitude = point.latitude;
      geo.longitude = point.longitude;
    }
    const first = !db.state.addresses.some((a) => a.userId === u.id);
    const makeDefault = first || U.toBool(isDefault);
    if (makeDefault) {
      for (const a of db.state.addresses) if (a.userId === u.id) a.isDefault = 0;
    }
    const addr = {
      id: db.nextId('addresses'), userId: u.id, receiver, phone,
      province: province || '', city: city || '', district: district || '', detail,
      isDefault: makeDefault ? 1 : 0,
      latitude: geo.latitude ?? null, longitude: geo.longitude ?? null,
      createdAt: Date.now(), updatedAt: Date.now()
    };
    // 冷链覆盖由系统判定：先按高德校准后的区县判，再落 inColdZone（忽略请求里的自报值）
    calibrateRegion(addr, point);
    addr.inColdZone = DL.evaluate(addr.city, addr.district).covered ? 1 : 0;
    db.state.addresses.push(addr);
    db.save();
    ctx.ok(addr.id);
  });

  app.put('/api/addresses/:id', async (ctx) => {
    const u = ctx.requireUser();
    const a = db.state.addresses.find((x) => x.id === Number(ctx.params.id) && x.userId === u.id);
    if (!a) throw biz('地址不存在');
    const { receiver, phone, province, city, district, detail, inColdZone, isDefault } = ctx.body;
    const geo = checkGeo(ctx.body);
    if (receiver) a.receiver = receiver;
    if (phone) a.phone = phone;
    if (province !== undefined) a.province = province;
    if (city !== undefined) a.city = city;
    if (district !== undefined) a.district = district;
    if (detail) a.detail = detail;
    // 坐标传了才改：不带经纬度的编辑请求不能把已有坐标清空（清空后该地址不再参与就近派单/半径校验）
    if (geo.latitude !== undefined) a.latitude = geo.latitude;
    if (geo.longitude !== undefined) a.longitude = geo.longitude;
    const point = await AM.geocode([a.province, a.city, a.district, a.detail].filter(Boolean).join('').trim());
    if (point && point.latitude != null && (a.latitude == null || a.longitude == null)) {
      a.latitude = point.latitude;
      a.longitude = point.longitude;
    }
    calibrateRegion(a, point);
    // 同上：冷链覆盖跟着校准后的城市/区县走，不接受调用方直接改 inColdZone
    a.inColdZone = DL.evaluate(a.city, a.district).covered ? 1 : 0;
    if (isDefault !== undefined) {
      if (!U.toBool(isDefault) && a.isDefault === 1) {
        const others = db.state.addresses.filter((x) => x.userId === u.id && x.id !== a.id);
        if (!others.length) throw biz('至少需要保留一个默认地址');
      }
      if (U.toBool(isDefault)) {
        for (const x of db.state.addresses) if (x.userId === u.id) x.isDefault = 0;
        a.isDefault = 1;
      } else {
        a.isDefault = 0;
      }
    }
    a.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  app.delete('/api/addresses/:id', (ctx) => {
    const u = ctx.requireUser();
    const idx = db.state.addresses.findIndex((x) => x.id === Number(ctx.params.id) && x.userId === u.id);
    if (idx < 0) throw biz('地址不存在');
    const wasDefault = db.state.addresses[idx].isDefault === 1;
    db.state.addresses.splice(idx, 1);
    if (wasDefault) {
      const rest = db.state.addresses.filter((x) => x.userId === u.id);
      if (rest.length) rest.sort((a, b) => a.updatedAt - b.updatedAt)[0].isDefault = 1;
    }
    db.save();
    ctx.ok(null);
  });

  app.put('/api/addresses/:id/default', (ctx) => {
    const u = ctx.requireUser();
    const a = db.state.addresses.find((x) => x.id === Number(ctx.params.id) && x.userId === u.id);
    if (!a) throw biz('地址不存在');
    for (const x of db.state.addresses) if (x.userId === u.id) x.isDefault = 0;
    a.isDefault = 1;
    a.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  /* ---------- 购物车 ---------- */
  app.get('/api/cart', (ctx) => {
    const u = ctx.requireUser();
    const list = db.state.cartItems.filter((c) => c.userId === u.id)
      .sort((a, b) => b.updatedAt - a.updatedAt)
      .map((c) => D.cartItemVO(c));
    ctx.ok(list);
  });

  app.post('/api/cart', (ctx) => {
    const u = ctx.requireUser();
    const { productId, quantity } = ctx.body;
    const p = D.P(productId);
    if (!p || p.status !== 1) throw biz('商品不存在或已下架');
    if (D.activePresaleOf(p.id)) throw biz('该商品正在预售中，请前往「产地预售」频道预约');
    if (p.stock <= 0) throw biz('商品已售罄');
    if (U.isFractionalNumber(quantity)) throw biz('数量必须为整数');
    const qty = U.toInt(quantity, 1);
    // 与后端同口径：非正数量直接拒绝，而不是静默改成 1（静默纠正会掩盖用户误操作）
    if (qty < 1) throw biz('数量不能小于 1');
    const exist = db.state.cartItems.find((c) => c.userId === u.id && c.productId === p.id);
    if (exist) {
      exist.quantity = Math.min(exist.quantity + qty, p.stock);
      exist.updatedAt = Date.now();
    } else {
      db.state.cartItems.push({
        id: db.nextId('cartItems'), userId: u.id, productId: p.id,
        quantity: Math.min(qty, p.stock), checked: 1, createdAt: Date.now(), updatedAt: Date.now()
      });
    }
    db.save();
    ctx.ok(null);
  });

  app.put('/api/cart/:id', (ctx) => {
    const u = ctx.requireUser();
    const item = db.state.cartItems.find((c) => c.id === Number(ctx.params.id) && c.userId === u.id);
    if (!item) throw biz('购物车条目不存在');
    const p = D.P(item.productId);
    if (ctx.body.quantity !== undefined) {
      if (U.isFractionalNumber(ctx.body.quantity)) throw biz('数量必须为整数');
      const qty = U.toInt(ctx.body.quantity, 0);
      if (qty < 1) throw biz('数量不能小于 1');
      if (p && qty > p.stock) throw biz(`库存不足，仅剩 ${p.stock} 件`);
      item.quantity = qty;
    }
    if (ctx.body.checked !== undefined) item.checked = U.toBool(ctx.body.checked) ? 1 : 0;
    item.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  app.delete('/api/cart/:id', (ctx) => {
    const u = ctx.requireUser();
    const idx = db.state.cartItems.findIndex((c) => c.id === Number(ctx.params.id) && c.userId === u.id);
    if (idx < 0) throw biz('购物车条目不存在');
    db.state.cartItems.splice(idx, 1);
    db.save();
    ctx.ok(null);
  });

  /* ---------- 会员中心 ---------- */
  app.get('/api/member/info', (ctx) => {
    const u = ctx.requireUser();
    // 会员日前后一天按天幂等推送提醒（bizNo 带用户与日期）
    MD.ensureReminder(u.id);
    const levels = [...db.state.memberLevels].sort((a, b) => a.growthMin - b.growthMin);
    const cur = D.memberLevel(u);
    const next = levels.find((l) => l.growthMin > u.growth);
    // D5 已省金额一页清：会员折扣 + 券抵扣聚合（按已支付订单）
    const yearStart = Date.UTC(new Date().getFullYear(), 0, 1) - 8 * 3600e3;
    let totalSaved = 0;
    let savedThisYear = 0;
    for (const o of db.state.orders) {
      if (o.userId !== u.id || !o.payTime) continue;
      const saved = (o.memberDiscount || 0) + (o.couponDiscount || 0);
      if (saved <= 0) continue;
      totalSaved += saved;
      if (parseTime(o.payTime) >= yearStart) savedThisYear += saved;
    }
    ctx.ok({
      userId: u.id, nickname: u.nickname, points: u.points, growth: Math.round(u.growth || 0),
      memberLevelId: cur.id, levelName: cur.name, discountRate: cur.discountRate, pointsRate: cur.pointsRate,
      totalSaved: U.round2(totalSaved), savedThisYear: U.round2(savedThisYear),
      nextLevelName: next ? next.name : null,
      nextDiscountRate: next ? next.discountRate : null,
      nextPointsRate: next ? next.pointsRate : null,
      nextGrowthMin: next ? next.growthMin : null,
      gapToNext: next ? Math.max(0, Math.ceil(next.growthMin - (u.growth || 0))) : null,
      ...MD.dayInfo(),
      myRepurchase: MM.myRepurchase(u.id, 90),
      repurchaseCompare: MM.repurchaseCompare(90)
    });
  });

  /* ---------- 积分流水（按时间倒序分页；镜像内部 USE 统一对外映射为 SPEND） ---------- */
  app.get('/api/member/points/ledger', (ctx) => {
    const u = ctx.requireUser();
    const page = Math.max(1, U.toInt(ctx.q('page', 1), 1));
    const size = Math.min(50, Math.max(1, U.toInt(ctx.q('size', 10), 10)));
    const rows = db.state.pointsLogs
      .filter((l) => l.userId === u.id)
      .sort((a, b) => parseTime(b.createdAt) - parseTime(a.createdAt) || b.id - a.id);
    // 余额锚定当前积分，按时间倒序反推每笔交易后的余额（与 Java 存储的 balance 同口径）
    let bal = u.points || 0;
    const records = rows.map((l) => {
      const row = {
        id: l.id,
        changeType: l.type === 'USE' ? 'SPEND' : l.type,
        changeTypeText: ledgerTypeText(l.type),
        points: l.points,
        balance: bal,
        remark: l.remark,
        expireAt: l.expireAt || null,
        expired: l.expired || 0,
        createdAt: l.createdAt
      };
      bal -= l.points || 0;
      return row;
    });
    const total = records.length;
    const start = (page - 1) * size;
    ctx.ok({ records: records.slice(start, start + size), total, page, size });
  });

  /* ---------- 每日签到（+5 积分，按天幂等；与 Java MemberServiceImpl 对齐） ---------- */
  const CHECKIN_POINTS = 5;
  const checkinBizNo = (uid, d) => `CHECKIN:${uid}:${d}`;
  const dateStr = (d) => U.fmt(d).slice(0, 10);
  const shiftDays = (ms, n) => ms + n * 24 * 3600e3;

  function streakOf(uid, todayStr, checkedToday) {
    let cursor = checkedToday ? Date.parse(todayStr + 'T00:00:00+08:00') : Date.parse(todayStr + 'T00:00:00+08:00') - 24 * 3600e3;
    let streak = 0;
    while (streak < 3650) {
      const biz = checkinBizNo(uid, dateStr(cursor));
      if (!db.state.pointsLogs.some((l) => l.userId === uid && l.bizNo === biz)) break;
      streak += 1;
      cursor = shiftDays(cursor, -1);
    }
    return streak;
  }

  app.get('/api/member/checkin', (ctx) => {
    const u = ctx.requireUser();
    const todayStr = dateStr(Date.now());
    const checkedToday = db.state.pointsLogs.some((l) => l.userId === u.id && l.bizNo === checkinBizNo(u.id, todayStr));
    ctx.ok({ checkedToday, streak: streakOf(u.id, todayStr, checkedToday), points: u.points || 0, todayPoints: CHECKIN_POINTS });
  });

  app.post('/api/member/checkin', (ctx) => {
    const u = ctx.requireUser();
    const todayStr = dateStr(Date.now());
    const bizNo = checkinBizNo(u.id, todayStr);
    if (db.state.pointsLogs.some((l) => l.userId === u.id && l.bizNo === bizNo)) {
      throw biz('今天已经签过到了，明天再来');
    }
    const streak = streakOf(u.id, todayStr, false) + 1;
    u.points = (u.points || 0) + CHECKIN_POINTS;
    db.state.pointsLogs.push({
      id: db.nextId('pointsLogs'), userId: u.id, type: 'EARN', points: CHECKIN_POINTS,
      bizNo, remark: `每日签到（连签 ${streak} 天）`,
      expireAt: U.fmt(U.daysAfter(365)), createdAt: U.fmt(Date.now())
    });
    db.save();
    ctx.ok({ checkedToday: true, awarded: CHECKIN_POINTS, streak, points: u.points });
  });

  /* ---------- 电子会员卡（会员号 + 条码；与 Java memberCard 对齐） ---------- */
  app.get('/api/member/card', (ctx) => {
    const u = ctx.requireUser();
    const cur = D.memberLevel(u);
    const memberNo = BC.makeCode(u.id);
    const since = dateStr(u.createdAt || Date.now());
    const sinceDate = new Date(since + 'T00:00:00+08:00');
    sinceDate.setFullYear(sinceDate.getFullYear() + 1);
    ctx.ok({
      memberNo, barcode: memberNo, levelName: cur.name,
      discountRate: cur.discountRate, pointsRate: cur.pointsRate,
      growth: Math.round(u.growth || 0), points: u.points || 0,
      memberSince: since,
      // 付费会员（卡密激活）显示真实到期；成长值会员沿用注册日起一年口径（与 Java 同）
      validUntil: D.paidActive(u) ? dateStr(parseTime(u.memberExpireAt)) : dateStr(sinceDate.getTime()),
      paidMember: D.paidActive(u),
      memberExpireAt: D.paidActive(u) ? u.memberExpireAt : null,
      status: 'ACTIVE', statusText: '会籍有效'
    });
  });

  /* ---------- 卡密（会员激活码）：兑换与我的兑换记录 ---------- */
  app.post('/api/card-keys/redeem', (ctx) => {
    const u = ctx.requireUser();
    const ip = ctx.req.headers['x-forwarded-for']
      || (ctx.req.socket && ctx.req.socket.remoteAddress) || null;
    ctx.ok(CK.redeem(u.id, ctx.body.code, String(ip || '').split(',')[0].trim() || null));
  });

  app.get('/api/card-keys/records', (ctx) => {
    const u = ctx.requireUser();
    ctx.ok(db.state.cardKeys
      .filter((k) => k.userId === u.id && k.status === 'USED')
      .sort((a, b) => String(b.redeemedAt).localeCompare(String(a.redeemedAt)))
      .slice(0, 50)
      .map((k) => CK.codeVO(k)));
  });

  /* ---------- 菜谱推荐（按订单食材/指定商品匹配；缺料可加购） ---------- */
  app.get('/api/recipes/recommend', (ctx) => {
    const u = ctx.requireUser();
    const orderNo = ctx.q('orderNo');
    const productId = ctx.q('productId');
    const limit = U.toInt(ctx.q('limit', 3), 3);
    ctx.ok(RC.recommend(u, orderNo, productId ? Number(productId) : null, limit));
  });

  /* ---------- 绿色账本（惜食减碳贡献，与 Java GreenService.summary 对齐） ---------- */
  app.get('/api/member/green', (ctx) => {
    const u = ctx.requireUser();
    ctx.ok(GRN.summary(u.id));
  });

  /* ---------- 邀请有礼（与 Java InviteService.my 对齐） ---------- */
  app.get('/api/invite/my', (ctx) => {
    const u = ctx.requireUser();
    ctx.ok(IV2.my(u.id));
  });

  /* ---------- 通知 ---------- */
  app.get('/api/notifications', (ctx) => {    const u = ctx.requireUser();
    let list = db.state.notifications.filter((n) => n.userId === u.id);
    if (ctx.qBool('unreadOnly')) list = list.filter((n) => n.readFlag === 0);
    if (ctx.q('type')) list = list.filter((n) => n.type === ctx.q('type'));
    const limit = Math.min(100, U.toInt(ctx.q('limit', 20), 20));
    list = [...list].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1)).slice(0, limit);
    ctx.ok(list.map(D.notifyVO));
  });

  app.get('/api/notifications/unread-count', (ctx) => {
    const u = ctx.requireUser();
    ctx.ok(db.state.notifications.filter((n) => n.userId === u.id && n.readFlag === 0).length);
  });

  app.put('/api/notifications/:id/read', (ctx) => {
    const u = ctx.requireUser();
    const n = db.state.notifications.find((x) => x.id === Number(ctx.params.id) && x.userId === u.id);
    if (!n) throw biz('通知不存在或无权操作');
    n.readFlag = 1;
    db.save();
    ctx.ok(null);
  });

  app.put('/api/notifications/read-all', (ctx) => {
    const u = ctx.requireUser();
    let count = 0;
    for (const n of db.state.notifications) {
      if (n.userId === u.id && n.readFlag === 0) { n.readFlag = 1; count++; }
    }
    db.save();
    ctx.ok(count);
  });

  /* ---------- 优惠券 ---------- */
  app.get('/api/coupons/claimable', (ctx) => {
    const u = ctx.requireUser();
    const now = Date.now();
    ctx.ok(db.state.couponTemplates
      .filter((t) => t.status === 1)
      .filter((t) => now >= new Date(t.startTime.replace(' ', 'T') + '+08:00').getTime() && now < new Date(t.endTime.replace(' ', 'T') + '+08:00').getTime())
      .map((t) => {
        const claimedByMe = db.state.userCoupons.filter((c) => c.userId === u.id && c.templateId === t.id).length;
        // 会员定向券：requiredLevel > 用户等级 → 锁定展示（引导升级），不可领取
        const requiredLevel = t.memberLevelId || 0;
        const levelLocked = requiredLevel > (D.effectiveLevelId(u) || 1);
        return {
          id: t.id, templateCode: t.templateCode, name: t.name, type: t.type,
          threshold: t.threshold, amount: t.amount, discountRate: t.discountRate, discountCap: t.discountCap,
          perLimit: t.perLimit, totalCount: t.totalCount, claimedCount: t.claimedCount,
          validDays: t.validDays, startTime: t.startTime, endTime: t.endTime,
          scope: t.scope || 'ALL', scopeIds: t.scopeIds || null,
          memberLevelId: requiredLevel, levelLocked, claimedByMe,
          claimableLeft: Math.max(0, Math.min(Math.max(0, (t.perLimit || 1) - claimedByMe), t.totalCount <= 0 ? 999 : Math.max(0, t.totalCount - t.claimedCount)))
        };
      }));
  });

  app.post('/api/coupons/claim', (ctx) => {
    const u = ctx.requireUser();
    const templateId = Number(ctx.body.templateId);
    if (!templateId) throw biz('参数缺失');
    const t = db.state.couponTemplates.find((x) => x.id === templateId);
    if (!t || t.status !== 1) throw biz('优惠券不存在或已下架');
    const now = Date.now();
    if (now < new Date(t.startTime.replace(' ', 'T') + '+08:00').getTime() || now >= new Date(t.endTime.replace(' ', 'T') + '+08:00').getTime()) {
      throw biz('不在优惠券领取时间内');
    }
    if (t.totalCount > 0 && t.claimedCount >= t.totalCount) throw biz('优惠券已被抢光');
    if ((t.memberLevelId || 0) > (D.effectiveLevelId(u) || 1)) {
      const lvl = db.state.memberLevels.find((l) => l.id === t.memberLevelId);
      throw biz(`该券为${lvl ? lvl.name : '会员'}专属，您的会员等级暂不可领取`);
    }
    const mine = db.state.userCoupons.filter((c) => c.userId === u.id && c.templateId === t.id).length;
    if (mine >= t.perLimit) throw biz(`每人限领 ${t.perLimit} 张，您已领取`);
    // 频控：同一用户 800ms 内只能领取一次（放在限领之后，重复点击返回限领语义）；
    // 仅在成功后写窗口，失败请求不占窗口（与 Java 同序）
    const nowMs = Date.now();
    const prevClaim = LAST_CLAIM_AT.get(u.id);
    if (prevClaim && nowMs - prevClaim < 800) {
      throw biz('操作过于频繁，请稍后再试');
    }
    // 新人券风控：仅限首单前领取；同一设备只能领一次（与 Java CouponServiceImpl 对齐）
    const deviceId = String((ctx.body || {}).deviceId || '').trim();
    if (String(t.templateCode || '').startsWith('NEW')) {
      const paid = db.state.orders.some((o) => o.userId === u.id && o.payTime);
      if (paid) throw biz('新人券仅限首单前领取');
      if (deviceId) {
        const newTplIds = db.state.couponTemplates.filter((x) => String(x.templateCode || '').startsWith('NEW')).map((x) => x.id);
        const devClaimed = db.state.userCoupons.some((c) => c.deviceId === deviceId && newTplIds.includes(c.templateId));
        if (devClaimed) throw biz('该设备已领取过新人券');
      }
    }
    t.claimedCount += 1;
    const uc = {
      id: db.nextId('userCoupons'), userId: u.id, templateId: t.id,
      couponCode: `C${t.id}-${u.id}-${Date.now() % 100000}`, status: 'UNUSED',
      claimedAt: U.fmt(now), expireAt: U.fmt(now + (t.validDays || 30) * U.DAY),
      usedAt: null, orderNo: null, deviceId: deviceId || null
    };
    db.state.userCoupons.push(uc);
    LAST_CLAIM_AT.set(u.id, nowMs);
    db.save();
    ctx.ok(null);
  });

  app.get('/api/coupons/my', (ctx) => {
    const u = ctx.requireUser();
    const now = Date.now();
    // 查询时把过期 UNUSED 实时置为 EXPIRED
    for (const c of db.state.userCoupons) {
      if (c.userId === u.id && c.status === 'UNUSED' && new Date(c.expireAt.replace(' ', 'T') + '+08:00').getTime() <= now) {
        c.status = 'EXPIRED';
      }
    }
    let list = db.state.userCoupons.filter((c) => c.userId === u.id);
    if (ctx.q('status')) list = list.filter((c) => c.status === ctx.q('status'));
    list = [...list].sort((a, b) => (a.claimedAt < b.claimedAt ? 1 : -1));
    db.save();
    ctx.ok(list.map(D.userCouponVO));
  });

  /* ---------- 评价 ---------- */
  app.post('/api/reviews', (ctx) => {
    const u = ctx.requireUser();
    const { orderItemId, rating, content, images, anonymous } = ctx.body;
    const item = db.state.orderItems.find((i) => i.id === Number(orderItemId));
    if (!item) throw biz('订单明细不存在');
    const order = db.state.orders.find((o) => o.id === item.orderId);
    if (!order || order.userId !== u.id) throw biz('无权评价该订单商品');
    if (!['DELIVERED', 'COMPLETED'].includes(order.status)) throw biz('确认收货后才能评价');
    if (db.state.reviews.some((r) => r.orderItemId === item.id)) throw biz('该商品已评价，不能重复评价');
    const r = U.toInt(rating, 0);
    if (r < 1 || r > 5) throw biz('评分须为 1-5 星');
    if (!content || !content.trim()) throw biz('请填写评价内容');
    db.state.reviews.push({
      id: db.nextId('reviews'), orderItemId: item.id, productId: item.productId, userId: u.id,
      rating: r, content: content.trim(),
      images: Array.isArray(images) ? images : String(images || '').split(',').filter(Boolean),
      anonymous: U.toBool(anonymous) ? 1 : 0, reply: null, createdAt: U.fmt(Date.now())
    });
    db.save();
    ctx.ok(null);
  });

  app.get('/api/reviews/product/:productId', (ctx) => {
    const productId = Number(ctx.params.productId);
    const list = db.state.reviews.filter((r) => r.productId === productId)
      .sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    const total = list.length;
    const star = (n) => list.filter((r) => r.rating === n).length;
    const avg = total ? U.round2(list.reduce((s, r) => s + r.rating, 0) / total) : 0;
    const good = star(4) + star(5);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    ctx.ok({
      summary: {
        avgRating: avg, totalCount: total, star5: star(5), star4: star(4), star3: star(3),
        star2: star(2), star1: star(1), goodRate: total ? Math.round((good / total) * 100) : 100
      },
      records: page.records.map((r) => {
        const u = db.state.users.find((x) => x.id === r.userId);
        return {
          id: r.id, rating: r.rating, content: r.content, images: r.images,
          anonymous: r.anonymous,
          userNickname: r.anonymous === 1 ? '匿名用户' : U.maskNickname(u?.nickname || '用户'),
          reply: r.reply, createdAt: r.createdAt
        };
      }),
      total
    });
  });

  app.get('/api/reviews/order-item/:orderItemId', (ctx) => {
    const me = ctx.requireUser();
    // 对象级鉴权：明细必须属于当前用户，非本人明细按「未评价」返回 null，
    // 否则按 orderItemId 遍历就能读到别人的评价映射（第十一轮 IDOR 横扫实证）。
    const item = db.state.orderItems.find((i) => i.id === Number(ctx.params.orderItemId));
    const order = item && db.state.orders.find((o) => o.id === item.orderId);
    if (!item || !order || order.userId !== me.id) { ctx.ok(null); return; }
    const r = db.state.reviews.find((x) => x.orderItemId === item.id);
    if (!r) { ctx.ok(null); return; }
    const author = db.state.users.find((x) => x.id === r.userId);
    ctx.ok({
      id: r.id, rating: r.rating, content: r.content, images: r.images, anonymous: r.anonymous,
      userNickname: r.anonymous === 1 ? '匿名用户' : U.maskNickname(author?.nickname || '用户'),
      reply: r.reply, createdAt: r.createdAt
    });
  });

  /* ---------- 行为埋点 ---------- */
  app.post('/api/behaviors', (ctx) => {
    const u = ctx.user;
    if (u) {
      const { productId, type, source } = ctx.body;
      const valid = ['VIEW', 'CLICK', 'CART', 'ORDER', 'EXPOSE'];
      if (D.P(productId) && valid.includes(type)) {
        const fiveMinAgo = Date.now() - 5 * 60e3;
        const dup = db.state.behaviors.some((b) =>
          b.userId === u.id && b.productId === Number(productId) && b.type === type && b.createdAt > U.fmt(fiveMinAgo));
        if (!dup) {
          db.state.behaviors.push({
            id: db.nextId('behaviors'), userId: u.id, productId: Number(productId), type,
            source: source || null, createdAt: U.fmt(Date.now())
          });
          db.save();
        }
      }
    }
    ctx.ok(null);
  });

  /* ---------- 发票 ---------- */
  app.post('/api/invoices', (ctx) => {
    const u = ctx.requireUser();
    const { orderNo, type, title, taxNo, content, email, remark } = ctx.body;
    const order = db.state.orders.find((o) => o.orderNo === orderNo && o.userId === u.id);
    if (!order) throw biz('订单不存在');
    if (!['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(order.status)) throw biz('订单支付后才能申请开票');
    if (!title) throw biz('请填写发票抬头');
    const t = type === 'COMPANY' ? 'COMPANY' : 'PERSONAL';
    if (t === 'COMPANY' && !taxNo) throw biz('企业抬头须填写税号');
    const exist = db.state.invoices.find((i) => i.orderId === order.id && i.status !== 'CANCELLED');
    if (exist) throw biz('该订单已申请开票，不可重复申请');
    // 开票金额按净支付额：实付 - 部分退款 - 赔付（只扣部分退款会按原价开票，T11）
    const amount = R.remainingRefundable(order);
    if (!(amount > 0)) throw biz('该订单已全额退款，无可开票金额');
    const inv = {
      id: db.nextId('invoices'), invoiceNo: null, orderId: order.id, orderNo, userId: u.id,
      merchantId: order.merchantId, type: t, title, taxNo: t === 'COMPANY' ? taxNo : null,
      content: content || '生鲜商品', amount, status: 'APPLIED', remark: remark || null,
      applyTime: U.fmt(Date.now()), issueTime: null, cancelTime: null, createdAt: Date.now()
    };
    db.state.invoices.push(inv);
    // 通知平台管理员：有新发票待开具
    for (const admin of db.state.users.filter((x) => x.role === 'ADMIN')) {
      D.pushNotification(admin.id, 'INVOICE', '新发票待开具',
        `用户「${title}」申请开票 ¥${amount.toFixed(2)}（订单 ${orderNo}），请及时处理`,
        '/admin/finance', `INV_APPLY:${inv.id}`);
    }
    db.save();
    ctx.ok(inv);
  });

  app.get('/api/invoices/my', (ctx) => {
    const u = ctx.requireUser();
    const list = db.state.invoices.filter((i) => i.userId === u.id)
      .sort((a, b) => b.id - a.id).slice(0, 100);
    ctx.ok(list.map((i) => ({ ...i })));
  });

  app.get('/api/invoices/order/:orderNo', (ctx) => {
    const u = ctx.requireUser();
    const inv = db.state.invoices.find((i) => i.orderNo === ctx.params.orderNo && i.userId === u.id && i.status !== 'CANCELLED');
    ctx.ok(inv ? { ...inv } : null);
  });
};
