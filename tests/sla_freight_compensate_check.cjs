'use strict';
/**
 * SLA「超时必赔」退运费回归测试（镜像端）
 *
 * 覆盖本轮修复：
 *   1) 退运费必须走 R.compensate 内核（正额 REFUNDED 补偿单 + 用户到账通知 + 订单赔付额累计），
 *      旧实现只插一条负额 payment，用户拿不到钱也收不到通知；
 *   2) 告警去重与赔付去重必须解耦（历史/种子里已存在 PENDING 告警的单也要能赔付）；
 *   3) 两个扫描端点（/sla/scan 与 /sla-alerts/scan）必须同一内核，谁先跑都不能独占；
 *   4) 重复扫描不得二次赔付；
 *   5) 免运费单（freightAmount=0）软超时改发补偿券，且与硬超时档券码分档、互不侵占幂等闸门。
 *
 * 用法：node tests/sla_freight_compensate_check.cjs
 * 原理：store 是模块单例，先在隔离空目录起服务，再直接改内存里那条订单造「在途且已超期、
 *       运费>0」的前置，然后打真实 HTTP 扫描接口——不碰任何真实演示数据。
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'sla-check-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'sla-check-secret-0123456789abcdef';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3154));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const B = `http://127.0.0.1:${process.env.PORT}`;

let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  // SERVER_ENTRY 指向一份「改动前副本」时可复现修复前行为（默认跑当前工作树）
  const SVR_ENTRY = process.env.SERVER_ENTRY || path.resolve(__dirname, '..', 'web-preview', 'server.js');
  const SVR_ROOT = path.dirname(SVR_ENTRY);
  require(SVR_ENTRY);
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.join(SVR_ROOT, 'lib', 'store'));
  const U = require(path.join(SVR_ROOT, 'lib', 'util'));

  // 造前置：挑一张有支付流水的单，改成「在途 + 超预计送达 3000 分钟 + 运费 6 元」
  const o = db.state.orders.find((x) => db.state.payments.some((p) => p.orderId === x.id && p.status === 'SUCCESS'));
  o.status = 'SHIPPED';
  o.freightAmount = 6;
  o.payAmount = 60;
  o.partialRefundAmount = 0;
  o.compensateAmount = 0;
  delete o.slaFreightState;
  o.expectedArrivalTime = U.fmt(Date.now() - 3000 * 60e3);
  db.state.slaAlerts = db.state.slaAlerts.filter((a) => a.orderId !== o.id);
  db.state.payments = db.state.payments.filter((p) => !(p.orderId === o.id && String(p.payNo || '').startsWith('COMP')));
  db.state.notifications = db.state.notifications.filter((n) => !/^SLA_(COMPENSATE|ALERT):/.test(String(n.bizNo || ''))
    && !String(n.bizNo || '').startsWith('SLA_COUPON:'));
  db.state.userCoupons = db.state.userCoupons.filter((c) => !String(c.couponCode || '').startsWith(`SLA-${o.id}-`));
  const buyer = db.state.users.find((u) => u.id === o.userId);

  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());
  const at = (await post('/api/auth/login', { username: 'admin', password: '123456' })).data.token;
  const bt = (await post('/api/auth/login', { username: buyer.username, password: '123456' })).data.token;
  const mt = (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token;

  // —— 走「不赔用户」的那个旧端点，验证两个端点已共用同一内核 ——
  const created = await post('/api/admin/sla-alerts/scan', {}, at);
  check('1 扫描建告警', created.data === 1, `新建=${JSON.stringify(created.data)} 订单=${o.orderNo}`);

  const comp = db.state.payments.filter((p) => p.orderId === o.id && String(p.payNo || '').startsWith('COMP'));
  check('2 赔付走真内核（正额 + REFUNDED + refundAmount）',
    comp.length === 1 && comp[0].amount === 6 && comp[0].status === 'REFUNDED' && comp[0].refundAmount === 6,
    comp.length ? JSON.stringify({ amt: comp[0].amount, st: comp[0].status, refund: comp[0].refundAmount, ch: comp[0].channel }) : '无补偿流水');
  const ro = db.state.orders.find((x) => x.id === o.id);
  check('3 订单累计赔付额', Number(ro.compensateAmount) === 6 && ro.slaFreightState === 'DONE',
    `compensateAmount=${ro.compensateAmount} state=${ro.slaFreightState}`);

  const nu = ((await get('/api/notifications?page=1&size=50', bt)).data);
  const pay = (nu.records || nu || []).filter((n) => String(n.bizNo || '').startsWith('SLA_COMPENSATE:'));
  check('4 用户收到「配送费已退回」到账通知', pay.length === 1 && /¥6/.test(pay[0].content),
    pay.length ? `「${pay[0].title}」${pay[0].content.slice(0, 40)}…` : '无通知');
  const coupon = (nu.records || nu || []).filter((n) => String(n.bizNo || '').startsWith('SLA_COUPON:'));
  check('5 硬超时（3000 分钟 > 品类承诺）追加补偿券通知', coupon.length === 1,
    coupon.length ? `「${coupon[0].title}」` : '无券通知');
  check('6 补偿券真挂在模板上', db.state.userCoupons.some((c) => String(c.couponCode || '').startsWith(`SLA-${o.id}-`)
    && db.state.couponTemplates.some((t) => t.id === c.templateId)));

  const nm = ((await get('/api/notifications?page=1&size=50', mt)).data);
  check('7 商家收到催办（合并前只有另一个端点会发）',
    (nm.records || nm || []).some((n) => String(n.bizNo || '').startsWith('SLA_ALERT:')), '缺催办则说明端点未共用内核');

  const cs = (await get('/api/merchant/fulfillment/cost-summary?days=90', mt)).data || {};
  check('8 赔付计入商家履约成本', Number(cs.compensationCost || 0) >= 6, `compensationCost=${cs.compensationCost}`);

  // —— 幂等：再扫两次不得重复赔 ——
  await post('/api/admin/sla/scan', {}, at);
  await post('/api/admin/sla-alerts/scan', {}, at);
  const comp2 = db.state.payments.filter((p) => p.orderId === o.id && String(p.payNo || '').startsWith('COMP'));
  check('9 重复扫描不二次赔付（告警去重与赔付去重已解耦且各自幂等）',
    comp2.length === 1, `COMP 流水 ${comp2.length} 条`);
  check('10 告警不重复建', db.state.slaAlerts.filter((a) => a.orderId === o.id).length === 1);

  // —— 免运费单（满 49 免运费 → freightAmount=0）软超时：退运费档无额可退，必须改发补偿券 ——
  const o2 = db.state.orders.find((x) => x.id !== o.id
    && db.state.payments.some((p) => p.orderId === x.id && p.status === 'SUCCESS'));
  const buyer2 = db.state.users.find((u) => u.id === o2.userId);
  o2.status = 'SHIPPED';
  o2.freightAmount = 0;
  o2.payAmount = 60;
  o2.partialRefundAmount = 0;
  o2.compensateAmount = 0;
  delete o2.slaFreightState;
  o2.expectedArrivalTime = U.fmt(Date.now() - 200 * 60e3); // 软超时：200 分钟 < 最短承诺时效 12h，不触发硬超时档
  db.state.slaAlerts = db.state.slaAlerts.filter((a) => a.orderId !== o2.id);
  db.state.userCoupons = db.state.userCoupons.filter((c) => !String(c.couponCode || '').startsWith(`SLAFF-${o2.id}-`)
    && !String(c.couponCode || '').startsWith(`SLA-${o2.id}-`));
  db.state.notifications = db.state.notifications.filter((n) => !/:(${o2.id})$/.test(String(n.bizNo || '')));
  const b2t = (await post('/api/auth/login', { username: buyer2.username, password: '123456' })).data.token;

  await post('/api/admin/sla-alerts/scan', {}, at);
  const ffCoupons = db.state.userCoupons.filter((c) => String(c.couponCode || '').startsWith(`SLAFF-${o2.id}-`));
  const ffPay = db.state.payments.filter((p) => p.orderId === o2.id && String(p.payNo || '').startsWith('COMP'));
  const nu2 = (await get('/api/notifications?page=1&size=50', b2t)).data;
  // 按 bizNo 精确判存：同一买家可能还持有别的免运费超时单（种子锚单 FDEMO0001SHIP），
  // 用前缀过滤会把它们一并算进来，误判成重复发。
  const ffNotice = (nu2.records || nu2 || []).filter((n) => String(n.bizNo || '') === `SLA_FREEFREIGHT_COMP:${o2.id}`);
  check('11 免运费软超时改赔补偿券（一张券 + 一条到账通知 + 无退款流水）',
    ffCoupons.length === 1 && ffNotice.length === 1 && ffPay.length === 0 && !o2.slaFreightState,
    `券=${ffCoupons.length} 通知=${ffNotice.length ? ffNotice[0].title : '无'} 退款流水=${ffPay.length} state=${o2.slaFreightState}`);
  check('12 免运费补偿券挂在真实模板上（不造 T30 那类无主券）',
    ffCoupons.length === 1 && db.state.couponTemplates.some((t) => t.id === ffCoupons[0].templateId
      && t.templateCode === 'SLA_TIMEOUT_COMP'));
  check('13 有运费单不叠免运费券（两档按运费有无互斥）',
    !db.state.userCoupons.some((c) => String(c.couponCode || '').startsWith(`SLAFF-${o.id}-`)));

  await post('/api/admin/sla/scan', {}, at);
  check('14 重复扫描不二次发免运费补偿券',
    db.state.userCoupons.filter((c) => String(c.couponCode || '').startsWith(`SLAFF-${o2.id}-`)).length === 1);

  // 免运费单继续拖到硬超时：已发的免运费券不能被 SLA- 档挡住（券码分档不互斥）
  o2.expectedArrivalTime = U.fmt(Date.now() - 3000 * 60e3);
  await post('/api/admin/sla/scan', {}, at);
  const hardCoupons = db.state.userCoupons.filter((c) => String(c.couponCode || '').startsWith(`SLA-${o2.id}-`));
  check('15 免运费单硬超时两档并存（SLAFF- 与 SLA- 券码分档，先发不挡后发）',
    hardCoupons.length === 1
    && db.state.userCoupons.filter((c) => String(c.couponCode || '').startsWith(`SLAFF-${o2.id}-`)).length === 1,
    `硬超时券=${hardCoupons.length} 免运费券=1`);

  // 16 硬超时门槛按明细新鲜度取：纯叶菜单是 12 小时，不是被 Math.max(24, …) 地板抬到的 24 小时。
  //    镜像那层地板把 FRESH 档整块吃掉——最常见的果蔬单要超时满一天才发补偿券，分品类承诺形同不存在。
  const o3 = db.state.orders.find((x) => x.id !== o.id && x.id !== o2.id
    && db.state.payments.some((p) => p.orderId === x.id && p.status === 'SUCCESS')
    && db.state.orderItems.filter((i) => i.orderId === x.id).length > 0
    && db.state.orderItems.filter((i) => i.orderId === x.id).every((i) => i.freshnessLevel === 'FRESH'));
  if (o3) {
    o3.status = 'SHIPPED';
    o3.freightAmount = 8;
    o3.partialRefundAmount = 0;
    o3.compensateAmount = 0;
    o3.payAmount = Math.max(Number(o3.payAmount || 0), 60);
    delete o3.slaFreightState;
    o3.expectedArrivalTime = U.fmt(Date.now() - 13 * 3600e3); // 13 小时：> 12h 承诺且 < 24h 旧地板
    db.state.slaAlerts = db.state.slaAlerts.filter((a) => a.orderId !== o3.id);
    db.state.userCoupons = db.state.userCoupons.filter((c) => !String(c.couponCode || '').startsWith(`SLA-${o3.id}-`));
    await post('/api/admin/sla/scan', {}, at);
    const c3 = db.state.userCoupons.filter((c) => String(c.couponCode || '').startsWith(`SLA-${o3.id}-`));
    check('16 纯叶菜(FRESH)单超时 13 小时即发硬超时补偿券（门槛 12h，无 24h 地板）',
      c3.length === 1, `券=${c3.length} 明细=${db.state.orderItems.filter((i) => i.orderId === o3.id).map((i) => i.freshnessLevel).join('/')}`);
  } else {
    check('16 纯叶菜(FRESH)单超时 13 小时即发硬超时补偿券', false, '种子里没有「全部明细为 FRESH」的可赔付订单');
  }

  // 17~19 判存改用不可变到账凭据：瞬时失败必须下一轮自动重试，不能被可改写字段永久钉死。
  const o4 = db.state.orders.find((x) => ![o.id, o2.id, o3 && o3.id].filter(Boolean).includes(x.id)
    && db.state.payments.some((p) => p.orderId === x.id && p.status === 'SUCCESS')
    && !db.state.notifications.some((n) => n.bizNo === `SLA_COMPENSATE:${x.id}`));
  if (o4) {
    o4.status = 'SHIPPED';
    o4.freightAmount = 6;
    o4.partialRefundAmount = 0;
    o4.compensateAmount = 0;
    o4.payAmount = Math.max(Number(o4.payAmount || 0), 50);
    delete o4.slaFreightState;
    o4.expectedArrivalTime = U.fmt(Date.now() - 90 * 60e3);
    db.state.slaAlerts = db.state.slaAlerts.filter((a) => a.orderId !== o4.id);
    const R = require(path.join(SVR_ROOT, 'lib', 'refund'));
    const realCompensate = R.compensate;
    R.compensate = () => { throw new Error('支付宝网关连接超时（模拟瞬时故障）'); };
    await post('/api/admin/sla/scan', {}, at);
    const stateAfterTransient = o4.slaFreightState;
    const proofAfterTransient = db.state.notifications.filter((n) => n.bizNo === `SLA_COMPENSATE:${o4.id}`).length;
    R.compensate = realCompensate;
    check('17 瞬时失败的赔付不永久标记跳过（RETRY，与 Java 按 bizNo 判存同口径）',
      stateAfterTransient === 'RETRY' && proofAfterTransient === 0,
      `state=${stateAfterTransient || '(无)'} 凭据=${proofAfterTransient}`);
    await post('/api/admin/sla/scan', {}, at);
    const proofAfterRetry = db.state.notifications.filter((n) => n.bizNo === `SLA_COMPENSATE:${o4.id}`).length;
    check('18 下一轮扫描自动补齐这笔「晚到必赔」',
      proofAfterRetry === 1 && o4.slaFreightState === 'DONE',
      `state=${o4.slaFreightState} 凭据=${proofAfterRetry}`);
    await post('/api/admin/sla/scan', {}, at);
    const flowCount = db.state.payments.filter((p) => p.orderId === o4.id && String(p.payNo || '').startsWith('COMP')).length;
    check('19 继续重扫不二次出金（不可变凭据同样兜住幂等）',
      flowCount === 1 && db.state.notifications.filter((n) => n.bizNo === `SLA_COMPENSATE:${o4.id}`).length === 1,
      `COMP 流水=${flowCount}`);
  } else {
    check('17 瞬时失败的赔付不永久标记跳过', false, '没有可用作瞬时故障对照的订单');
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message, e.stack); process.exit(1); });
