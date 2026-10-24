/** 定向验证：秒杀页进行中页签标签 + 个人中心会员卡提示折行（移动 375） */
const { chromium } = require('playwright-core');
const path = require('path');

const BASE = 'http://127.0.0.1:3000';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.join(__dirname, 'shots_audit');

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e).slice(0, 120)));

  // 登录态注入
  await page.goto(BASE + '/login', { waitUntil: 'load' });
  const u = await page.evaluate(async () => {
    const r = await (await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'user', password: '123456' }) })).json();
    return r.data;
  });
  await page.evaluate((d) => {
    localStorage.setItem('fresh_token', d.token);
    localStorage.setItem('fresh_user', JSON.stringify(d.user));
  }, u);

  // 1. 秒杀/促销页：抓页签标签
  await page.goto(BASE + '/promotion?type=seckill', { waitUntil: 'load' });
  await page.waitForTimeout(1800);
  const tabs = await page.$$eval('.session-item .session-name', (els) => els.map((e) => e.textContent.trim()));
  console.log('促销页签:', JSON.stringify(tabs));
  await page.screenshot({ path: path.join(OUT, 'verify_promo_tabs_375.png'), fullPage: false });

  // 2. 个人中心：会员卡提示
  await page.goto(BASE + '/profile', { waitUntil: 'load' });
  await page.waitForTimeout(1800);
  const tip = await page.$eval('.mc-tip', (el) => ({
    text: el.innerText,
    // 子元素换行检测：第二行 span 的折行数
    spans: [...el.querySelectorAll('span')].map((s) => Math.round(s.getBoundingClientRect().height)),
  })).catch(() => null);
  console.log('会员卡提示:', JSON.stringify(tip));
  await page.screenshot({ path: path.join(OUT, 'verify_profile_member_375.png'), fullPage: false });

  console.log('JS 错误:', errors.length ? errors : '无');
  await browser.close();
})().catch((e) => { console.error('脚本异常:', e.message); process.exit(1); });
