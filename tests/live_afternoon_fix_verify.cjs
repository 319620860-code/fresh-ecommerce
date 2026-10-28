'use strict';
/**
 * 线上（WorkBuddy 分享链接）验证 2026-10-25 下午修复。
 * 网关约束：每个请求都要带 sharecode；登录态用 token cookie，不能用 Bearer。
 * 用法（分享码不入库）：
 *   SITE_BASE=https://<host> SHARECODE=<code> node tests/live_afternoon_fix_verify.cjs
 */
const fs = require('fs');
const path = require('path');

const BASE = process.env.SITE_BASE;
const SC = process.env.SHARECODE;
if (!BASE || !SC) {
  console.error('缺少 SITE_BASE / SHARECODE');
  process.exit(2);
}

const jars = new Map();
function jarOf(label) {
  if (!jars.has(label)) jars.set(label, new Map());
  return jars.get(label);
}
function cookieHeader(label) {
  return [...jarOf(label)].map(([k, v]) => `${k}=${v}`).join('; ');
}
function absorb(label, res) {
  const jar = jarOf(label);
  const list = res.headers.getSetCookie ? res.headers.getSetCookie() : [];
  for (const sc of list) {
    const kv = sc.split(';')[0];
    const i = kv.indexOf('=');
    if (i > 0) jar.set(kv.slice(0, i).trim(), kv.slice(i + 1).trim());
  }
}

