'use strict';
/**
 * 整单退款后赔付天花板回归（P1-1）
 *
 * 场景：SHIPPED 订单先开一张待商家处理的售后工单（PENDING），再申请并核销「整单退款」。
 * 整单退款把 order.status 置为 CANCELLED、订单 refundStatus 置为 REFUNDED，但那张
 * 售后工单仍是 PENDING —— 商家随后处理它时，赔付天花板必须已经看见整单退款那一笔。
 *
 * 判据不用 HTTP 200，用副作用：Σ payment.refund_amount 不得超过订单实付。
 *
 * 用法：node tests/refund_ceiling_full_check.cjs
 * 原理：store 是模块单例，在隔离临时目录起服务（PERSIST=0），只动内存态，不碰真实演示数据。
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'refund-ceiling-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'refund-ceiling-secret-0123456789ab';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3173));
// 退款出金走演示通道：本机 shell 里 ALIPAY_* 是常开的真实密钥，
// 探针若在隔离实例里真调网关，一是慢（无超时），二是会把钱退到沙箱账上留下脏流水。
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

  // 夹具：直接往内存态挂一张待商家处理的售后工单（与 aftersale_auto_approve_check 同法），
  // 避开「极速赔/剩余件数」等业务前置把工单当场结掉——本探针要的是「工单在整单退款后仍待处理」这个状态。
  const approvedMerchantIds = db.state.merchants.filter((m) => m.auditStatus === 'APPROVED').map((m) => m.id);
  const remainingOf = (o) => Number(o.payAmount || 0) - Number(o.partialRefundAmount || 0) - Number(o.compensateAmount || 0);
  const order = db.state.orders.find((o) => ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)
    && approvedMerchantIds.includes(o.merchantId)
    && remainingOf(o) > 20 && db.state.orderItems.some((i) => i.orderId === o.id)
    && !db.state.aftersaleTickets.some((t) => t.orderId === o.id)
    && !['APPLIED', 'APPROVED', 'REFUNDED'].includes(o.refundStatus));
  if (!order) {
    console.log('SKIP | 种子里没有可用的在途/已完成订单，无法构造「整单退款 + 待处理售后工单」');
    process.exit(0);
  }
  const item = db.state.orderItems.find((i) => i.orderId === order.id);
  const buyer = db.state.users.find((u) => u.id === order.userId);
  const merchantUser = db.state.merchants.find((m) => m.id === order.merchantId);
  const merchantAccount = db.state.users.find((u) => u.id === merchantUser.userId);
  const ut = await login(buyer.username);
  const mt = await login(merchantAccount.username);
  const ticketAmount = 12;
  const ticket = {
    id: db.nextId('aftersaleTickets'), ticketNo: `ASCEIL${Date.now() % 1000000}`,
    orderId: order.id, orderNo: order.orderNo, userId: order.userId, merchantId: order.merchantId,
    productId: item.productId, productName: item.productName, quantity: 1, applyAmount: ticketAmount,
    type: 'QUALITY', reason: '夹具：收到时已有变质，等待商家处理', status: 'PENDING',
    evidenceUrls: [], createdAt: require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'util')).fmt(Date.now()),
    handledAt: null, handleRemark: null, refundNo: null, refundDiff: null, autoApproved: 0, riskFlag: 0,
    specWeight: null, actualWeight: null
  };
  db.state.aftersaleTickets.push(ticket);
  console.log(`      订单=${order.orderNo} 状态=${order.status} 买家=${buyer.username} 商家=${merchantAccount.username} 实付=¥${order.payAmount} 工单=¥${ticketAmount}`);
  check('1 售后工单停在待商家处理', ticket.status === 'PENDING' && remainingOf(order) >= ticketAmount,
    `status=${ticket.status} applyAmount=¥${ticket.applyAmount} 剩余可退=¥${remainingOf(order).toFixed(2)}`);

  // 2) 同一订单申请整单退款
  const refundApply = await post(`/api/orders/${order.orderNo}/refund/apply`, { reason: '临时不需要了，申请整单退款' }, ut);
  check('2 整单退款申请受理', refundApply.code === 200, refundApply.message || '');

  // 3) 商家核销整单退款
  const audit = await post(`/api/merchant/orders/${order.orderNo}/refund/audit`, { approve: true, remark: '同意整单退款' }, mt);
  check('3 整单退款已执行（订单转已取消、退款状态已退款）',
    audit.code === 200 && order.status === 'CANCELLED' && order.refundStatus === 'REFUNDED',
    `audit=${audit.code} status=${order.status} refundStatus=${order.refundStatus}`);

  const refundedAfterFull = db.state.payments.filter((p) => p.orderId === order.id)
    .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
  check('4 整单退款后账上已退金额等于实付', Math.abs(refundedAfterFull - Number(order.payAmount)) < 0.01,
    `Σ refund_amount=¥${refundedAfterFull.toFixed(2)} 实付=¥${order.payAmount}`);

  // 5) 关键：那张 PENDING 工单随后被商家同意 —— 剩余额度必须已经是 0
  const handled = await post(`/api/merchant/aftersale/${ticket.ticketNo}/handle`, { action: 'APPROVE', remark: '同意赔付' }, mt);
  const refundedTotal = db.state.payments.filter((p) => p.orderId === order.id)
    .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
  check('5 整单退款之后的赔付被天花板挡住（不是又赔一笔）',
    handled.code !== 200 && /已达实付金额|无法继续赔付/.test(String(handled.message || '')),
    `handle=${handled.code} ${handled.message || ''}`);
  check('6 累计退款不超过订单实付（资损判据）', refundedTotal <= Number(order.payAmount) + 0.001,
    `Σ=¥${refundedTotal.toFixed(2)} vs 实付=¥${Number(order.payAmount).toFixed(2)}`);
  check('7 工单没有变成已退款', (db.state.aftersaleTickets.find((x) => x.ticketNo === ticket.ticketNo) || {}).status !== 'REFUNDED',
    `status=${(db.state.aftersaleTickets.find((x) => x.ticketNo === ticket.ticketNo) || {}).status}`);

  // 8) 同口径对照：先真实核销一笔部分退款，再申请整单退款 —— 第二笔只能按剩余额度封顶
  const o2 = db.state.orders.find((o) => o.id !== order.id && ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)
    && approvedMerchantIds.includes(o.merchantId) && remainingOf(o) > 20
    && db.state.orderItems.some((i) => i.orderId === o.id && i.quantity > 1)
    && !['APPLIED', 'APPROVED'].includes(o.refundStatus));
  if (o2) {
    const i2 = db.state.orderItems.find((i) => i.orderId === o2.id && i.quantity > 1);
    const u2 = await login((db.state.users.find((u) => u.id === o2.userId) || {}).username);
    const m2 = await login((db.state.users.find((u) => u.id === (db.state.merchants.find((m) => m.id === o2.merchantId) || {}).userId) || {}).username);
    const paidBefore = db.state.payments.filter((p) => p.orderId === o2.id)
      .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
    const p1 = await post(`/api/orders/${o2.orderNo}/refund/apply`, {
      reason: '两件里有一件压坏了，先退这件', lines: [{ orderItemId: i2.id, quantity: 1 }]
    }, u2);
    const a1 = p1.code === 200
      ? await post(`/api/merchant/orders/${o2.orderNo}/refund/audit`, { approve: true, remark: '同意部分退款' }, m2)
      : { code: 0, message: p1.message };
    const afterPartial = db.state.payments.filter((p) => p.orderId === o2.id)
      .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
    const p2 = await post(`/api/orders/${o2.orderNo}/refund/apply`, { reason: '剩下的也不想要了，整单退' }, u2);
    const a2 = p2.code === 200
      ? await post(`/api/merchant/orders/${o2.orderNo}/refund/audit`, { approve: true, remark: '同意整单退款' }, m2)
      : { code: 0, message: p2.message };
    const total2 = db.state.payments.filter((p) => p.orderId === o2.id)
      .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
    check('8 部分退款核销后再整单退款，累计仍不超过实付',
      p1.code === 200 && a1.code === 200 && afterPartial > paidBefore
      && total2 <= Number(o2.payAmount) + 0.001,
      `${o2.orderNo} 部分后=¥${afterPartial.toFixed(2)} 整单后=¥${total2.toFixed(2)} vs 实付=¥${Number(o2.payAmount).toFixed(2)}｜1st=${p1.code}/${a1.code} 2nd=${p2.code} ${p2.message || ''} audit=${a2.code} ${a2.message || ''}`);
  } else {
    console.log('SKIP | 没有第二张可用于「部分 + 整单」对照的订单');
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
