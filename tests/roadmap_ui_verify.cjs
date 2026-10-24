'use strict';
/**
 * 路线图 P1-4 / P1-5 / P1-6 / P2-9 / P2-10 前端落地核验（截图 + 断言）
 * 用法：node tests/roadmap_ui_verify.cjs [baseUrl]
 */
const { chromium } = require('playwright-core');
const fs = require('fs');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) {
  delete process.env[k];
}

const BASE = process.argv[2] || 'http://localhost:3000';
const OUT = 'docs/ui-audit/roadmap-20261024';
fs.mkdirSync(OUT, { recursive: true });

const results = [];
function check(cond, name, extra = '') {
  results.push({ ok: !!cond, name, extra });
  console.log(`${cond ? '  ✔' : '  ✘'} ${name}${extra ? '  — ' + extra : ''}`);
}

async function login(page, username) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.fill('input[placeholder^="用户名"]', username);
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  await page.waitForTimeout(1200);
}

(async () => {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  });
  const errors = [];

  /* ---------- 消费者端 ---------- */
  const userCtx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const userPage = await userCtx.newPage();
  userPage.on('pageerror', (e) => errors.push(`[user] ${e.message}`));
  await login(userPage, 'user');

  await userPage.goto(BASE + '/home', { waitUntil: 'networkidle' });
  await userPage.waitForSelector('.repurchase', { timeout: 15000 }).catch(() => {});
  const rpCount = await userPage.locator('.rp-card').count();
  check(rpCount > 0, 'P1-4 首页补货提醒区块渲染', `卡片 ${rpCount} 张`);
  await userPage.screenshot({ path: `${OUT}/01-home-repurchase.png`, fullPage: false });

  await userPage.goto(BASE + '/cart', { waitUntil: 'networkidle' });
  await userPage.waitForSelector('.cross-sell', { timeout: 20000 }).catch(() => {});
  const csCount = await userPage.locator('.cs-item').count();
  check(csCount > 0, 'P1-5 购物车搭配购区块渲染', `商品 ${csCount} 个`);
  await userPage.screenshot({ path: `${OUT}/02-cart-cross-sell.png`, fullPage: false });

  await userPage.goto(BASE + '/products?keyword=' + encodeURIComponent('不存在的水果zzz'), {
    waitUntil: 'networkidle'
  });
  await userPage.waitForSelector('.fallback-hot', { timeout: 15000 }).catch(() => {});
  const fhCount = await userPage.locator('.fh-card').count();
  check(fhCount > 0, 'P2-9 搜索无结果时热销兜底渲染', `兜底商品 ${fhCount} 个`);
  await userPage.screenshot({ path: `${OUT}/03-search-fallback.png`, fullPage: false });

  /* ---------- 商家端上传提示 ---------- */
  const shopCtx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const shopPage = await shopCtx.newPage();
  shopPage.on('pageerror', (e) => errors.push(`[shop] ${e.message}`));
  await login(shopPage, 'shop');
  await shopPage.goto(BASE + '/merchant/products', { waitUntil: 'networkidle' });
  await shopPage.waitForSelector('.el-table', { timeout: 20000 }).catch(() => {});
  await shopPage.getByRole('button', { name: '新建商品' }).click();
  await shopPage.waitForSelector('.el-dialog', { timeout: 10000 }).catch(() => {});
  const hint = await shopPage.locator('text=≥600×600').first().count();
  check(hint > 0, 'P2-10 商品图上传规则提示（≥600×600）', `命中 ${hint} 处`);
  await shopPage.screenshot({ path: `${OUT}/05-merchant-upload-rule.png`, fullPage: false });

  /* ---------- 管理端推荐看板 ---------- */
  const adminCtx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const adminPage = await adminCtx.newPage();
  adminPage.on('pageerror', (e) => errors.push(`[admin] ${e.message}`));
  await login(adminPage, 'admin');
  await adminPage.goto(BASE + '/admin/analytics', { waitUntil: 'networkidle' });
  await adminPage.locator('.el-tabs__item', { hasText: '推荐效果' }).click();
  await adminPage.waitForTimeout(1500);
  const fmCount = await adminPage.locator('.funnel-card').count();
  check(fmCount >= 4, 'P1-6 推荐效果漏斗指标卡渲染', `${fmCount} 张指标卡`);
  const srcRows = await adminPage.locator('.el-tab-pane:visible .el-table__row').count();
  check(srcRows > 0, 'P1-6 推荐来源明细表有数据', `${srcRows} 行`);
  await adminPage.screenshot({ path: `${OUT}/04-admin-recommend-funnel.png`, fullPage: false });

  check(errors.length === 0, '全流程无 JS 运行时错误', errors.slice(0, 3).join(' | '));

  const passed = results.filter((r) => r.ok).length;
  console.log(`\n结果: ${passed}/${results.length} 通过`);
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify({ base: BASE, results, pageErrors: errors }, null, 2));
  await browser.close();
  process.exit(passed === results.length ? 0 : 2);
})().catch((e) => {
  console.error('verify failed:', e);
  process.exit(1);
});
