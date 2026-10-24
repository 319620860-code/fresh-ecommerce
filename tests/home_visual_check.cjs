'use strict';
/**
 * 首页特色功能卡片视觉与跳转校验（一次性排障脚本）
 * - 校验特色卡片数量为 6（3 列 × 2 行铺满，末行不留孤卡）
 * - 校验服务保障带为 4 项（grid 固定 4 列，改数量会破版）
 * - 逐个点击卡片，记录实际跳转 URL，确认不再落到无差别商品列表
 * 用法：NODE_PATH=<playwright-core 所在 node_modules> node tests/home_visual_check.cjs
 */
const playwright = require('playwright-core');

const BASE = process.env.BASE || 'http://127.0.0.1:38893';
const SHARECODE = process.env.SHARECODE || '';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = process.env.OUT || 'D:/biyesheji/fresh-ecommerce/docs/home_features_check.png';

(async () => {
  const browser = await playwright.chromium.launch({
    executablePath: EDGE,
    args: ['--no-sandbox', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));

  // 线上带分享码：先过网关入口换取会话 cookie，否则 /home 会 403
  if (SHARECODE) {
    await page.goto(`${BASE}/?sharecode=${SHARECODE}`, { waitUntil: 'networkidle' });
    await page.waitForTimeout(800);
  }
  await page.goto(`${BASE}/home`, { waitUntil: 'networkidle' });
  await page.waitForTimeout(1200);

  const cards = await page.$$eval('.feature-card h3', (els) => els.map((e) => e.textContent.trim()));
  const svcs = await page.$$eval('.service-item strong', (els) => els.map((e) => e.textContent.trim()));
  console.log('特色卡片 (' + cards.length + '):', JSON.stringify(cards));
  console.log('服务保障带 (' + svcs.length + '):', JSON.stringify(svcs));

  // 截特色功能区
  const box = await page.$('.features');
  if (box) {
    await box.scrollIntoViewIfNeeded();
    await page.waitForTimeout(600);
  }
  await page.screenshot({ path: OUT });
  console.log('截图已保存:', OUT);

  // 逐个点击卡片，记录跳转结果（等 URL 稳定后再读，避免 SPA 导航未完成时的误读）
  console.log('\n--- 卡片点击跳转 ---');
  for (let i = 0; i < cards.length; i++) {
    await page.goto(`${BASE}/home`, { waitUntil: 'networkidle' });
    await page.waitForTimeout(600);
    const nodes = await page.$$('.feature-card');
    if (!nodes[i]) break;
    await nodes[i].click();
    // 轮询等 URL 连续两次相同（SPA 导航完成），最多 5s
    let last = '';
    let url = '';
    const t0 = Date.now();
    while (Date.now() - t0 < 5000) {
      await page.waitForTimeout(300);
      url = page.url().replace(BASE, '');
      if (url && url === last) break;
      last = url;
    }
    const title = await page.title();
    console.log(`  ${cards[i]} -> ${url || '/'} | ${title}`);
  }

  // 页面错误
  console.log('\npageerror 数量:', errors.length);
  errors.slice(0, 5).forEach((e) => console.log('  ', e));

  await browser.close();
})().catch((e) => {
  console.error('FAILED:', e.message);
  process.exit(1);
});
