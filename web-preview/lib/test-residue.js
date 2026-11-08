'use strict';
/**
 * 测试残留识别：发布前闸门（scripts/check_test_residue.cjs）与管理员清理接口共用同一实现。
 *
 * 只做「识别」，不做任何写操作；判断口径固定，避免发布前临时改标准。
 * 规则（阈值集中在本文件顶部，改口径必须同时改这里）：
 *
 * R1 TEST_REMARK      备注/取消原因/退款原因含测试特征词（测试、验收、test、verify、debug、调试、压测、demo）
 * R2 AMOUNT_DUPLICATE 同一账号 24 小时内 ≥3 笔订单实付金额完全相同（到分）
 * R3 USER_BURST       同一账号 10 分钟内 ≥3 笔下单（按 createdAt）
 * R4 COUPON_OVER_LIMIT 同一账号同一券模板持券数 > 模板 perLimit（perLimit>0 时生效）
 * R5 COUPON_INTERNAL_SELF_CLAIM 内部补偿券（SLA_TIMEOUT_COMP）出现用户自领券码 `C<templateId>-`
 *     ——该类券只能由 SLA 扫描按超时订单发放（券码 SLA-/SLAFF-），自领一律视为异常
 */

const RULES = {
  TEST_REMARK: {
    key: 'TEST_REMARK',
    label: '备注/原因含测试特征',
    threshold: '正则 /(测试|验收|test|verify|debug|调试|压测|demo)/i'
  },
  AMOUNT_DUPLICATE: {
    key: 'AMOUNT_DUPLICATE',
    label: '同账号 24 小时内多笔金额完全相同',
    threshold: 3,
    windowMs: 24 * 3600 * 1000
  },
  USER_BURST: {
    key: 'USER_BURST',
    label: '同账号 10 分钟内连续下单',
    threshold: 3,
    windowMs: 10 * 60 * 1000
  },
  COUPON_OVER_LIMIT: {
    key: 'COUPON_OVER_LIMIT',
    label: '持券数超过模板 perLimit',
    threshold: 'perLimit（内部补偿券按 1，空/0 按 1）'
  },
  COUPON_INTERNAL_SELF_CLAIM: {
    key: 'COUPON_INTERNAL_SELF_CLAIM',
    label: '内部补偿券被用户自领',
    threshold: 'SLA_TIMEOUT_COMP'
  }
};

const TEST_REMARK_RE = /(测试|验收|test|verify|debug|调试|压测|demo)/i;
const INTERNAL_TEMPLATE_CODES = new Set(['SLA_TIMEOUT_COMP']);
const CLOSED_STATUS = new Set(['CANCELLED', 'REFUNDED']);

function ts(s) {
  if (!s) return null;
  const t = new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
  return Number.isNaN(t) ? null : t;
}

function money(v) {
  return (Math.round((Number(v) || 0) * 100) / 100).toFixed(2);
}

/**
 * 生效限领数：与 store.js 的 ensureCouponPerLimit 同口径——
 * 内部补偿券（SLA_TIMEOUT_COMP）自助领取上限固定 1 张，其余空/0 按 1 兜底。
 * 线上历史数据里 SLA 模板可能还留着 perLimit=99，闸门不能按脏字段放行。
 */
function effectivePerLimit(tpl) {
  if (!tpl) return 1;
  if (INTERNAL_TEMPLATE_CODES.has(String(tpl.templateCode || ''))) return 1;
  const n = Number(tpl.perLimit) || 0;
  return n > 0 ? n : 1;
}

/**
 * @param {object} state /api/system/export 的 data（各表数组）
 * @returns {{rules: object[], orders: object[], coupons: object[], summary: object}}
 */
