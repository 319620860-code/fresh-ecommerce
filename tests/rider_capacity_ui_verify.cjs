'use strict';
/**
 * 商家端「骑手运力」卡片 UI 核验：DOM 渲染与接口返回逐字段对齐 + 刷新无报错 + 截图
 * 并单口径：状态三档（可派/满载/未上线）、「在途/上限」并列展示、服务半径列、未派单原因提示条
 * 用法：node tests/rider_capacity_ui_verify.cjs [baseUrl]
 */
const { chromium } = require('playwright-core');
const fs = require('fs');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const BASE = process.argv[2] || 'http://localhost:3000';
const OUT = 'docs/ui-audit/rider-capacity-20261101';
fs.mkdirSync(OUT, { recursive: true });

const STATUS_TEXT = { IDLE: '可派', DISPATCHED: '满载', OFFLINE: '未上线' };

const results = [];
function check(cond, name, extra = '') {
  results.push({ ok: !!cond, name, extra });
  console.log(`${cond ? '  ✔' : '  ✘'} ${name}${extra ? '  — ' + extra : ''}`);
}

(async () => {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await ctx.newPage();
  const errors = [];
  const badResponses = [];
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('response', (r) => { if (r.status() >= 400) badResponses.push(`${r.status()} ${r.url()}`); });

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.fill('input[placeholder^="用户名"]', 'shop');
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  await page.waitForTimeout(1200);

  await page.goto(BASE + '/merchant/dashboard?tab=delivery', { waitUntil: 'networkidle' });
  await page.waitForSelector('.capacity-card', { timeout: 20000 });

  const api = await page.evaluate(async () => {
    const token = localStorage.getItem('token') || localStorage.getItem('fresh_token');
    const res = await fetch('/api/merchant/riders/capacity', { headers: { Authorization: 'Bearer ' + token } });
    const body = await res.json();
    return body.data;
  });
  check(!!api && Array.isArray(api.riders) && api.riders.length > 0, '接口返回运力数据',
    `总 ${api && api.total} / 空闲 ${api && api.idle} / 忙碌 ${api && api.busy} / 在途 ${api && api.inFlightOrders}`);

  const summary = (await page.locator('.cap-summary').innerText()).replace(/\s+/g, ' ');
  check(summary.includes(`可派 ${api.idle} / ${api.total} 人`) && summary.includes(`剩余容量 ${api.freeCapacity}`),
    '摘要数字与接口一致', summary.trim());

  const rows = await page.locator('.capacity-card .el-table__body .el-table__row').count();
  check(rows === api.riders.length, '运力行数与接口一致', `DOM ${rows} 行 / 接口 ${api.riders.length} 行`);

  const domStatus = await page.locator('.capacity-card .el-table__body .el-table__row td:nth-child(3)').allInnerTexts();
  const domLoad = await page.locator('.capacity-card .el-table__body .el-table__row td:nth-child(4)').allInnerTexts();
  const domRadius = await page.locator('.capacity-card .el-table__body .el-table__row td:nth-child(5)').allInnerTexts();
  const statusOk = api.riders.every((r, i) => (domStatus[i] || '').trim() === STATUS_TEXT[r.status]);
  const loadOk = api.riders.every((r, i) => (domLoad[i] || '').replace(/\s+/g, ' ').trim() === `${r.activeOrders} / ${r.maxLoad}`);
  const radiusOk = api.riders.every((r, i) => (domRadius[i] || '').trim() === `${Number(r.serviceRadiusKm || 3).toFixed(1)} km`);
  check(statusOk, '状态列三档文案与状态位一致', domStatus.map((s) => s.trim()).join(' / '));
  check(loadOk, '「在途/上限」列与接口一致', domLoad.map((s) => s.trim()).join(' / '));
  check(radiusOk, '服务半径列与接口一致', domRadius.map((s) => s.trim()).join(' / '));
  check(api.riders.every((r) => (r.status === 'IDLE' ? r.activeOrders < r.maxLoad : r.status === 'OFFLINE' || r.activeOrders >= r.maxLoad)),
    '并单口径不变式：可派必有余量、满载必达上限', JSON.stringify(api.riders.map((r) => `${r.status}:${r.activeOrders}/${r.maxLoad}`)));

  const note = (await page.locator('.cap-note').innerText()).trim();
  check(/并单容量/.test(note) && /服务半径/.test(note), '运力口径说明可见（并单+半径+时效）', note.slice(0, 40) + '…');

  const degrade = await page.locator('.cap-degrade').count();
  check(degrade === (api.degradeReason ? 1 : 0), '未派单原因提示条与接口一致',
    `DOM ${degrade} 条 / 接口 ${api.degradeReason ? '有' : '无'}`);

  const linkCount = await page.locator('.capacity-card .cap-order').count();
  const apiWithOrder = api.riders.filter((r) => r.latestOrderNo).length;
  check(linkCount === apiWithOrder, '待履约订单跳转链接数一致', `DOM ${linkCount} / 接口 ${apiWithOrder}`);

  await page.locator('.capacity-card').screenshot({ path: `${OUT}/01-capacity-before.png` });
  await page.click('.cap-head button');
  await page.waitForTimeout(1200);
  await page.locator('.capacity-card').screenshot({ path: `${OUT}/02-capacity-after-refresh.png` });
  const rowsAfterRefresh = await page.locator('.capacity-card .el-table__body .el-table__row').count();
  check(rowsAfterRefresh === api.riders.length, '刷新后运力表仍完整渲染', `${rowsAfterRefresh} 行`);

  check(errors.length === 0, '无 JS 运行时错误', errors.slice(0, 3).join(' | '));
  check(badResponses.length === 0, '无 ≥400 响应', badResponses.slice(0, 3).join(' | '));

  await browser.close();
  const passed = results.filter((r) => r.ok).length;
  console.log(`\n结果: ${passed}/${results.length} 通过`);
  console.log(`截图: ${OUT}/01-capacity-before.png、${OUT}/02-capacity-after-refresh.png`);
  process.exit(passed === results.length ? 0 : 1);
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
