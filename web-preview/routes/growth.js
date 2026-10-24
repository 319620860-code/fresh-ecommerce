'use strict';
/**
 * 增长与复购（P1）：用户侧补货提醒 / 购物车搭配购 / 推荐归因漏斗
 *
 * 补货提醒：按 SKU 统计同一用户的购买间隔 → 预计耗尽日 → 到期前推站内信
 *   bizNo 前缀 REPLENISH: 保幂等（同一商品同一到期日只推一条）
 * 搭配购：订单项两两共现统计 → 购物车里「常一起买」Top-N
 * 归因漏斗：曝光 → 点击 → 成交（按推荐来源聚合，成交需点击在支付前 7 天内）
 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const biz = (msg) => Object.assign(new Error(msg), { biz: true });

const PAID = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];
const DAY = U.DAY;
/** 无复购历史时的默认消耗周期（天）：生鲜按保鲜难度递减 */
const SHELF_LIFE = { FRESH: 5, COLD: 10, FROZEN: 45 };
/** 到期前多少天开始提醒 */
const ADVANCE_DAYS = 2;

const toMs = (s) => (s ? new Date(String(s).replace(' ', 'T') + '+08:00').getTime() : 0);

function paidOrdersOf(userId) {
  return db.state.orders.filter((o) => o.userId === userId && PAID.includes(o.status) && o.payTime);
}

function itemsOfOrder(orderId) {
  return db.state.orderItems.filter((i) => i.orderId === orderId);
}

function median(nums) {
  if (!nums.length) return 0;
  const s = [...nums].sort((a, b) => a - b);
  const mid = Math.floor(s.length / 2);
  return s.length % 2 ? s[mid] : (s[mid - 1] + s[mid]) / 2;
}

/** 单个商品在该用户身上的购买节奏 */
function cycleOf(purchases) {
  const times = purchases.map((x) => toMs(x.payTime)).filter(Boolean).sort((a, b) => a - b);
  const gaps = [];
  for (let i = 1; i < times.length; i++) {
    const d = (times[i] - times[i - 1]) / DAY;
    if (d > 0.2) gaps.push(d);
  }
  if (gaps.length) {
    return { cycleDays: U.round2(median(gaps)), source: 'HISTORY', buyTimes: times.length };
  }
  const p = D.P(purchases[0].productId);
  return { cycleDays: (p && SHELF_LIFE[p.freshnessLevel]) || 7, source: 'SHELF_LIFE', buyTimes: times.length };
}

function reminderRows(userId) {
  const orders = paidOrdersOf(userId);
  const byProduct = new Map();
  for (const o of orders) {
    for (const it of itemsOfOrder(o.id)) {
      const cur = byProduct.get(it.productId) || { productId: it.productId, purchases: [], totalQty: 0 };
      cur.purchases.push({ payTime: o.payTime, quantity: it.quantity, orderId: o.id });
      cur.totalQty += it.quantity;
      byProduct.set(it.productId, cur);
    }
  }
  const now = Date.now();
  const rows = [];
  for (const { productId, purchases, totalQty } of byProduct.values()) {
    const p = D.P(productId);
    if (!p || p.status !== 1) continue;
    const { cycleDays, source, buyTimes } = cycleOf(purchases);
    const sorted = [...purchases].sort((a, b) => toMs(a.payTime) - toMs(b.payTime));
    const last = sorted[sorted.length - 1];
    const dueMs = toMs(last.payTime) + cycleDays * DAY;
    const daysLeft = Math.ceil((dueMs - now) / DAY);
    if (daysLeft > ADVANCE_DAYS) continue;
    const suggestQty = Math.max(1, Math.round(median(sorted.slice(-3).map((x) => x.quantity)) || 1));
    rows.push({
      productId, name: p.name, subtitle: p.subtitle, mainImage: p.mainImage,
      price: D.effPrice(p), unit: p.unit, stock: p.stock,
      cycleDays, cycleSource: source, buyTimes, boughtTotalQty: totalQty,
      lastBuyAt: last.payTime.slice(0, 10), dueAt: U.fmtDate(new Date(dueMs)),
      daysLeft, overdue: daysLeft <= 0, suggestQty
    });
  }
  rows.sort((a, b) => a.daysLeft - b.daysLeft || b.buyTimes - a.buyTimes);
  return rows;
}

