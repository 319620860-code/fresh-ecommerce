#!/usr/bin/env node
'use strict';
/**
 * 答辩演示前置检查（黄金动线「演示前 5 分钟检查清单」的可执行版）。
 *
 * 两种拓扑都能打：web-preview 演示后端（默认 3000）与 Spring Boot jar（8081）——
 * 用到的接口在两侧路径与字段同名（/api/cart、/api/coupons/my、/api/member/info、
 * /api/addresses、/api/seckills、/api/presales、/api/orders），所以一条命令即可判「现在能不能开场」。
 *
 * 用法：
 *   node tests/demo_preflight.cjs                     # 打 http://127.0.0.1:3000
 *   node tests/demo_preflight.cjs http://127.0.0.1:8081
 *   node tests/demo_preflight.cjs --clear-cart        # 判据失败前先把 user 的车清空（演示要求空车）
 *   node tests/demo_preflight.cjs --json              # 机器可读结果
 *
 * 退出码：0 = 无 FAIL（WARN 只提示不拦门），1 = 有 FAIL，2 = 服务不可达/登录不上（没法开场）。
 * 只读为主，唯一的写动作是 --clear-cart 显式要求的删购物车项。
 */
const BASE = (process.argv.slice(2).find((a) => !a.startsWith('--')) || 'http://127.0.0.1:3000').replace(/\/$/, '');
const CLEAR_CART = process.argv.includes('--clear-cart');
const AS_JSON = process.argv.includes('--json');
// 种子预置购物车基线（productId x quantity），两侧种子同口径
const CART_BASELINE = '1x1+3x1';

const results = [];
function record(level, name, detail) { results.push({ level, name, detail }); }
function ok(name, detail) { record('PASS', name, detail); }
function warn(name, detail) { record('WARN', name, detail); }
function bad(name, detail) { record('FAIL', name, detail); }

async function api(pathname, { method = 'GET', token, body } = {}) {
  const headers = {};
  if (body) headers['Content-Type'] = 'application/json';
  // 两侧鉴权入口不同：Java 拦截器只认 Authorization: Bearer（JwtInterceptor.java:45），
  // 演示后端四种都认（lib/core.js:55-62，含 Cookie token=）。两个都带，一条命令打两种拓扑。
  if (token) {
    headers.Authorization = `Bearer ${token}`;
    headers.Cookie = `token=${encodeURIComponent(token)}`;
  }
  const res = await fetch(BASE + pathname, { method, headers, body: body ? JSON.stringify(body) : undefined });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON 响应按 HTTP 状态判定 */ }
  return { status: res.status, json };
}

/** 业务判据看 body.code，不看 HTTP 状态：BizException 返回 HTTP 200 + body.code=500 */
function data(r, what) {
  if (!r.json || r.json.code !== 200) {
    throw new Error(`${what} 返回异常：HTTP ${r.status} ${r.json ? r.json.message : (typeof r.json === 'string' ? r.json.slice(0, 80) : '非 JSON')}`);
  }
  return r.json.data;
}

async function login(username) {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password: '123456' } });
  const d = data(r, `登录 ${username}`);
  const token = d && d.token;
  if (!token) throw new Error(`登录 ${username} 未取到 token`);
  return token;
}

