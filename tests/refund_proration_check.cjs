'use strict';
/**
 * 部分退款分摊口径回归（P2-3，与 Java 对齐）
 *
 * 镜像原先按「行原价 × 实付/货款」逐行 round-half-up 再相加；Java 是
 * 「行原价合计 × 剩余实付 ÷ 剩余货款」整体算一次、两位向下取整，再分摊到行（末行补差）。
 * 两者在带折扣的订单上会差出分位（16.66 vs 16.67），方向是镜像向上取整 = 平台多掏钱；
 * 而多次退款时镜像用的是被第一笔动过的同一比例，Java 用的是「剩余实付/剩余货款」这一对活口。
 *
 * 用法：node tests/refund_proration_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'prorate-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'prorate-secret-0123456789abcde';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3278));
for (const k of Object.keys(process.env)) if (k.startsWith('ALIPAY_')) delete process.env[k];

const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  const SVR_ENTRY = process.env.SERVER_ENTRY || path.resolve(__dirname, '..', 'web-preview', 'server.js');
  require(SVR_ENTRY);
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'store'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const login = async (username) => (await post('/api/auth/login', { username, password: '123456' })).data.token;

  // 夹具：两行商品 20 + 10，货款 30、实付 25（券/积分抵掉 5），运费 0 —— 比例是非终止小数，才能显出取整方向
  const o = db.state.orders.find((x) => x.status === 'PAID' && !['APPLIED', 'APPROVED'].includes(x.refundStatus)
    && db.state.orderItems.filter((i) => i.orderId === x.id).length >= 2);
  if (!o) { console.log('SKIP | 没有两行以上的已支付订单'); process.exit(0); }
  const its = db.state.orderItems.filter((i) => i.orderId === o.id).slice(0, 2);
  its[0].price = 20; its[0].quantity = 1; its[0].subtotal = 20;
  its[1].price = 10; its[1].quantity = 1; its[1].subtotal = 10;
  o.totalAmount = 30; o.freightAmount = 0; o.payAmount = 25;
  o.couponDiscount = 5; o.discountAmount = 5; o.memberDiscount = 0; o.pointsDiscount = 0; o.pointsUsed = 0;
  o.partialRefundAmount = 0; o.compensateAmount = 0;
  for (const p of db.state.payments.filter((x) => x.orderId === o.id)) p.refundAmount = null;
  const buyer = db.state.users.find((u) => u.id === o.userId);
  const mer = db.state.users.find((u) => u.id === (db.state.merchants.find((m) => m.id === o.merchantId) || {}).userId);
  const bt = await login(buyer.username);
  const mt = await login(mer.username);
  console.log(`      订单=${o.orderNo} 货款=¥30 实付=¥25 行=${its.map((i) => i.price).join('+')}`);

  // 1) 退 20 那一行：Java 口径 floor2(20 × 25/30) = 16.66（镜像旧口径 round 给到 16.67，平台多掏 1 分）
  const a1 = await post(`/api/orders/${o.orderNo}/refund/apply`, {
    reason: '第一件有质量问题，按行申请部分退款', lines: [{ orderItemId: its[0].id, quantity: 1 }]
  }, bt);
  await post(`/api/merchant/orders/${o.orderNo}/refund/audit`, { approve: true, remark: '同意' }, mt);
  const r1 = db.state.refunds.filter((x) => x.orderId === o.id && x.status === 'REFUNDED').pop() || {};
  check('1 首笔部分退款按「剩余实付/剩余货款」向下取整 = ¥16.66',
    a1.code === 200 && Math.abs(Number(r1.amount) - 16.66) < 0.001,
    `${a1.code} 实际=¥${r1.amount}（旧口径 16.67）`);

  // 2) 再退剩下那行：此时剩余实付 8.34、剩余货款 10 → 退完全部剩余商品转整单，金额取剩余实付
  const a2 = await post(`/api/orders/${o.orderNo}/refund/apply`, {
    reason: '第二件也要退', lines: [{ orderItemId: its[1].id, quantity: 1 }]
  }, bt);
  await post(`/api/merchant/orders/${o.orderNo}/refund/audit`, { approve: true, remark: '同意' }, mt);
  const r2 = db.state.refunds.filter((x) => x.orderId === o.id && x.status === 'REFUNDED').pop() || {};
  check('2 第二笔用的是「剩余」活口径 = ¥8.34（不是再按 25/30 算出 8.33）',
    a2.code === 200 && Math.abs(Number(r2.amount) - 8.34) < 0.001,
    `${a2.code} 实际=¥${r2.amount}（旧口径 8.33）`);

  const sum = db.state.refunds.filter((x) => x.orderId === o.id && x.status === 'REFUNDED')
    .reduce((s, x) => s + Number(x.amount || 0), 0);
  const paidSum = db.state.payments.filter((x) => x.orderId === o.id)
    .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
  check('3 两笔合计严格等于实付 ¥25.00，且支付流水同步',
    Math.abs(sum - 25) < 0.001 && Math.abs(paidSum - 25) < 0.001,
    `退款单合计=¥${sum.toFixed(2)} 流水合计=¥${paidSum.toFixed(2)}`);
  check('4 全部商品退完后订单转整单退款并取消', o.status === 'CANCELLED' && o.refundStatus === 'REFUNDED',
    `status=${o.status} refundStatus=${o.refundStatus}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
