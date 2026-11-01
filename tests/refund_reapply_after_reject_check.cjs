'use strict';
/**
 * 退款被驳回后必须能重新申请（P1-3，镜像侧修复 + 与 Java 同口径）
 *
 * 「已退件数」原先无条件累计 refund_items 行，而这张表在申请时就写入；
 * 商家驳回并不回收这些行，于是同一订单行被一次失败的申请永久占满件数，
 * 用户再次申请直接「最多可退 N 件」挡死。Java 的 refundedQtyByItem 只统计 REFUNDED，
 * 镜像此前是第二套口径。
 *
 * 用法：node tests/refund_reapply_after_reject_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'refund-reapply-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'refund-reapply-secret-012345678a';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3181));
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

  // 夹具：可申请退款状态、没退过款、含一件 quantity≥2 且商品有标重无关的明细
  const c = db.state.orders
    .filter((o) => ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)
      && !['APPLIED', 'APPROVED', 'REFUNDED'].includes(o.refundStatus)
      && !db.state.refunds.some((r) => r.orderId === o.id)
      && Number(o.payAmount) > 20)
    .map((o) => ({ o, i: db.state.orderItems.find((x) => x.orderId === o.id && (x.quantity || 0) >= 2) }))
    .filter((x) => x.i)[0];
  if (!c) {
    console.log('SKIP | 种子里没有「未退过款 + 含两件以上明细」的订单');
    process.exit(0);
  }
  const buyer = db.state.users.find((u) => u.id === c.o.userId);
  const mer = db.state.merchants.find((m) => m.id === c.o.merchantId);
  const merAccount = db.state.users.find((u) => u.id === mer.userId);
  const ut = await login(buyer.username);
  const mt = await login(merAccount.username);
  console.log(`      订单=${c.o.orderNo} 明细=${c.i.productName}×${c.i.quantity} 单价=¥${c.i.price} 实付=¥${c.o.payAmount}`);

  // 1) 先申请退 1 件
  const a1 = await post(`/api/orders/${c.o.orderNo}/refund/apply`, {
    reason: '第一件外包装破损，先退这一件', lines: [{ orderItemId: c.i.id, quantity: 1 }]
  }, ut);
  check('1 首次部分退款申请受理', a1.code === 200, `${a1.code} ${a1.message || ''}`);

  // 2) 商家驳回
  const rej = await post(`/api/merchant/orders/${c.o.orderNo}/refund/audit`,
    { approve: false, remark: '外包装破损属物流责任，已与承运商核实不予退款' }, mt);
  const refund = db.state.refunds.filter((r) => r.orderId === c.o.id).pop() || {};
  check('2 商家驳回后退款单停在 REJECTED（订单未被取消）',
    rej.code === 200 && refund.status === 'REJECTED' && c.o.status !== 'CANCELLED',
    `refundStatus=${refund.status} orderStatus=${c.o.status}`);

  // 3) 关键：驳回之后仍可按「原件数」重新申请（驳回不得占用可退件数）。
  //    这一条在修复前必然 FAIL：被驳回那笔的明细行仍算已退，maxQ 只剩 1。
  const a2 = await post(`/api/orders/${c.o.orderNo}/refund/apply`, {
    reason: '补了照片和承运单号，按原件数重新申请', lines: [{ orderItemId: c.i.id, quantity: c.i.quantity }]
  }, ut);
  check('3 驳回后按原件数重新申请不被「最多可退 N 件」挡死', a2.code === 200, `${a2.code} ${a2.message || ''}`);

  // 4) 再驳回一次，第三次仍按原件数申请也必须受理（连续驳回不消耗额度）
  await post(`/api/merchant/orders/${c.o.orderNo}/refund/audit`,
    { approve: false, remark: '凭证仍不足以判定责任方，请补充称重照片' }, mt);
  const a3 = await post(`/api/orders/${c.o.orderNo}/refund/apply`, {
    reason: '已补充称重照片与承运记录，第三次按原件数申请',
    lines: [{ orderItemId: c.i.id, quantity: c.i.quantity }]
  }, ut);
  check('4 连续两次驳回后第三次按原件数申请仍受理', a3.code === 200, `${a3.code} ${a3.message || ''}`);

  // 5) 把第三笔也驳回，然后只退 1 件并核销：真退到账，订单不该被整单取消
  await post(`/api/merchant/orders/${c.o.orderNo}/refund/audit`,
    { approve: false, remark: '整行退款仍缺责任认定，先驳回，可只退破损那件' }, mt);
  const a4 = await post(`/api/orders/${c.o.orderNo}/refund/apply`, {
    reason: '先退确认破损的这件', lines: [{ orderItemId: c.i.id, quantity: 1 }]
  }, ut);
  await post(`/api/merchant/orders/${c.o.orderNo}/refund/audit`, { approve: true, remark: '同意退款' }, mt);
  const settled = db.state.refunds.filter((r) => r.orderId === c.o.id).pop() || {};
  const settledTotal = db.state.payments.filter((p) => p.orderId === c.o.id)
    .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
  check('5 部分退款核销后退到账且订单未被整单取消',
    a4.code === 200 && settled.status === 'REFUNDED' && settledTotal > 0 && c.o.status !== 'CANCELLED',
    `申请=${a4.code} status=${settled.status} Σ已退=¥${settledTotal.toFixed(2)} 订单状态=${c.o.status}`);

  // 6) 已退到账的那件仍占额度：防护没有被一起放开
  const a5 = await post(`/api/orders/${c.o.orderNo}/refund/apply`, {
    reason: '再把这两件都退了', lines: [{ orderItemId: c.i.id, quantity: c.i.quantity }]
  }, ut);
  check('6 已退到账的件数仍占用额度（超件数申请被拒）',
    a5.code !== 200 && /最多可退/.test(String(a5.message || '')),
    `${a5.code} ${a5.message || ''}`);

  // 7) 资损判据：累计退款不超过实付
  const total = db.state.payments.filter((p) => p.orderId === c.o.id)
    .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
  check('7 驳回重申请链路累计退款不超过实付', total <= Number(c.o.payAmount) + 0.001,
    `Σ=¥${total.toFixed(2)} vs 实付=¥${Number(c.o.payAmount).toFixed(2)}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
