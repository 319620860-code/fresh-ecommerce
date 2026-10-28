'use strict';
/**
 * 商家端「骑手运力」卡片 UI 核验：DOM 渲染与接口返回逐字段对齐 + 刷新无报错 + 截图
 * 用法：node tests/rider_capacity_ui_verify.cjs [baseUrl]
 */
const { chromium } = require('playwright-core');
const fs = require('fs');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const BASE = process.argv[2] || 'http://localhost:3000';
const OUT = 'docs/ui-audit/rider-capacity-20261026';
fs.mkdirSync(OUT, { recursive: true });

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
  check(summary.includes(`空闲 ${api.idle} / ${api.total} 人`) && summary.includes(`在途 ${api.inFlightOrders} 单`),
    '摘要数字与接口一致', summary.trim());

  const rows = await page.locator('.capacity-card .el-table__body .el-table__row').count();
  check(rows === api.riders.length, '运力行数与接口一致', `DOM ${rows} 行 / 接口 ${api.riders.length} 行`);

  const domStatus = await page.locator('.capacity-card .el-table__body .el-table__row td:nth-child(3)').allInnerTexts();
  const domActive = await page.locator('.capacity-card .el-table__body .el-table__row td:nth-child(4)').allInnerTexts();
  const statusOk = api.riders.every((r, i) => {
    const text = (domStatus[i] || '').trim();
    return r.status === 'IDLE' ? text === '空闲' : text === '已派单';
  });
  const activeOk = api.riders.every((r, i) => (domActive[i] || '').trim() === String(r.activeOrders));
  check(statusOk, '状态列文案与状态位一致', domStatus.map((s) => s.trim()).join(' / '));
  check(activeOk, '在途单数列一致', domActive.map((s) => s.trim()).join(' / '));

  const note = (await page.locator('.cap-note').innerText()).trim();
  check(note.includes('一名骑手同一时刻只承载一单'), '运力口径说明可见', note.slice(0, 40) + '…');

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
