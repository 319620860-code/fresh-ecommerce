'use strict';
/**
 * 骑手端工作台 + 商家运力页 UI 核验（并单容量 / 服务半径 / 接单动作）。
 * 骑手端是独立入口 /rider（RIDER 角色），消费者端不含骑手模块，与竞品形态一致。
 *
 * 待取货任务由套件自备：先在某个有余量骑手的坐标上建收货地址并下单，
 * 派单命中的骑手账号即本次登录对象——不依赖库里恰好留有在途单（实测那样跑会偶发红）。
 * 骑手账号名按种子约定 rider0N（N 为 rider.id，Java DemoDataInitializer 与镜像 seed 同序）。
 *
 * 用法：node tests/rider_workbench_ui_verify.cjs [baseUrl]
 *   默认 http://localhost:3000；回归时传隔离实例地址，如 … http://127.0.0.1:3001
 */
const { chromium } = require('playwright-core');
const fs = require('fs');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const BASE = process.argv[2] || 'http://localhost:3000';
const OUT = 'docs/ui-audit/rider-workbench-20261101';
fs.mkdirSync(OUT, { recursive: true });

const results = [];
function check(name, cond, extra = '') {
  results.push({ ok: !!cond, name, extra });
  console.log(`${cond ? '  ✔' : '  ✘'} ${name}${extra ? '  — ' + extra : ''}`);
}

async function api(method, path, { token, body } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: Object.assign({ 'Content-Type': 'application/json' }, token ? { Authorization: 'Bearer ' + token } : {}),
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  return res.json();
}

async function login(username, password, role) {
  const r = await api('POST', '/api/auth/login', { body: { username, password, role } });
  return (r.data || {}).token;
}

const listOf = (d) => (Array.isArray(d) ? d : (d && d.records) || []);