function recommendBaskets() {
  const baskets = [];
  for (const o of db.state.orders) {
    if (!PAID.includes(o.status)) continue;
    const ids = [...new Set(itemsOfOrder(o.id).map((i) => i.productId))];
    if (ids.length >= 2) baskets.push({ ids, payTime: o.payTime, userId: o.userId });
  }
  return baskets;
}

/** 与给定商品共现最多的候选（排除已在购物车的、下架/售罄的） */
function coPurchase(cartIds, exclude, limit) {
  const baskets = recommendBaskets();
  const score = new Map();
  for (const b of baskets) {
    const hit = b.ids.filter((id) => cartIds.includes(id));
    if (!hit.length) continue;
    for (const id of b.ids) {
      if (cartIds.includes(id) || exclude.has(id)) continue;
      const rec = score.get(id) || { count: 0, withIds: new Set() };
      rec.count += hit.length;
      hit.forEach((h) => rec.withIds.add(h));
      score.set(id, rec);
    }
  }
  return [...score.entries()]
    .map(([id, v]) => ({ productId: id, coCount: v.count, withIds: [...v.withIds] }))
    .sort((a, b) => b.coCount - a.coCount)
    .slice(0, limit);
}

module.exports = function register(app) {
  /* ---------- P1-4 用户侧补货提醒 ---------- */
  app.get('/api/repurchase/reminders', (ctx) => {
    const u = ctx.requireUser();
    const rows = reminderRows(u.id);
    ctx.ok({ reminders: rows, advanceDays: ADVANCE_DAYS });
  });

  /** 推送提醒站内信（模拟定时任务的一次扫描，bizNo 幂等） */
  app.post('/api/repurchase/reminders/notify', (ctx) => {
    const u = ctx.requireUser();
    const rows = reminderRows(u.id);
    let created = 0;
    for (const r of rows) {
      const bizNo = `REPLENISH:${u.id}:${r.productId}:${r.dueAt}`;
      const dup = db.state.notifications.some((n) => n.userId === u.id && n.bizNo === bizNo);
      if (dup) continue;
      D.pushNotification(
        u.id, 'REPLENISH', `该补货了 · ${r.name}`,
        `你上次购买「${r.name}」是 ${r.lastBuyAt}，按约 ${r.cycleDays} 天的购买节奏，现在该补货了${r.suggestQty > 1 ? `（建议 ${r.suggestQty} ${r.unit || '件'}）` : ''}。`,
        `/product/${r.productId}`, bizNo
      );
      created++;
    }
    ctx.ok({ created, total: rows.length });
  });

  /* ---------- P1-5 购物车搭配购 ---------- */
  app.get('/api/cart/recommend', (ctx) => {
    const u = ctx.requireUser();
    const limit = Math.min(8, U.toInt(ctx.q('limit', 4), 4));
    const cart = db.state.cartItems.filter((c) => c.userId === u.id);
    const cartIds = [...new Set(cart.map((c) => c.productId))];
    const exclude = new Set(cartIds);
    const cartNames = cartIds.map((id) => (D.P(id) || {}).name).filter(Boolean);

    const co = coPurchase(cartIds, exclude, limit);
    const items = [];
    for (const c of co) {
      const p = D.P(c.productId);
      if (!p || p.status !== 1 || p.stock <= 0) continue;
      const withNames = c.withIds.map((id) => (D.P(id) || {}).name).filter(Boolean);
      items.push({
        ...D.productVO(p),
        reason: withNames.length ? `常与「${withNames.slice(0, 2).join('、')}」一起买` : '常一起买',
        coCount: c.coCount,
        strategy: 'CO_PURCHASE'
      });
    }

    // 冷启动兜底：共现不足时，用购物车商品所属分类的热销补位
    if (items.length < limit) {
      const cats = new Set(cartIds.map((id) => (D.P(id) || {}).categoryId).filter(Boolean));
      const fill = db.state.products
        .filter((p) => p.status === 1 && p.stock > 0 && !exclude.has(p.id) && !items.some((x) => x.id === p.id))
        .sort((a, b) => {
          const ca = cats.has(a.categoryId) ? 1 : 0;
          const cb = cats.has(b.categoryId) ? 1 : 0;
          return cb - ca || b.sales - a.sales;
        })
        .slice(0, limit - items.length)
        .map((p) => ({
          ...D.productVO(p),
          reason: cats.has(p.categoryId) ? '同类热销' : '大家都在买',
          coCount: 0,
          strategy: 'HOT_FALLBACK'
        }));
      items.push(...fill);
    }

    ctx.ok({
      items,
      basedOn: cartIds.map((id) => ({ productId: id, name: (D.P(id) || {}).name })),
      cartEmpty: cartIds.length === 0,
      summary: cartIds.length ? `买「${cartNames.slice(0, 2).join('、')}」的人还买了` : '大家都在买'
    });
  });

  /* ---------- P1-6 推荐归因漏斗（管理端） ---------- */
  app.get('/api/admin/stats/recommend-funnel', (ctx) => {
    ctx.requireRole('ADMIN');
    const days = Math.min(90, U.toInt(ctx.q('days', 30), 30));
    const since = U.fmtDate(U.daysAgo(days - 1));
    const beh = db.state.behaviors.filter((b) => b.createdAt && b.createdAt >= since);
    const recBeh = beh.filter((b) => b.source && /^rec:|:rec|recommend|cross|repurchase/i.test(b.source));    const pick = (type) => recBeh.filter((b) => b.type === type);

    const exposures = pick('EXPOSE').length;
    const clicks = pick('CLICK').length;
    const ctr = exposures ? U.round2((clicks / exposures) * 100) : 0;

    // 成交归因：点击后 7 天内下了含该商品的已支付订单 → 归因到点击来源
    const clickRows = pick('CLICK').map((b) => ({ ...b, at: toMs(b.createdAt) })).filter((b) => b.at);
    const orders = db.state.orders.filter((o) => PAID.includes(o.status) && o.payTime && o.payTime >= since);
    const attrOrders = new Map();
    const bySource = new Map();
    const bump = (src, key, val) => {
      const cur = bySource.get(src) || { source: src, exposures: 0, clicks: 0, orders: 0, gmv: 0 };
      cur[key] += val;
      bySource.set(src, cur);
    };
    for (const b of pick('EXPOSE')) bump(b.source, 'exposures', 1);
    for (const b of clickRows) bump(b.source, 'clicks', 1);

    for (const o of orders) {
      const payMs = toMs(o.payTime);
      const items = itemsOfOrder(o.id);
      for (const it of items) {
        const click = clickRows
          .filter((b) => b.userId === o.userId && b.productId === it.productId && b.at <= payMs && payMs - b.at <= 7 * DAY)
          .sort((a, b) => b.at - a.at)[0];
        if (!click) continue;
        const rec = attrOrders.get(o.id) || { orderNo: o.orderNo, payAmount: 0, sources: new Set(), hitItems: 0 };
        rec.payAmount = o.payAmount;
        rec.sources.add(click.source);
        rec.hitItems += it.quantity;
        attrOrders.set(o.id, rec);
        break; // 一单只归因首次命中的推荐来源，避免重复计数
      }
    }

    let attrGmv = 0;
    for (const rec of attrOrders.values()) attrGmv += rec.payAmount;
    for (const rec of attrOrders.values()) {
      const src = [...rec.sources][0];
      const cur = bySource.get(src) || { source: src, exposures: 0, clicks: 0, orders: 0, gmv: 0 };
      cur.orders += 1;
      cur.gmv = U.round2(cur.gmv + rec.payAmount);
      bySource.set(src, cur);
    }

    const totalGmv = U.round2(orders.reduce((s, o) => s + o.payAmount, 0));
    const sources = [...bySource.values()]
      .map((s) => ({ ...s, ctr: s.exposures ? U.round2((s.clicks / s.exposures) * 100) : 0 }))
      .sort((a, b) => b.gmv - a.gmv || b.clicks - a.clicks);

    ctx.ok({
      days, exposures, clicks, ctr,
      convertedOrders: attrOrders.size,
      conversionRate: clicks ? U.round2((attrOrders.size / clicks) * 100) : 0,
      recommendGmv: U.round2(attrGmv),
      totalGmv,
      gmvShare: totalGmv ? U.round2((attrGmv / totalGmv) * 100) : 0,
      sources,
      note: '成交归因口径：点击后 7 天内支付且订单含该商品；一单只计首次命中来源'
    });
  });
};
