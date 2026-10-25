'use strict';
// 登录态导航探查：个人中心入口、订单列表→详情、品牌馆去促销。
const { chromium } = require('playwright-core');
const BASE = process.env.BASE || 'http://127.0.0.1:4599';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

async function login(page, username, password) {
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('input[placeholder*="用户名"]', { timeout: 5000 });
  await page.fill('input[placeholder*="用户名"]', username);
  await page.fill('input[placeholder="密码"]', password);
  await page.click('button.submit-btn');
  await page.waitForTimeout(1200);
}

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  let popupUrl = null;
  page.on('popup', async (p) => { try { popupUrl = p.url(); } catch (e) {} });

  await login(page, 'user', '123456');

  async function landAfter(startUrl, sel, note) {
    popupUrl = null;
    let landed = 'ERR', info = '';
    try {
      await page.goto(BASE + startUrl, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(500);
      const el = page.locator(sel).first();
      await el.waitFor({ state: 'visible', timeout: 5000 });
      await el.click({ timeout: 5000 });
      await page.waitForTimeout(800);
      if (popupUrl) landed = '[popup] ' + new URL(popupUrl).pathname + new URL(popupUrl).search;
      else { const u = new URL(page.url()); landed = u.pathname + u.search; }
    } catch (e) { info = ' | ' + e.message.split('\n')[0]; }
    console.log(`[登录态] ${note} -> ${landed}${info}`);
  }

  // 个人中心入口（每次回到 /profile 再点，避免上一跳离开后找不到元素）
  await landAfter('/profile', '.entry-item:has-text("我的订单")', '个人中心/我的订单');
  await landAfter('/profile', '.entry-item:has-text("购物车")', '个人中心/购物车');
  await landAfter('/profile', '.entry-item:has-text("全部商品")', '个人中心/全部商品');
  await landAfter('/profile', '.entry-item:has-text("限时秒杀")', '个人中心/限时秒杀');

  // 订单列表 → 详情
  await landAfter('/orders', '.order-body', '订单列表/点订单体→详情');

  // 品牌馆 去促销（可能需商家配置宣传页才有按钮）；先打印品牌馆是否有商家卡片
  await page.goto(BASE + '/brand-hall', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1000);
  const shopCards = await page.locator('.brand-card, .shop-card, .brand-item').count().catch(() => 0);
  console.log(`[登录态] 品牌馆商家卡片数 = ${shopCards}`);
  await landAfter('/brand-hall', "button:has-text('去促销')", '品牌馆/去促销');

  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(2); });
