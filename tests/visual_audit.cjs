/** 视觉走查：三角色逐页截图（桌面+移动端），检查水平溢出/白屏/JS报错 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const BASE = 'http://127.0.0.1:8081';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.join(__dirname, 'shots_audit');
fs.mkdirSync(OUT, { recursive: true });

const ROUTES = {
  user: ['/home', '/products', '/product/1', '/cart', '/orders', '/invoices', '/profile', '/promotion?type=seckill', '/promotion?type=presale', '/order/FDEMO0004RFAP'],
  shop: ['/merchant/dashboard', '/merchant/orders', '/merchant/products', '/merchant/stock-alerts', '/merchant/stock-logs', '/merchant/purchases', '/merchant/suppliers', '/merchant/cold-chain', '/merchant/sales-forecast', '/merchant/dynamic-pricing', '/merchant/funds', '/merchant/reviews', '/merchant/activity-mine', '/merchant/activity-recommend', '/merchant/marketing-templates'],
  admin: ['/admin/dashboard', '/admin/users', '/admin/merchants', '/admin/coupons', '/admin/finance', '/admin/stock-alerts', '/admin/analytics']
};

const issues = [];
let pass = 0;

async function sweep(browser, role, routes) {
  // 登录态注入
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const lp = await ctx.newPage();
  await lp.goto(BASE + '/login', { waitUntil: 'load' });
  const u = await lp.evaluate(async (role) => {
    const map = { user: 'user', shop: 'shop', admin: 'admin' };
    const r = await (await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: map[role], password: '123456' }) })).json();
    return r.data;
  }, role);
  await lp.evaluate((d) => {
    localStorage.setItem('fresh_token', d.token);
    localStorage.setItem('fresh_user', JSON.stringify(d.user));
  }, u);
  await lp.close();
  await ctx.close();

  for (const vp of [{ name: 'desktop', width: 1440, height: 900 }, { name: 'mobile', width: 375, height: 812 }]) {
    const context = await browser.newContext({ viewport: { width: vp.width, height: vp.height } });
    const page = await context.newPage();
    const pageErrors = [];
    page.on('pageerror', (e) => pageErrors.push(String(e).slice(0, 100)));
    await page.goto(BASE + '/login', { waitUntil: 'load' });
    await page.evaluate((d) => {
      localStorage.setItem('fresh_token', d.token);
      localStorage.setItem('fresh_user', JSON.stringify(d.user));
    }, u);

    for (const route of routes) {
      const tag = `${role} ${route} [${vp.name}]`;
      try {
        await page.goto(BASE + route, { waitUntil: 'load', timeout: 15000 });
        await page.waitForTimeout(1600);
        const check = await page.evaluate(() => ({
          scrollW: document.documentElement.scrollWidth,
          innerW: window.innerWidth,
          textLen: (document.body.innerText || '').trim().length,
        }));
        const shot = path.join(OUT, `${role}${route.replace(/[/?=]/g, '_')}_${vp.name}.png`);
        await page.screenshot({ path: shot, fullPage: false });

        let hasIssue = false;
        if (check.textLen < 30) { issues.push(`⚪ ${tag} 页面文字过少(${check.textLen}字符)，疑似白屏/空态缺失`); hasIssue = true; }
        if (check.scrollW > check.innerW + 2) { issues.push(`🔴 ${tag} 水平溢出：内容宽 ${check.scrollW} > 视口 ${check.innerW}（移动端常见布局破坏）`); hasIssue = true; }
        for (const e of pageErrors) { issues.push(`🔴 ${tag} JS报错: ${e}`); hasIssue = true; }
        if (!hasIssue) pass++;
      } catch (e) {
        issues.push(`🔴 ${tag} 页面加载失败: ${String(e).slice(0, 80)}`);
      }
    }
    await context.close();
  }
}

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  await sweep(browser, 'user', ROUTES.user);
  await sweep(browser, 'shop', ROUTES.shop);
  await sweep(browser, 'admin', ROUTES.admin);
  await browser.close();
  console.log(`\n检查完成: ${pass} 页正常, ${issues.length} 个问题\n`);
  issues.forEach((i) => console.log(i));
})();