async function main() {
  let topology = '未知';
  try {
    const diag = await api('/api/system/diag');
    topology = diag.json && diag.json.code === 200 ? 'web-preview 演示后端' : 'Spring Boot 后端 jar';
    const ping = await api('/api/products?page=1&pageSize=1');
    const page = data(ping, '商品分页');
    ok('服务可达', `${BASE} · ${topology} · 商品总数 ${page.total}`);
  } catch (e) {
    record('ABORT', '服务不可达', `${BASE} → ${e.message}（先起服务：node web-preview/server.js 或 java -jar）`);
    return finish();
  }

  let user = null, shop = null, admin = null;
  for (const [name, setter] of [['user', (j) => { user = j; }], ['shop', (j) => { shop = j; }], ['admin', (j) => { admin = j; }]]) {
    try {
      setter(await login(name));
      ok(`账号可登录（${name}）`, 'token 已签发，口令 123456');
    } catch (e) {
      record('ABORT', `账号登录失败（${name}）`, e.message);
      return finish();
    }
  }

  // 商品：动线要演示冷链曲线与临期，两类都得有货
  const products = data(await api('/api/products?page=1&pageSize=100', { token: user }), '商品列表');
  const list = products.records || [];
  const cold = list.filter((p) => Number(p.coldChainRequired) === 1 && Number(p.stock) > 0);
  const expiring = list.filter((p) => Number(p.stock) > 0 && ['COLD', 'FROZEN'].includes(p.freshnessLevel));
  (list.length >= 12 && cold.length >= 1 ? ok : bad)('种子商品在架',
    `在架 ${list.length} 个（判据 ≥12），冷链有货 ${cold.length} 个，冰鲜/冷冻 ${expiring.length} 个`);

  // 购物车：种子本身就预置「苹果 + 草莓各 1 件」两条（sql/seed_demo_data.sql:474 与
  // web-preview/data/seed.js:690 同口径），演示站的金额话术按这份基线写。
  // 所以判据不是「空车」，而是「等于基线」——多出来的是上一轮测试残留，少了是被人删过。
  let cart = data(await api('/api/cart', { token: user }), '购物车');
  if (CLEAR_CART && cart.length) {
    for (const item of cart) await api(`/api/cart/${item.id}`, { method: 'DELETE', token: user });
    cart = data(await api('/api/cart', { token: user }), '购物车（清空后）');
  }
  const cartKey = cart.map((i) => `${i.productId}x${i.quantity}`).sort().join('+');
  const total = cart.reduce((s, i) => s + Number(i.subtotal ?? i.price * i.quantity), 0);
  if (cartKey === CART_BASELINE) {
    ok('购物车处于种子基线', `${cart.length} 件（${cartKey}，合计 ${total.toFixed(2)} 元），站 2 的金额话术可直接用`);
  } else if (CLEAR_CART) {
    warn('购物车已按 --clear-cart 清空', '偏离种子基线：站 2 需先手动加购苹果(id=1)+草莓(id=3) 各 1 件再对齐话术');
  } else {
    warn('购物车偏离种子基线',
      `实际 ${cart.length} 件（${cartKey || '空'}，合计 ${total.toFixed(2)} 元），基线为 ${CART_BASELINE}；`
      + '上一轮残留或被删过——加 --clear-cart 代清，或在页面恢复两件后再演示');
  }

  // 券：站 3 要用券，必须至少一张未使用且未过期
  const coupons = data(await api('/api/coupons/my', { token: user }), '我的券包');
  const usable = coupons.filter((c) => c.status === 'UNUSED');
  (usable.length >= 1 ? ok : bad)('券包有可用券',
    `券包 ${coupons.length} 张，未使用 ${usable.length} 张` + (usable.length ? `（${usable.map((c) => c.name).join(' / ')}）` : '：站 3 无券可用，需先到领券中心领'));

  // 会员：站 3 的「银卡 9.5 折」依赖等级折扣生效
  const member = data(await api('/api/member/info', { token: user }), '会员信息');
  (member && member.levelName ? ok : bad)('会员等级生效',
    member && member.levelName ? `${member.levelName} · 折扣 ${member.discountRate} · 积分 ${member.points}` : '未取到等级');

  // 地址：默认地址必须覆盖冷链（否则站 5 下不了单），另需一个非冷链地址做站 4 拦截演示
  const addresses = data(await api('/api/addresses', { token: user }), '收货地址');
  const def = addresses.find((a) => Number(a.isDefault) === 1);
  (def && Number(def.inColdZone) === 1 ? ok : bad)('默认地址覆盖冷链',
    def ? `${def.province}${def.city} · inColdZone=${def.inColdZone}` : '无默认地址');
  (addresses.some((a) => Number(a.inColdZone) === 0) ? ok : warn)('存在非冷链地址（站 4 道具）',
    addresses.some((a) => Number(a.inColdZone) === 0) ? '可现场切换演示拦截' : '需现场新增一个不勾冷链的地址');

  // 物流演示单：站 7 要现成的 SHIPPED 单与温控轨迹
  const orders = data(await api('/api/orders?page=1&pageSize=100', { token: user }), '订单列表');
  const shipped = (orders.records || []).find((o) => o.orderNo === 'FDEMO0001SHIP');
  (shipped && shipped.status === 'SHIPPED' ? ok : bad)('物流演示单就位',
    shipped ? `FDEMO0001SHIP 当前状态 ${shipped.status}（判据 SHIPPED）` : '订单列表里没有 FDEMO0001SHIP，重跑 seed.bat / demo.bat 恢复种子态');

  // 损耗治理两张「反哺」屏的开屏内容：单测喂合成数据永远绿，这两屏空着却是当场可见的空白页
  const loss = data(await api('/api/merchant/loss/structure?days=30', { token: shop }), '损耗结构');
  (loss && loss.totalQty > 0 && loss.dominantCode ? ok : bad)('损耗结构表有归因数据',
    loss ? `30 天 ${loss.totalQty} 件 / ¥${loss.totalValue}，主因「${(loss.rows || []).find((r) => r.code === loss.dominantCode) ? loss.rows.find((r) => r.code === loss.dominantCode).label : loss.dominantCode}」占 ${loss.dominantShare}%` : '接口无返回');
  const card = data(await api('/api/merchant/suppliers/scorecard', { token: shop }), '供应商履约评分');
  (Array.isArray(card) && card.some((r) => r.watch) ? ok : bad)('供应商履约评分有差异化证据',
    Array.isArray(card) ? `${card.length} 行，被标记需关注 ${card.filter((r) => r.watch).length} 家（降权演示的前提）` : '接口无返回');

  // 另两个角色的窗口要能当场切：站 7 商家发货、收尾的平台总览
  for (const [label, token, path] of [['商家窗口', shop, '/api/merchant/overview'], ['平台窗口', admin, '/api/admin/overview']]) {
    try {
      const d = data(await api(path, { token }), label);
      ok(`${label}就位`, `${path} 返回 ${d && typeof d === 'object' ? Object.keys(d).length + ' 组指标' : 'OK'}`);
    } catch (e) {
      bad(`${label}就位`, e.message);
    }
  }

  // 促销场次：站 1 之后随时可切，判进行中；只有即将开始也不算失败
  for (const [label, path] of [['秒杀', '/api/seckills'], ['预售', '/api/presales']]) {
    const acts = data(await api(path, { token: user }), label);
    const live = acts.filter((a) => a.activityStatus === 'ONGOING');
    (live.length ? ok : warn)(`${label}场次`,
      live.length ? `${live.length} 场进行中（${live[0].title}，剩余 ${Math.floor(live[0].remainSeconds / 60)} 分）`
        : `当前无进行中场次，最近一场 ${acts[0] ? acts[0].startTime + ' 起' : '未配置'}——按场次时间演示或重跑 seed.bat 刷新`);
  }

  // 营业时段：08:00–22:00 之外「半小时达」自动降级，站 5 的口径要跟着改
  const hour = new Date().getHours();
  (hour >= 8 && hour < 22 ? ok : warn)('营业时段（半小时达）',
    hour >= 8 && hour < 22 ? `当前 ${String(hour).padStart(2, '0')} 时，在 08:00–22:00 内` : `当前 ${String(hour).padStart(2, '0')} 时，超出 08:00–22:00：站 5 改讲「自动降级为标准配送并发通知」`);

  return finish();
}

function finish() {
  const fail = results.filter((r) => r.level === 'FAIL').length;
  const warns = results.filter((r) => r.level === 'WARN').length;
  if (AS_JSON) {
    console.log(JSON.stringify({ base: BASE, topology: results[0].detail, fail, warn: warns, results }, null, 2));
  } else {
    console.log(`演示前置检查 ${BASE}`);
    for (const r of results) console.log(`  ${r.level.padEnd(5)} ${r.name}：${r.detail}`);
    console.log(`\nPASS ${results.filter((r) => r.level === 'PASS').length} / WARN ${warns} / FAIL ${fail}`);
  }
  process.exit(results.some((r) => r.level === 'ABORT') ? 2 : fail ? 1 : 0);
}

main().catch((e) => {
  record('ABORT', '脚本异常', e.message);
  finish();
});
