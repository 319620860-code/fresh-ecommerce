'use strict';
/**
 * 会员日 / 复购指标 / 平台介入入口 UI 复验（headless Edge + playwright-core）。
 * 用法：先以 PERSIST=0 启动隔离 mock（默认 3131），再在 tests 目录运行：
 *   node tests/member_platform_ui_verify.cjs
 * 输出：docs/test-report/shots/mp-*.png 与 docs/test-report/member-platform-ui.json
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const BASE = process.env.BASE || 'http://127.0.0.1:3131';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.resolve(__dirname, '../docs/test-report/shots');
const REPORT = path.resolve(__dirname, '../docs/test-report/member-platform-ui.json');
fs.mkdirSync(OUT, { recursive: true });

const results = [];
function log(name, ok, detail = '') {
  results.push({ name, ok, detail });
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  — ' + detail : ''}`);
}

async function apiLogin(username) {
  const r = await fetch(BASE + '/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: '123456' })
  });
  const j = await r.json();
  if (!j?.data?.token) throw new Error('api login failed: ' + JSON.stringify(j));
  return j.data.token;
}

async function api(token, method, p, body) {
  const r = await fetch(BASE + p, {
    method,
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
    body: body ? JSON.stringify(body) : undefined
  });
  return r.json();
}

async function uiLogin(page, username) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.evaluate(() => localStorage.clear());
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.fill('input[placeholder="用户名 / 手机号"]', username);
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  await page.waitForTimeout(1800);
}

async function main() {
  const userToken = await apiLogin('user');
  const adminToken = await apiLogin('admin');
  const shopToken = await apiLogin('shop');

  // 准备一条「退款被驳回」通知（超时演示单），用于验证通知二次点击仍可打开联系平台
  await api(userToken, 'POST', '/api/orders/FDEMO0001SHIP/refund/apply', {
    reason: '商品到货已明显变质，申请退款'
  });
  const rej = await api(shopToken, 'POST', '/api/merchant/orders/FDEMO0001SHIP/refund/audit', {
    approve: false,
    remark: '请补充外包装与果品照片'
  });
  log('准备退款驳回通知', rej?.code === 200, rej?.message || '');

  // 准备购物车（会员日提醒条只在购物车有内容时更贴近真实场景）
  const plist = await api(userToken, 'GET', '/api/products?size=50');
  const product = (plist.data?.records || []).find((p) => p.stock > 0);
  if (product) {
    await api(userToken, 'POST', '/api/cart', { productId: product.id, quantity: 1 });
  }

  // 准备一条「其他问题」介入工单，供平台待办页截图
  let ticketNo = '';
  const created = await api(userToken, 'POST', '/api/platform-tickets', {
    orderNo: 'F20261024093847KS5JJ4',
    type: 'OTHER',
    reason: '想咨询发票开具与预计送达时间的问题，请平台协助处理'
  });
  if (created?.code === 200) ticketNo = created.data.ticketNo;
  log('准备介入工单', !!ticketNo, ticketNo || JSON.stringify(created).slice(0, 120));

  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await ctx.newPage();
  const pageErrors = [];
  page.on('pageerror', (e) => pageErrors.push(e.message));

  await uiLogin(page, 'user');

  // 首页：把 member/info 改写为「明天会员日」，验证提醒条渲染
  await page.route('**/api/member/info', async (route) => {
    const resp = await route.fetch();
    const json = await resp.json();
    json.data = { ...json.data, isMemberDay: false, daysToMemberDay: 1 };
    await route.fulfill({ response: resp, json });
  });
  await page.goto(BASE + '/', { waitUntil: 'networkidle' });
  const homeTip = page.locator('.memberday-tip');
  await homeTip.waitFor({ timeout: 8000 }).catch(() => {});
  const homeText = (await homeTip.textContent().catch(() => '')) || '';
  log('首页会员日前一天提醒条', /明天会员日/.test(homeText) && /积分双倍/.test(homeText), homeText.trim());
  await page.screenshot({ path: path.join(OUT, 'mp-home-memberday.png'), fullPage: true });

  // 购物车：改写为「今天会员日」
  await page.unroute('**/api/member/info');
  await page.route('**/api/member/info', async (route) => {
    const resp = await route.fetch();
    const json = await resp.json();
    json.data = { ...json.data, isMemberDay: true, daysToMemberDay: 0 };
    await route.fulfill({ response: resp, json });
  });
  await page.goto(BASE + '/cart', { waitUntil: 'networkidle' });
  const cartTip = page.locator('.memberday-tip');
  await cartTip.waitFor({ timeout: 8000 }).catch(() => {});
  const cartText = (await cartTip.textContent().catch(() => '')) || '';
  log('购物车会员日当天提醒条', /今天会员日/.test(cartText) && /积分双倍/.test(cartText), cartText.trim());
  await page.screenshot({ path: path.join(OUT, 'mp-cart-memberday.png'), fullPage: true });

  // 会员中心：个人复购次数 + 小样本不展示平台均值
  await page.unroute('**/api/member/info');
  await page.goto(BASE + '/profile', { waitUntil: 'networkidle' });
  await page.locator('.member-card').waitFor({ timeout: 8000 }).catch(() => {});
  const profileText = (await page.locator('.member-card').textContent().catch(() => '')) || '';
  log('会员卡透出个人 90 天复购次数', /你近\s*90\s*天复购/.test(profileText), profileText.match(/你近[^；]*/)?.[0] || '');
  log('会员样本 <5 时不展示平台均值', !/全平台会员平均/.test(profileText));
  await page.locator('.member-card').screenshot({ path: path.join(OUT, 'mp-profile-member-card.png') });

  // 聚合页：已在本页时切换入口 query 需重新落场（秒杀/预售内容与横幅不同）
  await page.goto(BASE + '/promotion?type=seckill', { waitUntil: 'networkidle' });
  await page.locator('.promo-banner').waitFor({ timeout: 8000 }).catch(() => {});
  const bannerBefore = (await page.locator('.promo-banner').getAttribute('class').catch(() => '')) || '';
  await page.locator('.footer-link', { hasText: '产地预售' }).first().click();
  const presaleBanner = await page
    .locator('.promo-banner.mode-presale')
    .waitFor({ timeout: 5000 })
    .then(() => true)
    .catch(() => false);
  log('聚合页切换入口后横幅落预售场', /mode-seckill/.test(bannerBefore) && presaleBanner, bannerBefore);
  const activePresale = await page
    .locator('.session-item.active.mode-presale, .session-item.active .session-name')
    .first()
    .textContent()
    .catch(() => '');
  log('预售入口选中预售场次', /预售|预订/.test(String(activePresale)), String(activePresale).trim());
  await page.screenshot({ path: path.join(OUT, 'mp-promotion-presale-switch.png'), fullPage: true });

  // 订单详情：从通知铃铛进入（同一订单第二次点击仍需弹出联系平台）
  await page.goto(BASE + '/order/FDEMO0001SHIP', { waitUntil: 'networkidle' });
  async function clickRejectNotification() {
    await page.locator('.bell-btn').click();
    const item = page.locator('.noti-item', { hasText: '退款申请已驳回' }).first();
    await item.waitFor({ timeout: 5000 });
    await item.click();
    const dlg = page.locator('.el-dialog');
    await dlg.waitFor({ timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(400);
    return (await dlg.textContent().catch(() => '')) || '';
  }
  const firstText = await clickRejectNotification();
  log('通知首次点击打开联系平台弹窗', /400-800-1234/.test(firstText), firstText.slice(0, 60).replace(/\s+/g, ' '));
  await page.keyboard.press('Escape').catch(() => {});
  await page.waitForTimeout(400);
  const secondText = await clickRejectNotification();
  log('同一订单二次点击通知仍打开联系平台弹窗', /400-800-1234/.test(secondText), secondText.slice(0, 60).replace(/\s+/g, ' '));
  await page.screenshot({ path: path.join(OUT, 'mp-order-platform-dialog.png'), fullPage: true });
  await page.keyboard.press('Escape').catch(() => {});
  await page.waitForTimeout(300);

  // 订单详情：严重超时订单出现平台介入入口
  await page.goto(BASE + '/order/FDEMO0001SHIP', { waitUntil: 'networkidle' });
  const escalateBtn = page.getByRole('button', { name: /联系平台|申请平台介入/ }).first();
  const hasEscalate = await escalateBtn.waitFor({ timeout: 8000 }).then(() => true).catch(() => false);
  log('超时订单展示平台介入入口', hasEscalate);
  await page.screenshot({ path: path.join(OUT, 'mp-order-platform-entry.png'), fullPage: true });
  if (hasEscalate) {
    await escalateBtn.click();
    const dlg = page.locator('.el-dialog');
    await dlg.waitFor({ timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(500);
    const dlgText = (await dlg.textContent().catch(() => '')) || '';
    log('联系平台弹窗展示热线与工单说明', /400-800-1234/.test(dlgText), dlgText.slice(0, 90).replace(/\s+/g, ' '));
    await page.screenshot({ path: path.join(OUT, 'mp-order-platform-dialog.png'), fullPage: true });
    await page.keyboard.press('Escape').catch(() => {});
  }

  // 平台端：介入工单列表与处理弹窗
  await uiLogin(page, 'admin');
  await page.goto(BASE + '/admin/interventions', { waitUntil: 'networkidle' });
  const rowText = (await page.locator('.el-table').first().textContent().catch(() => '')) || '';
  log('平台待办列表出现介入工单', !!ticketNo && rowText.includes(ticketNo), ticketNo);
  await page.screenshot({ path: path.join(OUT, 'mp-admin-interventions.png'), fullPage: true });
  const handleBtn = page.getByRole('button', { name: '处理' }).first();
  if (await handleBtn.isVisible().catch(() => false)) {
    await handleBtn.click();
    await page.locator('.el-dialog').waitFor({ timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(500);
    const dlgText = (await page.locator('.el-dialog').textContent().catch(() => '')) || '';
    log('平台处理弹窗提供退款/责令/驳回', /先行退款|责令商家/.test(dlgText) && /驳回/.test(dlgText), dlgText.slice(0, 80).replace(/\s+/g, ' '));
    await page.screenshot({ path: path.join(OUT, 'mp-admin-handle-dialog.png'), fullPage: true });
    await page.keyboard.press('Escape').catch(() => {});
  }

  // 平台数据分析：复购率与样本数
  await page.goto(BASE + '/admin/analytics', { waitUntil: 'networkidle' });
  const rpCard = page.locator('.rp-compare-card');
  await rpCard.waitFor({ timeout: 10000 }).catch(() => {});
  const rpText = (await rpCard.textContent().catch(() => '')) || '';
  log('数据分析展示复购率与样本人数', /复购率/.test(rpText) && /人）/.test(rpText), rpText.slice(0, 100).replace(/\s+/g, ' '));
  await rpCard.screenshot({ path: path.join(OUT, 'mp-admin-repurchase.png') }).catch(() => {});

  log('页面无 JS 运行时错误', pageErrors.length === 0, pageErrors.slice(0, 3).join(' | '));

  await browser.close();
  const failed = results.filter((r) => !r.ok);
  fs.writeFileSync(REPORT, JSON.stringify({ base: BASE, results, pageErrors }, null, 2));
  console.log(`\nUI VERIFY: ${results.length - failed.length}/${results.length} passed`);
  process.exit(failed.length ? 1 : 0);
}

main().catch((e) => {
  console.error(e);
  process.exit(2);
});
