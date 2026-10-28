'use strict';
/**
 * 用户旅程回归（Journey Regression）
 * 把真实用户报障的 bug 模式固化为断言，从「产品预期」出发而非「实现现状」。
 * 覆盖：发票全链路通知 / 通知链接合法性 / 券状态契约 / 会员成长闭环 /
 *       无地址下单闭环文案 / 部署持久化契约 / 促销场次结构 / 列表接口幂等
 * 用法: node tests/journey_regression.cjs [baseUrl]   （建议跑在干净种子库上）
 */
const fs = require('fs');
const path = require('path');
const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:8081';

let PASS = 0, FAIL = 0;
const failures = [];
function ok(cond, name, extra = '') {
  if (cond) { PASS++; console.log('  \u2714 ' + name); }
  else { FAIL++; failures.push(name); console.log('  \u2718 ' + name + (extra ? '  — ' + extra : '')); }
}
async function api(method, p, { body, token } = {}) {
  const h = {};
  if (token) h.Authorization = 'Bearer ' + token;
  if (body !== undefined) h['Content-Type'] = 'application/json';
  const res = await fetch(BASE + p, { method, headers: h, body: body !== undefined ? JSON.stringify(body) : undefined });
  let json = null;
  try { json = await res.json(); } catch { /* noop */ }
  // 下单频控自适应：同一个闸门有两种文案，都要重试
  //   「下单过于频繁，请 N 秒后再试」        —— 无待支付单时（OrderServiceImpl.java:241）
  //   「你刚刚已提交成功，订单 X 待支付… 」 —— 上一单仍待支付时（OrderServiceImpl.java:238、order.js:144）
  if (json && json.code !== 200 && /频繁|秒后再试|刚刚已提交成功/.test(json.message || '') && method === 'POST' && /orders$/.test(p)) {
    await new Promise((r) => setTimeout(r, 11000));
    const res2 = await fetch(BASE + p, { method, headers: h, body: body !== undefined ? JSON.stringify(body) : undefined });
    try { json = await res2.json(); } catch { /* noop */ }
  }
  return { status: res.status, json };
}
const listOf = (d) => (Array.isArray(d) ? d : (d && d.records) || []);

/* 前端真实路由（与 router/index.js 同步，路由变更时需同步维护） */
const EXACT_ROUTES = new Set([
  '/home', '/profile', '/products', '/promotion', '/cart', '/order/confirm', '/orders', '/invoices', '/login',
  '/admin/dashboard', '/admin/users', '/admin/merchants', '/admin/stock-alerts', '/admin/analytics', '/admin/finance', '/admin/coupons',
  '/merchant/dashboard', '/merchant/products', '/merchant/marketing-templates', '/merchant/orders', '/merchant/funds',
  '/merchant/cold-chain', '/merchant/stock-alerts', '/merchant/sla-alerts', '/merchant/sales-forecast', '/merchant/dynamic-pricing',
  '/merchant/activity-recommend', '/merchant/activity-recommend/detail', '/merchant/activity-mine',
  '/merchant/reviews', '/merchant/purchases', '/merchant/suppliers', '/merchant/stock-logs'
]);
const PATTERN_ROUTES = [/^\/order\/[^/]+$/, /^\/product\/[^/]+$/];
function linkIsValid(link) {
  if (!link || typeof link !== 'string') return false;
  const pathname = link.split('?')[0];
  if (EXACT_ROUTES.has(pathname)) return true;
  return PATTERN_ROUTES.some((re) => re.test(pathname));
}