function scan(state) {
  const s = state || {};
  const orders = Array.isArray(s.orders) ? s.orders : [];
  const orderItems = Array.isArray(s.orderItems) ? s.orderItems : [];
  const users = Array.isArray(s.users) ? s.users : [];
  const templates = Array.isArray(s.couponTemplates) ? s.couponTemplates : [];
  const userCoupons = Array.isArray(s.userCoupons) ? s.userCoupons : [];
  const tplById = new Map(templates.map((t) => [t.id, t]));
  const userById = new Map(users.map((u) => [u.id, u]));
  const flagged = new Map(); // orderId -> {order, rules:Set}

  const hit = (o, rule) => {
    let rec = flagged.get(o.id);
    if (!rec) { rec = { order: o, rules: new Set() }; flagged.set(o.id, rec); }
    rec.rules.add(rule);
  };

  // R1 备注/原因含测试特征
  for (const o of orders) {
    const text = [o.remark, o.cancelReason, o.refundReason, o.buyerRemark].filter(Boolean).join(' ');
    if (text && TEST_REMARK_RE.test(text)) hit(o, RULES.TEST_REMARK.key);
  }

  // R2 同账号 24 小时内 ≥3 笔金额完全相同
  const byUserAmount = new Map();
  for (const o of orders) {
    const amt = Number(o.payAmount);
    if (!(amt > 0)) continue;
    const key = `${o.userId}|${money(amt)}`;
    if (!byUserAmount.has(key)) byUserAmount.set(key, []);
    byUserAmount.get(key).push(o);
  }
  const { threshold: amtN, windowMs: amtWin } = RULES.AMOUNT_DUPLICATE;
  for (const list of byUserAmount.values()) {
    if (list.length < amtN) continue;
    const sorted = list.slice().sort((a, b) => (ts(a.createdAt) || 0) - (ts(b.createdAt) || 0));
    for (let i = 0; i + amtN - 1 < sorted.length; i++) {
      const first = ts(sorted[i].createdAt);
      const last = ts(sorted[i + amtN - 1].createdAt);
      if (first == null || last == null) continue;
      if (last - first <= amtWin) {
        for (let k = i; k < i + amtN; k++) hit(sorted[k], RULES.AMOUNT_DUPLICATE.key);
      }
    }
  }

  // R3 同账号 10 分钟内 ≥3 笔下单
  const byUser = new Map();
  for (const o of orders) {
    if (!byUser.has(o.userId)) byUser.set(o.userId, []);
    byUser.get(o.userId).push(o);
  }
  const { threshold: burstN, windowMs: burstWin } = RULES.USER_BURST;
  for (const list of byUser.values()) {
    if (list.length < burstN) continue;
    const sorted = list.slice().sort((a, b) => (ts(a.createdAt) || 0) - (ts(b.createdAt) || 0));
    for (let i = 0; i + burstN - 1 < sorted.length; i++) {
      const first = ts(sorted[i].createdAt);
      const last = ts(sorted[i + burstN - 1].createdAt);
      if (first == null || last == null) continue;
      if (last - first <= burstWin) {
        for (let k = i; k < i + burstN; k++) hit(sorted[k], RULES.USER_BURST.key);
      }
    }
  }

  // 券：R4 超限 / R5 内部补偿券自领
  const unused = userCoupons.filter((c) => c.status === 'UNUSED');
  const byUserTpl = new Map();
  for (const c of unused) {
    const key = `${c.userId}|${c.templateId}`;
    if (!byUserTpl.has(key)) byUserTpl.set(key, []);
    byUserTpl.get(key).push(c);
  }
  const couponHits = new Map(); // couponId -> {coupon, rules:Set}
  const hitCoupon = (c, rule) => {
    let rec = couponHits.get(c.id);
    if (!rec) { rec = { coupon: c, rules: new Set() }; couponHits.set(c.id, rec); }
    rec.rules.add(rule);
  };
  for (const list of byUserTpl.values()) {
    const tpl = tplById.get(list[0].templateId);
    const perLimit = effectivePerLimit(tpl);
    const tplInternal = tpl && INTERNAL_TEMPLATE_CODES.has(String(tpl.templateCode || ''));
    const tplSelfRe = tpl ? new RegExp(`^C${tpl.id}-`) : null;
    // 合规券优先保留：内部补偿券的正规发放（SLA-/SLAFF-）排在自领券之前，
    // 这样 R4 的超限判定与清理接口的保留顺序一致，不会把合规券算成「多余的第 1 张」。
    const isCompliant = (c) => !(tplInternal && tplSelfRe.test(String(c.couponCode || '')));
    const sorted = list.slice().sort((a, b) => {
      const ca = isCompliant(a) ? 0 : 1;
      const cb = isCompliant(b) ? 0 : 1;
      if (ca !== cb) return ca - cb;
      return (ts(a.claimedAt || a.createdAt) || 0) - (ts(b.claimedAt || b.createdAt) || 0);
    });
    if (sorted.length > perLimit) {
      for (const c of sorted.slice(perLimit)) hitCoupon(c, RULES.COUPON_OVER_LIMIT.key);
    }
    if (tplInternal) {
      for (const c of sorted) {
        if (!isCompliant(c)) hitCoupon(c, RULES.COUPON_INTERNAL_SELF_CLAIM.key);
      }
    }
  }

  const outOrders = [...flagged.values()].map(({ order: o, rules }) => {
    const items = orderItems.filter((i) => i.orderId === o.id);
    const u = userById.get(o.userId) || {};
    return {
      id: o.id,
      orderNo: o.orderNo,
      userId: o.userId,
      username: u.username || null,
      status: o.status,
      payAmount: Number(o.payAmount || 0),
      payTime: o.payTime || null,
      createdAt: o.createdAt || null,
      remark: o.remark || null,
      cancelReason: o.cancelReason || null,
      itemCount: items.reduce((n, i) => n + (Number(i.quantity) || 0), 0),
      closed: CLOSED_STATUS.has(o.status),
      rules: [...rules]
    };
  }).sort((a, b) => (b.createdAt || '').localeCompare(a.createdAt || ''));

  const outCoupons = [...couponHits.values()].map(({ coupon: c, rules }) => {
    const tpl = tplById.get(c.templateId) || {};
    const u = userById.get(c.userId) || {};
    return {
      id: c.id,
      userId: c.userId,
      username: u.username || null,
      templateId: c.templateId,
      templateCode: tpl.templateCode || null,
      templateName: tpl.name || null,
      couponCode: c.couponCode || null,
      status: c.status,
      claimedAt: c.claimedAt || c.createdAt || null,
      expireAt: c.expireAt || null,
      rules: [...rules]
    };
  }).sort((a, b) => a.id - b.id);

  const byRule = {};
  for (const r of Object.values(RULES)) byRule[r.key] = 0;
  for (const o of outOrders) for (const k of o.rules) byRule[k] += 1;
  for (const c of outCoupons) for (const k of c.rules) byRule[k] += 1;

  return {
    rules: Object.values(RULES),
    orders: outOrders,
    coupons: outCoupons,
    summary: {
      orderCount: outOrders.length,
      activeOrderCount: outOrders.filter((o) => !o.closed).length,
      closedOrderCount: outOrders.filter((o) => o.closed).length,
      couponCount: outCoupons.length,
      affectedUsers: new Set([...outOrders.map((o) => o.userId), ...outCoupons.map((c) => c.userId)]).size,
      byRule
    }
  };
}

module.exports = { RULES, INTERNAL_TEMPLATE_CODES, TEST_REMARK_RE, effectivePerLimit, scan };
