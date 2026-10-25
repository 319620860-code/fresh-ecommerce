'use strict';
// 扩展探查：商品详情、品牌馆、登录后流程中"点击类"按钮的实际落地，仅记录不判分。
const { chromium } = require('playwright-core');
const BASE = process.env.BASE || 'http://127.0.0.1:4599';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

// 直接探查一组 (startUrl, clickSel, 说明)，点完记录实际落地 URL 或捕获到的 popup。
const PROBES = [
  { name: '商品详情/去逛逛', start: '/product/1', sel: ".buy-btn >> text=去逛逛", note: '无货/异常时才有' },
  { name: '商品详情/加入购物车', start: '/product/1', sel: "text=加入购物车" },
  { name: '商品详情/立即购买', start: '/product/1', sel: "text=立即购买" },
  { name: '品牌馆/去促销(首条)', start: '/brand-hall', sel: "button:has-text('去促销')" },
  { name: '首页/更多品牌故事', start: '/', sel: ".feature-card:has-text('品牌馆')" },
  { name: '我的发票(顶部菜单)', start: '/', sel: ".header-menu >> text=我的发票" },
  { name: '我的订单(顶部菜单)', start: '/', sel: ".header-menu >> text=我的订单" },
  { name: '购物车(顶部菜单)', start: '/', sel: ".header-menu >> text=购物车" },
];

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  // 捕获新开窗口（window.open 的 /promo/）
  let popupUrl = null;
  page.on('popup', async (p) => { try { popupUrl = p.url(); } catch (e) {} });

  for (const p of PROBES) {
    popupUrl = null;
    let landed = 'ERR'; let info = '';
    try {
      await page.goto(BASE + p.start, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(500);
      const el = page.locator(p.sel).first();
      await el.waitFor({ state: 'visible', timeout: 4000 });
      await el.click({ timeout: 4000 });
      await page.waitForTimeout(800);
      if (popupUrl) {
        landed = '[popup] ' + new URL(popupUrl).pathname + new URL(popupUrl).search;
      } else {
        const u = new URL(page.url());
        landed = u.pathname + u.search;
      }
    } catch (e) {
      info = ' | ' + e.message.split('\n')[0];
    }
    console.log(`[探查] ${p.name} -> ${landed}${info}${p.note ? ' | 注:' + p.note : ''}`);
  }

  // 直接验证 /promo/?shop=1 服务端是否 200（window.open 目标）
  try {
    const res = await page.goto(BASE + '/promo/?shop=1', { waitUntil: 'domcontentloaded' });
    console.log(`[探查] GET /promo/?shop=1 -> HTTP ${res.status()}`);
  } catch (e) {
    console.log('[探查] GET /promo/?shop=1 -> ERR ' + e.message.split('\n')[0]);
  }

  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(2); });
