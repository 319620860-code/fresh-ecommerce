'use strict';
/**
 * 积分与成长值取整方向回归（P3-3，与 Java 对齐为向下取整）
 *
 * 镜像此前两处用 Math.round：
 *   · 成长值对「累加后的总额」取整（Java 是对本单增量向下取整）——每单可能多发 1 点，
 *     成长值提前跨档就意味着折扣率与积分倍率提前升级，是可正向累积的套利；
 *   · 部分退款按比例回退积分取整向上——回退比参考实现多 1 分，多次部分退款累计可超过实发。
 *
 * 用法：node tests/points_growth_rounding_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'pt-round-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'pt-round-secret-0123456789abcdef';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3235));
for (const k of Object.keys(process.env)) if (k.startsWith('ALIPAY_')) delete process.env[k];

const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  // store 必须和 server 取同一个模块实例，否则改的是另一份内存态（SERVER_ENTRY 指副本时尤其致命）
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

  // 1) 成长值：用一张带小数的待支付单，先建支付单再确认，支付后增量必须是 floor(39.9)=39，不是 round=40
  const anchor = db.state.orders.find((o) => o.status === 'CREATED'
    && Math.abs(o.payAmount - Math.floor(o.payAmount)) > 0.001 && o.payAmount > 10);
  const buyer = anchor && db.state.users.find((u) => u.id === anchor.userId);
  if (!anchor || !buyer) {
    check('1 支付后成长值按增量向下取整', false, '种子里没有带小数的待支付单');
  } else {
    const bt = await login(buyer.username);
    const before = buyer.growth || 0;
    // 锚单的支付态会被 store 的 rearmDemoOrders 按 30 分钟窗口改写，这里强制钉回「待支付 + 无成功流水」，
    // 否则两侧对照会被 rearm 时机干扰（读数变成 0 增量而不是 round/floor 之差）。
    anchor.status = 'CREATED';
    for (const p of db.state.payments.filter((x) => x.orderId === anchor.id)) p.status = 'FAILED';
    const created = await post('/api/payments/create', { orderId: anchor.id }, bt);
    const payNo = (created.data || {}).payNo;
    const paid = payNo ? await post(`/api/payments/${payNo}/confirm`, {}, bt) : created;
    const delta = (buyer.growth || 0) - before;
    const floorV = Math.floor(anchor.payAmount);
    check('1 支付后成长值按「本单增量向下取整」（不是对累加总额 round）',
      paid.code === 200 && anchor.status === 'PAID' && delta === floorV,
      `${anchor.orderNo} 实付=${anchor.payAmount} growth ${before}→${buyer.growth} 增量=${delta} 期望=${floorV} 单态=${anchor.status}｜${paid.message || created.message || ''}`);
  }

  // 2) 部分退款回退积分：把夹具做成「单件商品 × 2 件、无运费无抵扣」，
  //    退 1 件的退款额恰好是实付的 1/2 → 33 分按比例回退：floor=16，round=17（必须取 floor）
  const target = db.state.orders.find((o) => ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)
    && !['APPLIED', 'APPROVED', 'REFUNDED'].includes(o.refundStatus)
    && db.state.orderItems.filter((i) => i.orderId === o.id).length === 1
    && (db.state.orderItems.find((i) => i.orderId === o.id) || {}).quantity >= 2);
  if (!target) {
    check('2 部分退款按比例回退积分向下取整', false, '没有「单商品 × 2 件」的可用订单');
  } else {
    const item = db.state.orderItems.find((i) => i.orderId === target.id);
    target.couponDiscount = 0;
    target.memberDiscount = 0;
    target.pointsDiscount = 0;
    target.pointsUsed = 33;
    target.freightAmount = 0;
    target.totalAmount = item.price * item.quantity;
    target.payAmount = item.price * item.quantity;
    target.partialRefundAmount = 0;
    target.compensateAmount = 0;
    const tBuyer = db.state.users.find((u) => u.id === target.userId);
    const tMer = db.state.users.find((u) => u.id === (db.state.merchants.find((m) => m.id === target.merchantId) || {}).userId);
    const ubt = await login(tBuyer.username);
    const mdt = await login(tMer.username);
    const applied = await post(`/api/orders/${target.orderNo}/refund/apply`, {
      reason: '两件里有一件压坏了，按一件申请部分退款', lines: [{ orderItemId: item.id, quantity: 1 }]
    }, ubt);
    const audited = applied.code === 200
      ? await post(`/api/merchant/orders/${target.orderNo}/refund/audit`, { approve: true, remark: '同意部分退款' }, mdt)
      : { code: 0, message: applied.message };
    const row = (db.state.pointsLogs || []).filter((l) => l.userId === target.userId && /部分退款/.test(String(l.remark || ''))).pop();
    const settled = db.state.refunds.filter((r) => r.orderId === target.id && r.status === 'REFUNDED').pop() || {};
    const back = row ? Math.abs(Number(row.points)) : -1;
    check('2 部分退款（实付一半）回退积分取 floor(33×0.5)=16，round 会给到 17',
      audited.code === 200 && Math.abs(Number(settled.amount || 0) - target.payAmount / 2) < 0.01 && back === 16,
      `${target.orderNo} 实付=¥${target.payAmount} 退款=¥${settled.amount} 回退积分=${back}（floor=16 / round=17）｜${audited.message || applied.message || ''}`);
    check('3 回退额永不超过当初发放的积分', back >= 0 && back <= 33, `回退=${back} 发放=33`);
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