async function call(label, method, p, body) {
  const sep = p.includes('?') ? '&' : '?';
  const url = BASE + p + sep + 'sharecode=' + encodeURIComponent(SC);
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const ck = cookieHeader(label);
  if (ck) headers.Cookie = ck;
  const res = await fetch(url, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  absorb(label, res);
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch (e) { /* non-json */ }
  return { status: res.status, json, text };
}

let pass = 0;
let fail = 0;
const results = [];
function ok(cond, name, detail = '') {
  results.push({ name, pass: !!cond, detail: String(detail) });
  if (cond) pass++;
  else fail++;
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${detail ? '  — ' + detail : ''}`);
}

async function login(label, username) {
  const r = await call(label, 'POST', '/api/auth/login', { username, password: '123456' });
  const tok = r.json && r.json.data && r.json.data.token;
  if (tok) jarOf(label).set('token', tok);
  ok(!!tok, `${label} 登录`, r.status + ' ' + (r.json && r.json.message));
  return tok;
}

function localEntry() {
  try {
    const html = fs.readFileSync(path.resolve(__dirname, '../web-preview/index.html'), 'utf8');
    return (html.match(/assets\/index-[^"]+\.js/) || [''])[0];
  } catch (e) {
    return '';
  }
}

(async () => {
  console.log('== 线上最新构建确认 ==');
  const home = await call(null, 'GET', '/');
  const entry = (home.text.match(/assets\/index-[^"]+\.js/) || [''])[0];
  const local = localEntry();
  ok(home.status === 200 && !!entry, '线上站点可达', `status=${home.status} entry=${entry}`);
  ok(!!entry && entry === local, '线上入口 bundle 与本地最新构建一致', `live=${entry} local=${local}`);

  console.log('\n== 角色登录 ==');
  await login('user', 'user');
  await login('shop', 'shop');
  await login('admin', 'admin');

  console.log('\n== A1/A2/G1 采购供应商 ==');
  const sup = await call('shop', 'GET', '/api/merchant/suppliers');
  const suppliers = (sup.json && sup.json.data) || [];
  const expired = suppliers.find((s) => s.qualificationStatus === 'EXPIRED');
  const usable = suppliers.find((s) => s.qualificationStatus !== 'EXPIRED');
  ok(!!expired && !!usable, '供应商列表含过期/可用项（状态读取时重算）',
    suppliers.map((s) => `${s.name}:${s.qualificationStatus}`).join(' | '));

  const sugg = await call('shop', 'GET', '/api/stock-alerts/restock-suggestions');
  const rows = (sugg.json && sugg.json.data) || [];
  ok(rows.length > 0 && !rows.some((r) => r.supplierId === (expired && expired.id)),
    '补货建议不默认挂过期供应商', `rows=${rows.length}`);

  if (expired && usable) {
    const rBad = await call('shop', 'POST', '/api/stock-alerts/restock-purchase',
      { productId: rows[0].productId, quantity: 5, supplierId: expired.id });
    ok(rBad.json && rBad.json.code !== 200 && /过期/.test(rBad.json.message || ''),
      '过期供应商建单被拒', rBad.json && rBad.json.message);

    const rGhost = await call('shop', 'POST', '/api/stock-alerts/restock-purchase',
      { productId: rows[0].productId, quantity: 5, supplierId: 999999 });
    ok(rGhost.json && rGhost.json.code !== 200, '不存在供应商建单被拒', rGhost.json && rGhost.json.message);

    const rOk = await call('shop', 'POST', '/api/stock-alerts/restock-purchase',
      { productId: rows[0].productId, quantity: 5, supplierId: usable.id });
    const po = (rOk.json && rOk.json.data) || {};
    ok(rOk.json && rOk.json.code === 200 && po.supplierId === usable.id,
      '可用供应商建单成功（供改单验证）', po.purchaseNo);
    if (po.id) {
      const upd = await call('shop', 'PUT', `/api/merchant/purchases/${po.id}`,
        { supplierId: usable.id, unitPrice: 9.9 });
      ok(upd.json && upd.json.code === 200 && Number((upd.json.data || {}).unitPrice) === 9.9,
        '待入库单可改供应商/单价', (upd.json && upd.json.message) || '');
      const updBad = await call('shop', 'PUT', `/api/merchant/purchases/${po.id}`,
        { supplierId: expired.id });
      ok(updBad.json && updBad.json.code !== 200 && /过期/.test(updBad.json.message || ''),
        '改单为过期供应商被拒', updBad.json && updBad.json.message);
      const updZero = await call('shop', 'PUT', `/api/merchant/purchases/${po.id}`, { unitPrice: 0 });
      ok(updZero.json && updZero.json.code !== 200, '非法单价被拒', updZero.json && updZero.json.message);
    }
  }

  console.log('\n== F1 领券频控 ==');
  const c1 = await call('user', 'POST', '/api/coupons/claim', { templateId: 987654321 });
  const c2 = await call('user', 'POST', '/api/coupons/claim', { templateId: 987654321 });
  ok(c1.json && c2.json && /不存在|下架/.test(c1.json.message || '') && /不存在|下架/.test(c2.json.message || ''),
    '失败校验连续两次不占用频控窗口', `${c1.json && c1.json.message} / ${c2.json && c2.json.message}`);

  console.log('\n== D1 会员日与复购指标 ==');
  const mi = await call('user', 'GET', '/api/member/info');
  const info = (mi.json && mi.json.data) || {};
  const mine = info.myRepurchase || {};
  ok(Number(mine.windowDays) === 90 && mine.count !== undefined,
    '个人复购次数与 90 天口径下发', JSON.stringify(mine));
  ok(typeof info.isMemberDay === 'boolean' && typeof info.daysToMemberDay === 'number',
    '会员日提醒字段下发', `${info.isMemberDay} / ${info.daysToMemberDay}`);
  const cmp = await call('admin', 'GET', '/api/admin/stats/repurchase-compare?windowDays=90');
  const cp = (cmp.json && cmp.json.data) || {};
  ok(cp.memberRepurchaseRate !== undefined && cp.sampleSize !== undefined && cp.minSampleSize !== undefined,
    '平台复购对比含复购率与样本数', `sample=${cp.sampleSize} min=${cp.minSampleSize} label=${cp.label || ''}`);

  console.log('\n== B1/B2 冷链 ==');
  const cc = await call(null, 'GET', '/api/products/3/cold-chain?limit=100');
  const points = (cc.json && cc.json.data) || [];
  const badPt = points.find((p) => p.status === 'WARN' || p.compliant === false);
  ok(points.length > 0 && points.every((p) => p.zoneMin !== undefined && p.compliant !== undefined),
    '温控曲线点带合规区间与合规标记', `n=${points.length}`);
  if (!badPt) {
    const sim = await call('shop', 'POST', '/api/cold-chain/simulate-breach?productId=3');
    ok(sim.json && sim.json.code === 200, '演示超温采样注入成功（供橙色渲染）', sim.json && sim.json.message);
    const cc2 = await call(null, 'GET', '/api/products/3/cold-chain?limit=100');
    const pts2 = (cc2.json && cc2.json.data) || [];
    ok(pts2.some((p) => p.status === 'WARN' && p.compliant === false),
      '超温采样标记为 WARN/不合规', JSON.stringify(pts2[0] || {}));
  } else {
    ok(badPt.status === 'WARN' && badPt.compliant === false, '已存在 WARN 不合规采样', JSON.stringify(badPt));
  }

  console.log('\n== C1/H1 驳回退款 → 联系平台 ==');
  const od = await call('user', 'GET', '/api/orders/FDEMO0001SHIP');
  let order = (od.json && od.json.data) || {};
  ok(order.orderNo === 'FDEMO0001SHIP' && order.delayMinutes > 0,
    '超时演示单可读取', `delay=${order.delayMinutes} refund=${order.refundStatus}`);
  if (!['APPLIED', 'APPROVED'].includes(order.refundStatus)) {
    await call('user', 'POST', '/api/orders/FDEMO0001SHIP/refund/apply', { reason: '商品到货已变质，申请退款' });
    const rej1 = await call('shop', 'POST', '/api/merchant/orders/FDEMO0001SHIP/refund/audit',
      { approve: false, remark: '请补充外包装与果品照片' });
    ok(rej1.json && rej1.json.code === 200, '商家首次驳回退款', rej1.json && rej1.json.message);
    await call('user', 'POST', '/api/orders/FDEMO0001SHIP/refund/apply', { reason: '已补充照片，果品确实变质' });
    const rej2 = await call('shop', 'POST', '/api/merchant/orders/FDEMO0001SHIP/refund/audit',
      { approve: false, remark: '补充照片仍无法证明到货即变质' });
    ok(rej2.json && rej2.json.code === 200, '商家二次驳回退款', rej2.json && rej2.json.message);
  } else {
    ok(true, '订单已在退款审核态，跳过驳回流程（沿用既有通知）');
  }
  const ns = await call('user', 'GET', '/api/notifications?limit=100');
  const list = (ns.json && ns.json.data) || [];
  const rejects = list.filter((n) => /退款申请已驳回/.test(n.title || ''));
  ok(rejects.length === 1, '同订单多次驳回仅保留 1 条站内信', `n=${rejects.length}`);
  ok(rejects[0] && /补充照片/.test(rejects[0].content || '') && /escalate=1/.test(rejects[0].link || ''),
    '通知为最新理由且带平台介入入口', rejects[0] && rejects[0].content);

  const mineTickets = await call('user', 'GET', '/api/platform-tickets?orderNo=FDEMO0001SHIP');
  let active = ((mineTickets.json && mineTickets.json.data) || [])
    .find((t) => ['PENDING', 'PROCESSING'].includes(t.status));
  if (!active) {
    const tc = await call('user', 'POST', '/api/platform-tickets', {
      orderNo: 'FDEMO0001SHIP',
      type: 'REFUND_REJECTED',
      reason: '商品到货已明显变质，照片已补充，商家仍拒绝退款，请平台核实处理',
      contactPhone: '13800001234'
    });
    active = (tc.json && tc.json.data) || null;
    ok(tc.json && tc.json.code === 200 && !!active,
      '可发起平台介入且服务端核算退款', tc.json && (tc.json.message || (active && active.ticketNo)));
  } else {
    ok(true, '沿用处理中的平台工单', active.ticketNo);
  }
  ok(active && active.refundAmount > 0 && !!active.slaDeadline,
    '工单含退款金额与 SLA 截止', active && `${active.ticketNo} ¥${active.refundAmount} ${active.slaDeadline}`);

  console.log('\n== 汇总 ==');
  fs.writeFileSync(path.resolve(__dirname, '../docs/test-report/live-afternoon-fix.json'),
    JSON.stringify({ base: BASE, entry, results, at: new Date().toISOString() }, null, 2));
  console.log(`\n线上验证：${pass} 通过 / ${fail} 失败`);
  process.exit(fail ? 1 : 0);
})().catch((e) => {
  console.error(e);
  process.exit(2);
});
