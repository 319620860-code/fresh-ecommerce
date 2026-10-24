#!/usr/bin/env node
/**
 * fault_injection.cjs — 异常场景注入审查
 * 对关键路由注入 5 类故障，记录页面表现：
 *   F1 接口 500        F2 业务错误 code=500   F3 空 data
 *   F4 网络超时(20s>timeout 15s)              F5 请求中断(断网)
 * 表现分级：OK(有错误提示/正常降级) / SPINNER(无限 loading) / BLANK(白屏) / CRASH(JS 错)
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');

const BASE = process.argv[2] || 'http://127.0.0.1:3000';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.join(__dirname, 'fault_raw.json');

const ROUTES = [
  { role: 'user', route: '/home', name: '首页' },
  { role: 'user', route: '/products', name: '商品列表' },
  { role: 'user', route: '/product/1', name: '商品详情' },
  { role: 'user', route: '/cart', name: '购物车' },
  { role: 'user', route: '/orders', name: '订单列表' },
  { role: 'user', route: '/profile', name: '个人中心' },
  { role: 'shop', route: '/merchant/orders', name: '商家订单' },
  { role: 'shop', route: '/merchant/products', name: '商家商品' },
];

const FAULTS = [
  { key: 'F1-500', desc: '接口 500', apply: (route) => route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ code: 500, message: 'Internal Server Error' }) }) },
  { key: 'F2-biz', desc: '业务错误 code=500', apply: (route) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 500, message: '库存不足' }) }) },
  { key: 'F3-empty', desc: '空 data', apply: (route) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 200, message: 'ok', data: null }) }) },
  { key: 'F4-timeout', desc: '网络超时', apply: (route) => route.abort('timedout') },
  { key: 'F5-offline', desc: '请求中断', apply: (route) => route.abort('failed') },
];

async function login(page, role) {
  const u = { user: 'user', shop: 'shop', admin: 'admin' }[role];
  const d = await page.evaluate(async (username) => {
    const r = await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username, password: '123456' }) });
    return (await r.json()).data;
  }, u);
  await page.evaluate((data) => {
    localStorage.setItem('fresh_token', data.token);
    localStorage.setItem('fresh_user', JSON.stringify(data.user));
  }, d);
}

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const results = [];

  for (const { role, route, name } of ROUTES) {
    for (const fault of FAULTS) {
      const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
      const page = await ctx.newPage();
      const jsErrors = [];
      page.on('pageerror', (e) => jsErrors.push(String(e).slice(0, 120)));
      try {
        await page.goto(BASE + '/login', { waitUntil: 'load' });
        await login(page, role);
        // 注入故障：所有 /api/ 请求
        await page.route('**/api/**', fault.apply);
        await page.goto(BASE + route, { waitUntil: 'load' });
        await page.waitForTimeout(2500);
        const state = await page.evaluate(() => {
          const vis = (el) => !!el && !!(el.offsetParent || el.getClientRects().length);
          const body = document.body;
          const txtLen = (body.innerText || '').trim().length;
          // 白屏判定：无可见内容
          const visibleEls = [...body.querySelectorAll('*')].filter(vis).length;
          // 常驻 loading：可见的 loading 遮罩
          const spinner = [...document.querySelectorAll('.el-loading-mask, .el-loading-spinner, .loading-mask')].filter(vis).length;
          // 错误提示条
          const msg = [...document.querySelectorAll('.el-message')].filter(vis).map((m) => m.innerText.slice(0, 40));
          // 空态
          const empty = [...document.querySelectorAll('.el-empty')].filter(vis).length;
          return { txtLen, visibleEls, spinner, msg, empty };
        });
        let grade = 'OK';
        const notes = [];
        if (jsErrors.length) { grade = 'CRASH'; notes.push('JS错误: ' + jsErrors[0]); }
        else if (state.visibleEls < 20 || state.txtLen < 20) { grade = 'BLANK'; notes.push('页面接近空白'); }
        else if (state.spinner > 0) { grade = 'SPINNER'; notes.push('loading 遮罩常驻'); }
        else if (state.msg.length) { grade = 'OK'; notes.push('有错误提示: ' + state.msg.join('|')); }
        else if (state.empty > 0) { grade = 'OK'; notes.push('降级为空态'); }
        else notes.push('有内容无提示');
        results.push({ role, route, name, fault: fault.key, faultDesc: fault.desc, grade, notes, ...state, jsErrors });
        const icon = { OK: '✔', SPINNER: '⚠', BLANK: '✗', CRASH: '✗' }[grade];
        console.log(`${icon} [${grade}] ${name} × ${fault.desc}${notes.length ? '  — ' + notes.join('; ') : ''}`);
      } catch (e) {
        results.push({ role, route, name, fault: fault.key, faultDesc: fault.desc, grade: 'ERROR', notes: [e.message.slice(0, 100)] });
        console.log(`? [ERROR] ${name} × ${fault.desc} — ${e.message.slice(0, 80)}`);
      }
      await ctx.close();
    }
  }
  await browser.close();
  fs.writeFileSync(OUT, JSON.stringify(results, null, 1));
  const agg = {};
  results.forEach((r) => { agg[r.grade] = (agg[r.grade] || 0) + 1; });
  console.log('\n=== 汇总 ===', JSON.stringify(agg), `共 ${results.length} 组合`);
})().catch((e) => { console.error(e.message); process.exit(1); });