(async () => {
  /* ========== 登录 ========== */
  console.log('\n== J0 准备 ==');
  const ul = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
  const al = await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } });
  const sl = await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } });
  const UT = ul.json.data.token, AT = al.json.data.token, ST = sl.json.data.token;
  const UID = ul.json.data.user.id;
  ok(!!UT && !!AT && !!ST, '三角色登录');
  await api('PUT', '/api/notifications/read-all', { token: UT });
  await api('PUT', '/api/notifications/read-all', { token: AT });

  /* ========== J1 发票全链路（报障：开票无通知、发票本体不可见） ========== */
  console.log('\n== J1 发票全链路（申请→admin通知→开票→用户通知→可查） ==');
  {
    const od = await api('GET', '/api/orders?page=1&size=50', { token: UT });
    const myInv = await api('GET', '/api/invoices/my', { token: UT });
    const invoiced = new Set(listOf(myInv.json.data).filter((i) => i.status !== 'CANCELLED').map((i) => i.orderId));
    const unpaid = (o) => ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status) && !invoiced.has(o.id);
    let target = listOf(od.json.data).find(unpaid);
    if (!target) {
      /* 数据耗尽兜底：测试账号的可开票订单被历史轮次消耗完时，自动补一单并支付 */
      const ad = listOf((await api('GET', '/api/addresses', { token: UT })).json.data);
      const ps = await api('GET', '/api/products?page=1&size=5', { token: UT });
      const p = listOf(ps.json.data)[0];
      if (ad.length && p) {
        const nod = await api('POST', '/api/orders', { token: UT, body: { addressId: ad[0].id, productId: p.id, quantity: 1 } });
        if (nod.json.code === 200 && nod.json.data) {
          const pc = await api('POST', '/api/payments/create', { token: UT, body: { orderId: nod.json.data.id } });
          if (pc.json.code === 200 && pc.json.data) {
            await api('POST', `/api/payments/${pc.json.data.payNo}/confirm`, { token: UT, body: {} });
          }
        }
      }
      const od2 = await api('GET', '/api/orders?page=1&size=50', { token: UT });
      target = listOf(od2.json.data).find(unpaid);
    }
    ok(!!target, 'J1.1 存在可开票订单');
    if (target) {
      const ap = await api('POST', '/api/invoices', { token: UT, body: { orderNo: target.orderNo, type: 'COMPANY', title: '旅程回归公司', taxNo: '91510100JRNY0001', email: 'j@fresh.local' } });
      ok(ap.json.code === 200 && ap.json.data.status === 'APPLIED', 'J1.2 申请开票成功');
      const invId = ap.json.data.id;
      const aN = listOf((await api('GET', '/api/notifications', { token: AT })).json.data);
      ok(aN.some((x) => x.type === 'INVOICE' && x.title === '新发票待开具' && x.link === '/admin/finance'), 'J1.3 admin 收到待开票通知且链接正确');
      const is = await api('POST', `/api/admin/invoices/${invId}/issue`, { token: AT });
      ok(is.json.code === 200 && is.json.data.status === 'ISSUED' && is.json.data.invoiceNo, 'J1.4 开票成功有发票号');
      const uN = listOf((await api('GET', '/api/notifications', { token: UT })).json.data);
      ok(uN.some((x) => x.type === 'INVOICE' && x.title === '发票已开具' && x.link === '/invoices'), 'J1.5 用户收到已开票通知且链接正确');
      const my2 = await api('GET', '/api/invoices/my', { token: UT });
      ok(listOf(my2.json.data).some((i) => i.id === invId && i.status === 'ISSUED' && i.invoiceNo), 'J1.6 我的发票列表可见 ISSUED（前端据此显示查看发票按钮）');
      const dup = await api('POST', '/api/invoices', { token: UT, body: { orderNo: target.orderNo, type: 'PERSONAL', title: '张三' } });
      ok(dup.json.code !== 200, 'J1.7 同订单重复申请被拒');
    }
  }

  /* ========== J2 通知链接合法性（报障：点通知跳错页/不高亮） ========== */
  console.log('\n== J2 全量通知链接必须命中前端路由 ==');
  {
    for (const [who, tk] of [['user', UT], ['admin', AT], ['shop', ST]]) {
      const notes = listOf((await api('GET', '/api/notifications', { token: tk })).json.data);
      const bad = notes.filter((n) => !linkIsValid(n.link));
      ok(bad.length === 0, `J2.${who} ${notes.length} 条通知链接全部合法`, bad.map((b) => b.link).join(','));
    }
  }

  /* ========== J3 券状态契约（报障：已领券按钮仍可点） ========== */
  console.log('\n== J3 领券中心状态契约 ==');
  {
    /* 注册一个真正的普通会员（growth=0, level 1）用于锁定券断言；
       种子 user 成长值 600 已是银卡，不能当「普通会员」用 */
    const regU = 'jny_n_' + Date.now().toString(36);
    await api('POST', '/api/auth/register', { body: { username: regU, password: 'test123456', nickname: '等级断言员' } });
    const nt0 = await api('POST', '/api/auth/login', { body: { username: regU, password: 'test123456' } });
    const NT = nt0.json.data && nt0.json.data.token;
    ok(!!NT, 'J3.0 新注册普通会员可登录');
    const clN = listOf((await api('GET', '/api/coupons/claimable', { token: NT })).json.data);
    const lockedN = clN.find((t) => t.memberLevelId > 0);
    ok(lockedN && lockedN.levelLocked === true, 'J3.2 普通会员对专属券 levelLocked=true');
    if (lockedN) {
      const lc = await api('POST', '/api/coupons/claim', { token: NT, body: { templateId: lockedN.id } });
      ok(lc.json.code !== 200, 'J3.6 专属券低等级领取被拒');
    }
    const cl = await api('GET', '/api/coupons/claimable', { token: UT });
    const list = listOf(cl.json.data);
    ok(list.length > 0 && list.every((t) => 'claimedByMe' in t && 'levelLocked' in t && 'claimableLeft' in t), 'J3.1 claimable 返回 claimedByMe/levelLocked/claimableLeft');
    const locked = list.find((t) => t.memberLevelId > 0);
    const claimable = list.find((t) => !t.levelLocked && t.claimableLeft > 0);
    if (claimable) {
      const c1 = await api('POST', '/api/coupons/claim', { token: UT, body: { templateId: claimable.id } });
      ok(c1.json.code === 200, 'J3.3 领取成功');
      const cl2 = await api('GET', '/api/coupons/claimable', { token: UT });
      const after = listOf(cl2.json.data).find((t) => t.id === claimable.id);
      ok(after && after.claimedByMe === claimable.claimedByMe + 1, 'J3.4 领取后 claimedByMe 自增（前端据此置灰「已领取」）');
      if (claimable.perLimit && after.claimedByMe >= claimable.perLimit) {
        ok(after.claimableLeft === 0, 'J3.5 达限领上限后 claimableLeft=0');
      }
    }
  }

  /* ========== J4 会员成长闭环（报障：所有人永远普通会员） ========== */
  console.log('\n== J4 支付后成长值增长 ==');
  {
    const mi1 = await api('GET', '/api/member/info', { token: UT });
    const g1 = mi1.json.data.growth;
    const ad = listOf((await api('GET', '/api/addresses', { token: UT })).json.data);
    const ps = await api('GET', '/api/products?page=1&size=5', { token: UT });
    const p = listOf(ps.json.data)[0];
    if (ad.length && p) {
      const od = await api('POST', '/api/orders', { token: UT, body: { addressId: ad[0].id, productId: p.id, quantity: 1 } });
      ok(od.json.code === 200, 'J4.1 下单成功');
      if (od.json.code !== 200 || !od.json.data) {
        ok(false, 'J4 后续步骤', '下单失败：' + (od.json.message || '未知') + '，跳过本节');
      } else {
      const orderId = od.json.data.id;
      const pc = await api('POST', '/api/payments/create', { token: UT, body: { orderId } });
      ok(pc.json.code === 200, 'J4.2 创建支付单');
      const pay = await api('POST', `/api/payments/${pc.json.data.payNo}/confirm`, { token: UT, body: {} });
      ok(pay.json.code === 200, 'J4.3 确认支付成功');
      const mi2 = await api('GET', '/api/member/info', { token: UT });
      ok(mi2.json.data.growth >= g1 + Math.round(Number(od.json.data.payAmount)) - 0.01, `J4.3 成长值 ${g1} → ${mi2.json.data.growth} 增加`);
      }
    } else {
      ok(false, 'J4 前置条件不足（无地址或无商品）');
    }
  }

  /* ========== J5 无地址下单闭环（报障：提示后跳转断链） ========== */
  console.log('\n== J5 无地址用户下单报错文案可指导 ==');
  {
    const uname = 'jny_' + Date.now().toString(36);
    const reg = await api('POST', '/api/auth/register', { body: { username: uname, password: 'test123456', nickname: '旅程新用户' } });
    /* register 返回 data=新用户 id，不带 token，需再登录 */
    const lg = await api('POST', '/api/auth/login', { body: { username: uname, password: 'test123456' } });
    const nt = reg.json.code === 200 && lg.json.code === 200 ? lg.json.data.token : null;
    if (!nt) { ok(false, 'J5.0 注册新用户失败 ' + JSON.stringify(reg.json).slice(0, 80)); }
    else {
      const ad = await api('GET', '/api/addresses', { token: nt });
      ok(listOf(ad.json.data).length === 0, 'J5.1 新用户无地址');
      const od = await api('POST', '/api/orders', { token: nt, body: { addressId: null, productId: 1, quantity: 1 } });
      ok(od.json.code !== 200 && /地址/.test(od.json.message || ''), `J5.2 无地址下单被拒且文案含「地址」: ${od.json.message}`);
    }
  }

  /* ========== J7 部署持久化契约（报障：发布清库发票消失） ========== */
  console.log('\n== J7 数据文件必须在部署目录之外 ==');
  {
    const p = path.join(__dirname, '..', 'web-preview', 'lib', 'store.js');
    const src = fs.readFileSync(p, 'utf8');
    ok(/app-data/.test(src) && /__dirname,\s*'\.\.',\s*'\.\.',\s*'app-data'/.test(src), 'J7.1 默认 STATE_FILE 指向部署目录外的 app-data');
    ok(!/path\.join\(__dirname,\s*['"]data['"]/.test(src.replace(/DEFAULT_DIR.*$/m, '')), 'J7.2 无残留部署目录内数据路径');
  }

  /* ========== J8 促销场次结构（报障：进行中场次商品掉行） ========== */
  console.log('\n== J8 促销/秒杀场次结构 ==');
  {
    const sk = await api('GET', '/api/seckills', { token: UT });
    const list = listOf(sk.json.data);
    ok(list.length > 0, 'J8.1 有秒杀场次');
    const ongoing = list.filter((s) => s.activityStatus === 'ONGOING');
    ok(ongoing.length > 0 ? ongoing.every((s) => s.productId && s.seckillPrice > 0 && s.seckillStock > 0) : true, 'J8.2 进行中场次商品数据完整');
    const presales = await api('GET', '/api/presales', { token: UT });
    ok(listOf(presales.json.data).length > 0, 'J8.3 有预售场次');
  }

  /* ========== J9 列表接口幂等（报障：刷新后数据消失） ========== */
  console.log('\n== J9 关键列表接口两次读取一致 ==');
  {
    for (const [name, p] of [['我的发票', '/api/invoices/my'], ['我的券', '/api/coupons/my'], ['我的订单', '/api/orders?page=1&size=20'], ['通知', '/api/notifications']]) {
      const a = await api('GET', p, { token: UT });
      const b = await api('GET', p, { token: UT });
      ok(JSON.stringify(a.json.data) === JSON.stringify(b.json.data), `J9.${name} 幂等`);
    }
  }

  console.log('\n==========================================');
  console.log(`  旅程回归结果: ${PASS} 通过 / ${FAIL} 失败`);
  console.log('==========================================');
  if (FAIL) { console.log('FAIL: ' + failures.join(' | ')); process.exit(1); }
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
