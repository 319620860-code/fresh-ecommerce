'use strict';
/**
 * 售后「极速赔」必须走退款内核（P2-4，与 Java 同口径）
 *
 * Java：缺重(WEIGHT)走 compensate（不退实物、不回销量）；
 *       其余类型走 applyRefund + auditRefund = 真实部分退款（回退销量/日销、建退款单、记退款件数）。
 * 镜像此前两条都是自己手写 pay.refundAmount：非缺重的那条既不回销量（热销榜与以销定采虚高），
 * 退款件数也不进 refundedQtyByItem（同一件可以再申请一次），并且等于给退款内核留了第二份实现。
 *
 * 用法：node tests/aftersale_fast_refund_kernel_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'fast-kernel-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'fast-kernel-secret-0123456789ab';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3282));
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
  const U = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'util'));
  const R = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'refund'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const login = async (username) => (await post('/api/auth/login', { username, password: '123456' })).data.token;

  const inWindow = (o) => o.status === 'COMPLETED' && o.receiveTime
    && Date.now() - new Date(String(o.receiveTime).replace(' ', 'T')) <= 7 * 864e5;
  const used = new Set();
  const pick = (predicate) => db.state.orders
    .filter((o) => (['SHIPPED', 'DELIVERED'].includes(o.status) || inWindow(o))
      && !used.has(o.id)
      && !['APPLIED', 'APPROVED'].includes(o.refundStatus)
      && !db.state.aftersaleTickets.some((t) => t.orderId === o.id && t.status === 'PENDING'))
    .map((o) => {
      const it = db.state.orderItems.find((i) => i.orderId === o.id
        && predicate(db.state.products.find((p) => p.id === i.productId) || {}));
      return it ? { o, it, p: db.state.products.find((x) => x.id === it.productId) } : null;
    }).filter(Boolean)[0];

  // ── 非缺重：破损件 → 必须建退款单、记件数、回退销量与日销 ──
  const dmg = pick((p) => p.coldChainRequired !== 1 && Number(p.price) <= 45);
  if (!dmg) {
    check('1 极速赔建退款单', false, '没有价格合适（单件 ≤45 元）的常温可申请售后订单');
  } else {
    const { o, it, p } = dmg;
    used.add(o.id);
    p.sales = Math.max(20, p.sales || 0);
    // 日销回退必须命中「支付当日」那一行（T21 同口径），不是今天
    const statDate = U.fmtDate(new Date(String(o.payTime || o.createdAt).replace(' ', 'T')).getTime());
    if (!db.state.salesDaily.some((r) => r.productId === p.id && r.statDate === statDate)) {
      db.state.salesDaily.push({
        id: db.nextId('salesDaily'), productId: p.id, merchantId: p.merchantId,
        statDate, qty: 5, amount: U.round2(p.price * 5)
      });
    }
    const day = db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === statDate);
    const salesBefore = p.sales; const dayQtyBefore = day.qty;
    const bt = await login((db.state.users.find((u) => u.id === o.userId) || {}).username);
    const applied = await post('/api/aftersale/apply', {
      orderNo: o.orderNo, orderItemId: it.id, quantity: 1, type: 'DAMAGE',
      reason: '外包装压破，里面一盒已经漏汁，凭证齐全请极速处理', evidenceUrls: ['/api/aftersale/evidence/d1.jpg']
    }, bt);
    const t = applied.data || {};
    const refundRow = db.state.refunds.filter((x) => x.orderId === o.id && x.status === 'REFUNDED').pop();
    check('1 极速赔建出真实退款单（kind=PARTIAL，不再是只有两笔钱的裸手写）',
      applied.code === 200 && t.status === 'REFUNDED' && t.autoApproved === 1
      && !!refundRow && refundRow.kind === 'PARTIAL',
      `${applied.code} 工单=${t.status} 退款单=${refundRow ? refundRow.kind + '/' + refundRow.status : '无'}｜${(t.handleRemark || '').slice(0, 40)}`);
    check('2 退款件数入账（refundedQtyByItem 能查到本行已退）',
      (R.refundedQtyByItem(o.id)[it.id] || 0) === 1,
      `已退件数=${R.refundedQtyByItem(o.id)[it.id] || 0} / 行件数=${it.quantity}`);
    check('3 商品销量与当日日销同步回退（热销榜与以销定采不再虚高）',
      p.sales === salesBefore - 1 && day.qty === dayQtyBefore - 1,
      `支付日=${statDate} sales ${salesBefore}→${p.sales}｜日销 ${dayQtyBefore}→${day.qty}`);
    check('4 出金只有一次（Σ支付流水退款额 = 工单赔付额）',
      Math.abs(db.state.payments.filter((x) => x.orderId === o.id)
        .reduce((s, x) => s + (Number(x.refundAmount) || 0), 0) - Number(t.applyAmount)) < 0.01,
      `工单=¥${t.applyAmount} 流水合计=¥${db.state.payments.filter((x) => x.orderId === o.id).reduce((s, x) => s + (Number(x.refundAmount) || 0), 0).toFixed(2)}`);
    // 退款件数已入账 → 按件数封顶的「退款申请」链路必须能看见这笔占用（旧手写版看不见）
    const byRefund = await post(`/api/orders/${o.orderNo}/refund/apply`, {
      reason: '按整行件数申请退款，应因已退 1 件而被限件',
      lines: [{ orderItemId: it.id, quantity: it.quantity }]
    }, bt);
    check('5 退过的件数被退款申请链路认账（按行限件生效）',
      it.quantity > 1
        ? (byRefund.code !== 200 && /最多可退/.test(String(byRefund.message || '')))
        : byRefund.code !== 200,
      `行件数=${it.quantity} 第二次申请=${byRefund.code} ${(byRefund.message || '').slice(0, 40)}`);
  }

  // ── 缺重：实物没退，销量不能回退，但出金要由内核统一做 ──
  const wt = pick((p) => p.specWeight > 0 && Number(p.price) <= 45);
  if (wt) {
    const { o, it, p } = wt;
    used.add(o.id);
    p.sales = Math.max(20, p.sales || 0);
    const salesBefore = p.sales;
    const bt2 = await login((db.state.users.find((u) => u.id === o.userId) || {}).username);
    const r = await post('/api/aftersale/apply', {
      orderNo: o.orderNo, orderItemId: it.id, quantity: 1, type: 'WEIGHT',
      reason: '电子秤实测明显低于标重，要求按缺口补差', actualWeight: Math.round(p.specWeight * 0.6),
      evidenceUrls: ['/api/aftersale/evidence/w1.jpg']
    }, bt2);
    const t2 = r.data || {};
    const compRows = db.state.payments.filter((x) => x.orderId === o.id && String(x.payNo || '').startsWith('COMP'));
    check('6 缺重补差仍不回退销量（实物未退，与 Java 一致）',
      r.code === 200 && Number(t2.refundDiff) > 0 && p.sales === salesBefore,
      `${r.code} 补差=¥${t2.refundDiff} sales ${salesBefore}→${p.sales}`);
    check('7 缺重补差走 compensate 内核（统一 COMP 流水，含出金与发票红冲）',
      compRows.length === 1 && !!t2.refundNo && String(t2.refundNo).startsWith('RC'),
      `COMP 流水=${compRows.length} 退款号=${t2.refundNo || '无'}`);
  } else {
    console.log('SKIP | 没有带标重商品的在途订单，缺重对照未跑');
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
