'use strict';
/**
 * 缺重补差口径回归（P1-2，双侧对齐）
 *
 * 两条口径此前镜像与 Java 各说各话：
 * ① 允许偏差未配置时的默认值 —— Java 按 0（任何缺口都补，有单测固化），镜像自作主张兜了 5%；
 * ② 实重读数的基准 —— actual_weight 记在订单明细上是「整行」读数，
 *    Java 曾经拿单件标重当阈值，两件装几乎永远判不出缺重。
 *
 * 用法：node tests/weight_diff_scope_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'weight-scope-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'weight-scope-secret-0123456789ab';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3175));
for (const k of Object.keys(process.env)) if (k.startsWith('ALIPAY_')) delete process.env[k];

const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const login = async (username) => (await post('/api/auth/login', { username, password: '123456' })).data.token;

  // 候选夹具：订单处于「可申请售后」的状态（已发货/已送达/收货 7 天内），没挂过工单、
  // 没有退款在审或已退、有剩余可赔额度，且明细挂在「有标重」的商品上。
  // 用例按顺序消费候选，避免同一张订单被两个用例互相污染。
  const inAfterSaleWindow = (o) => ['SHIPPED', 'DELIVERED'].includes(o.status)
    || (o.status === 'COMPLETED' && o.receiveTime && Date.now() - new Date(String(o.receiveTime).replace(' ', 'T')) <= 7 * 24 * 3600e3);
  const used = new Set();
  const remainingOf = (o) => Number(o.payAmount || 0) - Number(o.partialRefundAmount || 0) - Number(o.compensateAmount || 0);
  const occupiedOf = (o) => db.state.aftersaleTickets
    .filter((t) => t.orderId === o.id && ['PENDING', 'REFUNDED'].includes(t.status))
    .reduce((s, t) => s + Number(t.refundDiff != null ? t.refundDiff : t.applyAmount || 0), 0);
  const candidates = (minQty) => db.state.orders
    .filter((o) => inAfterSaleWindow(o)
      && !used.has(o.id)
      && !['APPLIED', 'APPROVED'].includes(o.refundStatus)
      && remainingOf(o) - occupiedOf(o) > 30)
    .map((o) => ({
      o,
      i: db.state.orderItems.find((x) => x.orderId === o.id && x.quantity >= minQty
        && (db.state.products.find((p) => p.id === x.productId) || {}).specWeight)
    }))
    .filter((x) => x.i);

  const take = (minQty) => {
    const c = candidates(minQty)[0];
    if (c) used.add(c.o.id);
    return c;
  };

  /** 申请缺重工单：actual = 行标重 - 缺口 */
  const applyWeight = async (c, actual, qty) => {
    const buyer = db.state.users.find((u) => u.id === c.o.userId);
    const ut = await login(buyer.username);
    return post('/api/aftersale/apply', {
      orderNo: c.o.orderNo, orderItemId: c.i.id, quantity: qty ?? c.i.quantity, type: 'WEIGHT',
      reason: '电子秤实测整袋重量比标注重少了一截，要求按缺口比例补差',
      actualWeight: actual, evidenceUrls: ['/api/aftersale/evidence/w.jpg']
    }, ut);
  };

  // 1) 两件装：实重读数按「行」给（行标重 少 100g）——基准必须是 标重×件数
  let c1 = take(2);
  if (!c1) {
    // 种子里没有「在途 + 两件装 + 有标重」的组合，把一件改成两件（隔离实例，不动真实演示数据）
    c1 = take(1);
    if (c1) c1.i.quantity = 2;
  }
  if (c1) {
    const p1 = db.state.products.find((p) => p.id === c1.i.productId);
    p1.weightTolerance = null;   // 本用例只验「基准是行标重还是单件标重」，偏差容忍先置 0
    const spec = p1.specWeight;
    const specTotal = spec * c1.i.quantity;
    c1.i.actualWeight = null;
    const want = Math.round((100 / specTotal) * c1.i.price * c1.i.quantity * 100) / 100;
    const t1 = await applyWeight(c1, specTotal - 100);
    const d1 = t1.data || {};
    check('1 两件装按「标重×件数」判缺重（拿单件标重当阈值会判成不缺重）',
      t1.code === 200 && d1.status === 'REFUNDED' && Math.abs(Number(d1.refundDiff) - want) < 0.05,
      `标重=${spec}g×${c1.i.quantity} 实测=${specTotal - 100}g 补差=¥${d1.refundDiff} 期望≈¥${want.toFixed(2)} 状态=${d1.status}｜${(d1.handleRemark || t1.message || '').slice(0, 40)}`);
  } else {
    check('1 两件装按「标重×件数」判缺重', false, '种子里没有「件数≥2 且商品有标重」的可用订单');
  }

  // 2) 未配置允许偏差 → 缺 2% 也要补（镜像此前兜底 5%，会判成正常损耗不赔）
  const c2 = take(1);
  if (c2) {
    const p2 = db.state.products.find((p) => p.id === c2.i.productId);
    p2.weightTolerance = null;
    c2.i.actualWeight = null;
    const t2 = await applyWeight(c2, Math.round(p2.specWeight * 0.98), 1);
    const d2 = t2.data || {};
    check('2 未配置允许偏差按 0 处理（缺 2% 也补，不再被 5% 兜底吞掉）',
      t2.code === 200 && d2.status === 'REFUNDED' && Number(d2.refundDiff) > 0,
      `标重=${p2.specWeight}g 实测=${Math.round(p2.specWeight * 0.98)}g 补差=¥${d2.refundDiff} 状态=${d2.status}｜${(d2.handleRemark || t2.message || '').slice(0, 40)}`);
  } else {
    check('2 未配置允许偏差按 0 处理', false, '没有第二张可用订单');
  }

  // 3) 商家拣货称重达标、用户自报严重缺重 → 数据冲突转人工，不自动赔
  const c3 = take(1);
  if (c3) {
    const p3 = db.state.products.find((p) => p.id === c3.i.productId);
    p3.weightTolerance = null;
    c3.i.actualWeight = p3.specWeight * c3.i.quantity; // 商家称重整行达标
    const t3 = await applyWeight(c3, Math.round(p3.specWeight * c3.i.quantity * 0.5));
    const d3 = t3.data || {};
    check('3 商家称重与用户填报冲突（偏差>5%）转人工，不自动赔',
      t3.code === 200 && d3.status === 'PENDING' && Number(d3.refundDiff || 0) === 0,
      `状态=${d3.status} refundDiff=${d3.refundDiff}｜${(d3.handleRemark || '').slice(0, 46)}`);
  } else {
    check('3 商家称重与用户填报冲突转人工', false, '没有第三张可用订单');
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
