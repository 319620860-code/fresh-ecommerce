'use strict';
/**
 * 平台介入「超额判退」处置回归（P3-5，与 Java 对齐为拒赔并指路）
 *
 * 镜像在 REFUND_REJECTED 分支里把退款额静默缩到剩余额度（Math.min）后照赔照结案：
 * 用户拿到不足额、工单显示已办结，没有任何复核入口；而同一文件里 DELAY/OTHER 分支一直是抛错拦下的
 * （同一失效模式只修了一半）。Java PlatformTicketServiceImpl 对这一分支是拒赔 + 「请改为责令商家处理」。
 *
 * 用法：node tests/platform_over_amount_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'plat-over-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'plat-over-secret-0123456789ab';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3255));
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
  const R = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'refund'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const login = async (username) => (await post('/api/auth/login', { username, password: '123456' })).data.token;

  // 夹具：一张可介入的订单，挂一笔「已驳回」的退款单，且申请额高于剩余可退额度
  const order = db.state.orders.find((o) => ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)
    && Number(o.payAmount) > 40 && !['APPLIED', 'APPROVED'].includes(o.refundStatus)
    && !db.state.platformTickets.some((t) => t.orderId === o.id));
  if (!order) { console.log('SKIP | 没有可构造超额判退的订单'); process.exit(0); }
  const remaining = R.remainingRefundable(order);
  const overAmount = Math.round((remaining + 20) * 100) / 100;
  const nowStr = new Date().toISOString().slice(0, 19).replace('T', ' ');
  db.state.refunds.push({
    id: db.nextId('refunds'), refundNo: `ROVER${Date.now() % 1000000}`, orderId: order.id, orderNo: order.orderNo,
    userId: order.userId, merchantId: order.merchantId, kind: 'PARTIAL', amount: overAmount,
    reason: '夹具：申请额高于剩余额度', status: 'REJECTED', auditRemark: '商家已驳回',
    applyTime: nowStr, auditTime: nowStr, refundTime: null, createdAt: nowStr
  });
  order.refundStatus = 'REJECTED';
  const buyer = db.state.users.find((u) => u.id === order.userId);
  const bt = await login(buyer.username);
  const at = await login('admin');
  console.log(`      订单=${order.orderNo} 剩余可退=¥${remaining.toFixed(2)} 驳回退款单申请额=¥${overAmount.toFixed(2)}`);

  const opened = await post('/api/platform-tickets', { orderNo: order.orderNo, type: 'REFUND_REJECTED', reason: '商家无理由驳回，请平台核实判退' }, bt);
  const ticket = opened.data || {};
  check('1 超额场景的介入工单可受理（REFUND_REJECTED 识别成立）',
    opened.code === 200 && ticket.ticketNo, `${opened.code} ${opened.message || ''}｜工单=${ticket.ticketNo || '-'}`);
  if (!ticket.ticketNo) { console.log(`合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`); process.exit(1); }

  const flowBefore = db.state.payments.filter((p) => p.orderId === order.id && Number(p.refundAmount) > 0).length;
  const handled = await post(`/api/admin/platform-tickets/${ticket.ticketNo}/handle`,
    { action: 'REFUND', remark: '平台核实商家驳回无据，判退' }, at);
  check('2 判退金额超出剩余额度时被拒赔并指路「责令商家处理」（不再静默缩额结案）',
    handled.code !== 200 && /责令商家处理/.test(String(handled.message || '')),
    `${handled.code} ${(handled.message || '').slice(0, 60)}`);
  const t2 = db.state.platformTickets.find((x) => x.ticketNo === ticket.ticketNo) || {};
  check('3 被拒后工单没有标记为已退款结案（仍待人工处置）',
    t2.status !== 'RESOLVED_REFUND', `status=${t2.status}`);
  const flowAfter = db.state.payments.filter((p) => p.orderId === order.id && Number(p.refundAmount) > 0).length;
  check('4 被拒这一步没有产生任何出金流水', flowAfter === flowBefore, `流水 ${flowBefore}→${flowAfter}`);

  // 5) 把申请额降到剩余额度以内，同一工单应当正常判退（证明这条门是精确的，不是一刀切）
  const refundRow = db.state.refunds.filter((r) => r.orderId === order.id && r.status === 'REJECTED').pop();
  refundRow.amount = Math.round(remaining * 100) / 100;
  order.refundStatus = 'REJECTED';
  const handled2 = await post(`/api/admin/platform-tickets/${ticket.ticketNo}/handle`,
    { action: 'REFUND', remark: '按剩余额度判退' }, at);
  const t3 = db.state.platformTickets.find((x) => x.ticketNo === ticket.ticketNo) || {};
  check('5 金额回到额度内即正常判退结案（门只拦超额）',
    handled2.code === 200 && t3.status === 'RESOLVED_REFUND',
    `${handled2.code} status=${t3.status}｜${(handled2.message || '').slice(0, 50)}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