(async () => {
  // ---------- 夹具：造一单落到有余量的骑手身上 ----------
  const shopTok = await login('shop', '123456', 'MERCHANT');
  const userTok = await login('user', '123456');
  check('登录 shop / user', !!(shopTok && userTok));
  if (!shopTok || !userTok) { console.log('\n前置失败，终止'); process.exit(1); }

  const cap0 = (await api('GET', '/api/merchant/riders/capacity', { token: shopTok })).data || {};
  const pool = (cap0.riders || []).filter((r) => r.headroom > 0 && r.latitude != null && r.longitude != null);
  check('本店存在有余量且已上报坐标的骑手', pool.length > 0, `可派 ${cap0.idle}/${cap0.total} 人`);
  if (!pool.length) { console.log('\n前置失败，终止'); process.exit(1); }

  const ps = listOf((await api('GET', '/api/products?page=1&size=50', { token: userTok })).data);
  const picks = ps.filter((x) => x.coldChainRequired !== 1 && (x.stock || 0) > 0)
    .sort((a, b) => (b.price || 0) - (a.price || 0)).slice(0, 4);
  check('取得常温在售测试商品候选', picks.length > 0,
    picks.map((x) => `${x.name}¥${x.price}`).join(' / ') || '');
  if (!picks.length) { console.log('\n前置失败，终止'); process.exit(1); }

  const stamp = Date.now() % 1000000;
  const addrRes = await api('POST', '/api/addresses', {
    token: userTok,
    body: {
      receiver: '骑手工作台回归', phone: `139${String(stamp).padStart(6, '0')}`.slice(0, 11),
      province: '四川省', city: '成都市', district: '武侯区',
      detail: `骑手端回归地址 ${stamp}`, inColdZone: 0,
      latitude: Number(pool[0].latitude), longitude: Number(pool[0].longitude)
    }
  });
  const addrId = addrRes.data;
  check('在骑手坐标上建收货地址', !!addrId, addrRes.message || `addressId=${addrId}`);
  if (!addrId) { console.log('\n前置失败，终止'); process.exit(1); }

  let fixture = {};
  const tried = [];
  for (const p of picks) {
    const qty = Math.max(1, Math.ceil(45 / (p.price || 45)));
    const orderRes = await api('POST', '/api/orders', {
      token: userTok, body: { addressId: addrId, productId: p.id, quantity: qty, remark: '骑手端回归' }
    });
    if (orderRes.code === 200 && orderRes.data) { fixture = orderRes.data; break; }
    tried.push(`${p.name}：${orderRes.message || orderRes.code}`);
  }
  check('夹具订单创建成功', !!fixture.orderNo, tried.join(' | ') || fixture.orderNo);
  if (!fixture.orderNo) { console.log('\n前置失败，终止'); process.exit(1); }

  // 待取货 = 已支付（未支付单不下发给骑手，双侧一致），所以夹具必须走完支付
  const pc = await api('POST', '/api/payments/create', { token: userTok, body: { orderId: fixture.id } });
  const payNo = (pc.data || {}).payNo;
  const cf = payNo ? await api('POST', `/api/payments/${payNo}/confirm`, { token: userTok, body: {} }) : { code: 500 };
  check('夹具订单支付成功（进入待取货的前提）', cf.code === 200, pc.message || cf.message || payNo || '');

  const cap1 = (await api('GET', '/api/merchant/riders/capacity', { token: shopTok })).data || {};
  const landed = (cap1.riders || []).find((r) => r.latestOrderNo === fixture.orderNo);
  check('夹具订单挂到某名骑手（就近命中）', !!landed,
    landed ? `${landed.name} 在途 ${landed.activeOrders}/${landed.maxLoad}` : `未派单原因：${cap1.degradeReason}`);
  if (!landed) { console.log('\n前置失败，终止'); process.exit(1); }

  // ---------- 1) 骑手工作台（移动端视口） ----------
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    args: ['--no-sandbox']
  });
  const errors = [];
  const page = await browser.newPage({ viewport: { width: 430, height: 900 } });
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
  page.on('response', (r) => { if (r.status() >= 400 && r.url().includes('/api/')) errors.push(`http ${r.status()} ${r.url()}`); });

  await page.goto(BASE + '/rider', { waitUntil: 'networkidle' });
  check('未登录时显示骑手登录卡', (await page.locator('.rw-login').count()) > 0);
  await page.screenshot({ path: `${OUT}/01-rider-login.png` });

  const riderUser = `rider${String(landed.id).padStart(2, '0')}`;
  await page.fill('.rw-form input >> nth=0', riderUser);
  await page.fill('.rw-form input[type="password"]', '123456');
  await page.click('button:has-text("登 录"), button:has-text("登录")');
  await page.waitForSelector('.rw-main', { timeout: 20000 }).catch(() => {});

  const head = (await page.locator('.rw-head').innerText().catch(() => '')).replace(/\s+/g, ' ');
  check('登录后进入工作台并显示并单容量（在途/上限）', /在途 \d+ \/ 上限 \d+/.test(head), head.slice(0, 90));
  check('工作台显示服务半径', /半径 \d+(\.\d+)? ?km/.test(head), head.slice(0, 90));
  check('工作台有上线/下线开关', (await page.locator('.rw-head .el-switch').count()) > 0);
  // el-switch 两个文案都在 DOM 里，只能看 is-checked，否则「已下线」字样恒在会误判
  const switchCls = await page.locator('.rw-head .el-switch').getAttribute('class');
  check('在在线骑手（IDLE）名下开关处于上线态', /is-checked/.test(switchCls || ''), switchCls || '');
  await page.screenshot({ path: `${OUT}/02-rider-workbench.png` });

  const tabs = (await page.locator('.rw-tabs .el-tabs__item').allInnerTexts()).join('|');
  check('任务分三组（待取货/配送中/待确认）', tabs.includes('待取货') && tabs.includes('配送中'), tabs);

  // 逐单卡片定位：骑手可能同时挂着多张待取货卡，全局 first() 会点到别单
  const card = page.locator('article').filter({ hasText: fixture.orderNo }).first();
  check(`夹具订单出现在 ${riderUser} 的待取货列表`, (await card.count()) > 0, fixture.orderNo);

  const acceptBtn = card.locator('button:has-text("接单")');
  check('待取货任务带「接单」按钮', (await acceptBtn.count()) > 0);
  await acceptBtn.click();
  await page.waitForTimeout(1500);
  const msg = (await page.locator('.el-message').first().innerText().catch(() => '')).trim();
  check('点「接单」给出成功反馈', /已接单/.test(msg), msg.slice(0, 40));
  const traces = listOf((await api('GET', `/api/orders/${fixture.orderNo}/traces`, { token: userTok })).data);
  check('接单轨迹已落库', traces.some((t) => t.node === '骑手已接单'), traces.map((t) => t.node).join('→'));

  // 刷新后接单按钮应让位给「已接单」标记（依赖双侧新下发的 accepted 字段）
  await page.reload({ waitUntil: 'networkidle' });
  await page.waitForSelector('.rw-main', { timeout: 20000 });
  const card2 = page.locator('article').filter({ hasText: fixture.orderNo }).first();
  const stillCard = (await card2.count()) > 0;
  const acceptAfterReload = stillCard ? await card2.locator('button:has-text("接单")').count() : -1;
  const markedAfterReload = stillCard ? (await card2.innerText()).includes('已接单') : false;
  check('刷新后订单仍在待取货且接单按钮让位给「已接单」标记',
    stillCard && acceptAfterReload === 0 && markedAfterReload,
    `卡片 ${stillCard ? '在' : '丢'} / 接单按钮 ${acceptAfterReload} 个 / 已接单标记 ${markedAfterReload ? '有' : '无'}`);
  await page.screenshot({ path: `${OUT}/03-rider-after-accept.png` });

  // 越权护栏：别的骑手账号看不到这一单
  const otherId = (cap1.riders || []).map((r) => r.id).filter((id) => id !== landed.id)[0];
  if (otherId != null) {
    const otherTok = await login(`rider${String(otherId).padStart(2, '0')}`, '123456', 'RIDER');
    const cross = await api('POST', `/api/rider/orders/${fixture.orderNo}/accept`, { token: otherTok, body: {} });
    check('跨骑手账号接单被拒', cross.code !== 200, `${otherTok ? 'rider' + String(otherId).padStart(2, '0') : '登录失败'} → ${cross.message || ''}`);
  }

  // ---------- 2) 商家运力页（桌面视口） ----------
  const desk = await browser.newPage({ viewport: { width: 1440, height: 980 } });
  desk.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
  await desk.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await desk.evaluate(() => localStorage.clear());
  await desk.evaluate(async (tok) => {
    const me = await fetch('/api/auth/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'shop', password: '123456', role: 'MERCHANT' })
    }).then((x) => x.json());
    if (me.data && me.data.token) {
      localStorage.setItem('fresh_token', me.data.token);
      localStorage.setItem('fresh_user', JSON.stringify(me.data.user || {}));
    }
  }, shopTok);
  await desk.goto(BASE + '/merchant/dashboard?tab=delivery', { waitUntil: 'networkidle' });
  await desk.reload({ waitUntil: 'networkidle' });
  await desk.waitForSelector('.capacity-card', { timeout: 20000 });

  const capText = (await desk.locator('.capacity-card').innerText().catch(() => '')).replace(/\s+/g, ' ');
  check('商家运力卡显示总容量与剩余容量', /总容量 \d+，剩余 \d+/.test(capText), capText.slice(0, 90) + '…');
  check('运力表含「在途/上限」列', capText.includes('在途/上限'));
  check('运力表含「服务半径」列', capText.includes('服务半径'));
  await desk.screenshot({ path: `${OUT}/04-merchant-capacity.png` });

  check('无 JS 运行时错误与接口 4xx', errors.length === 0, errors.slice(0, 3).join(' | '));

  await browser.close();
  await api('DELETE', `/api/addresses/${addrId}`, { token: userTok });
  const passed = results.filter((r) => r.ok).length;
  console.log(`\n结果: ${passed}/${results.length} 通过`);
  console.log(`截图: ${OUT}/01-rider-login.png、02-rider-workbench.png、03-rider-after-accept.png、04-merchant-capacity.png`);
  process.exit(passed === results.length ? 0 : 1);
})().catch((e) => { console.error('脚本异常:', e); process.exit(2); });
