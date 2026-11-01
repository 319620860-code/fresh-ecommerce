'use strict';
/**
 * 售后工单「48 小时自动同意」回归测试（镜像端）
 *
 * 覆盖本轮修复：工单创建时已向商家承诺「超时系统将自动同意退款」，但此前只有退款单有兜底
 * 任务、售后工单没人扫，承诺落空。现由 runRefundAudit 一并兜底：24h 催办、48h 自动同意。
 *
 * 用法：node tests/aftersale_auto_approve_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'as-auto-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'as-auto-secret-0123456789abcdef';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3157));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const U = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'util'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());
  const at = (await post('/api/auth/login', { username: 'admin', password: '123456' })).data.token;

  const mkTicket = (hoursAgo, tag) => {
    const o = db.state.orders.find((x) => x.status === 'COMPLETED' && !x.compensateAmount
      && db.state.payments.some((p) => p.orderId === x.id && p.status === 'SUCCESS'));
    if (!o) throw new Error('没有可用于构造工单的已完成订单');
    const t = {
      id: db.nextId('aftersaleTickets'), ticketNo: `AS${tag}${Date.now() % 100000}`,
      orderId: o.id, orderNo: o.orderNo, userId: o.userId, merchantId: o.merchantId,
      productId: 3, productName: '走查夹具商品', quantity: 1, applyAmount: 12,
      type: 'REFUND_ONLY', reason: '商品与描述不符，申请部分退款', status: 'PENDING',
      evidenceUrls: [], createdAt: U.fmt(Date.now() - hoursAgo * 3600e3), handledAt: null,
      handleRemark: null, refundNo: null, refundDiff: null, autoApproved: 0
    };
    db.state.aftersaleTickets.push(t);
    return { t, o };
  };

  // A. 24~48h：只催办，不动钱
  const a = mkTicket(30, 'REMIND');
  const buyerA = db.state.users.find((u) => u.id === a.o.userId);
  const btA = (await post('/api/auth/login', { username: buyerA.username, password: '123456' })).data.token;
  let r1 = await post('/api/admin/refund-audit/scan', {}, at);
  check('A1 30 小时工单只催办不自动同意',
    r1.data && r1.data.ticketReminded >= 1 && a.t.status === 'PENDING' && !a.t.refundNo,
    `ticketReminded=${r1.data && r1.data.ticketReminded} 工单状态=${a.t.status}`);
  const shopA = db.state.merchants.find((m) => m.id === a.o.merchantId);
  const sa = (await get('/api/notifications?page=1&size=60', (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token)).data;
  check('A2 商家收到「即将超时自动同意」催办',
    (sa.records || sa || []).some((n) => n.bizNo === `AFTER_SALE_REMIND:${a.t.ticketNo}`));
  r1 = await post('/api/admin/refund-audit/scan', {}, at);
  const sa2 = (await get('/api/notifications?page=1&size=80', (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token)).data;
  check('A3 重复扫描不重复催办（bizNo 幂等）',
    (sa2.records || sa2 || []).filter((n) => n.bizNo === `AFTER_SALE_REMIND:${a.t.ticketNo}`).length === 1);

  // B. 超 48h：自动同意并真退款
  const b = mkTicket(49, 'AUTO');
  const before = Number(b.o.compensateAmount || 0);
  const r2 = await post('/api/admin/refund-audit/scan', {}, at);
  const buyerB = db.state.users.find((u) => u.id === b.o.userId);
  const btB = (await post('/api/auth/login', { username: buyerB.username, password: '123456' })).data.token;
  check('B1 48 小时未处理 → 系统自动同意',
    b.t.status === 'REFUNDED' && !!b.t.refundNo,
    `ticketAutoApproved=${r2.data && r2.data.ticketAutoApproved} 状态=${b.t.status} 退款号=${b.t.refundNo || '(无)'}`);
  check('B2 赔付金额封顶在订单剩余可赔额度内',
    Number(b.t.refundDiff) === 12 && Number(b.o.compensateAmount) === before + 12,
    `refundDiff=${b.t.refundDiff} 订单累计赔付 ${before}→${b.o.compensateAmount}`);
  const nb = ((await get('/api/notifications?page=1&size=60', btB)).data);
  const autoN = (nb.records || nb || []).filter((n) => n.bizNo === `AFTER_SALE_AUTO:${b.t.ticketNo}`);
  check('B3 用户收到自动同意通知（含金额）',
    autoN.length === 1 && /¥12/.test(autoN[0].content), autoN.length ? `「${autoN[0].title}」` : '无通知');
  const compPay = db.state.payments.filter((p) => p.orderId === b.o.id && String(p.payNo || '').startsWith('COMP'));
  check('B4 真赔付流水（正额 + REFUNDED）',
    compPay.length === 1 && compPay[0].status === 'REFUNDED' && Number(compPay[0].refundAmount) === 12,
    JSON.stringify(compPay.map((p) => ({ a: p.amount, s: p.status }))));

  // C. 幂等：再扫不得二次退款
  await post('/api/admin/refund-audit/scan', {}, at);
  await post('/api/admin/refund-audit/scan', {}, at);
  const compPay2 = db.state.payments.filter((p) => p.orderId === b.o.id && String(p.payNo || '').startsWith('COMP'));
  check('C1 重复扫描不二次退款', compPay2.length === 1, `COMP 流水 ${compPay2.length} 条`);
  check('C2 赔付单号格式正常（不含 NaN）',
    /^RC\d{14}[A-Z0-9]{6}$/.test(String(b.t.refundNo || '')), `refundNo=${b.t.refundNo}`);
  check('C3 自动同意的工单备注口径统一',
    db.state.aftersaleTickets.filter((x) => x.status === 'REFUNDED' && /48 小时未处理/.test(x.handleRemark || '')).length >= 1,
    `命中 ${(db.state.aftersaleTickets.filter((x) => /48 小时未处理/.test(x.handleRemark || '')).length)} 条`);

  // D. 无可赔额度时：关闭而不是挂着
  const d = mkTicket(49, 'NOCAP');
  d.o.compensateAmount = d.o.payAmount;   // 订单侧累计（展示口径）
  // 赔付天花板已改为从支付流水单源推导（对齐 Java compensableRemaining），
  // 只写 order 字段不再能制造「已赔满」——夹具必须把这笔赔付落到流水上。
  const dPay = db.state.payments.find((p) => p.orderId === d.o.id && ['SUCCESS', 'PARTIALLY_REFUNDED'].includes(p.status));
  if (dPay) { dPay.refundAmount = Number(d.o.payAmount); dPay.status = 'PARTIALLY_REFUNDED'; }
  await post('/api/admin/refund-audit/scan', {}, at);
  check('D1 无剩余可赔额度 → 自动关闭并给用户交代（不静默挂起）',
    d.t.status === 'REJECTED' && /无剩余可赔额度/.test(d.t.handleRemark || ''),
    `状态=${d.t.status} 备注=${(d.t.handleRemark || '').slice(0, 40)}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
