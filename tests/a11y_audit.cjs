#!/usr/bin/env node
/**
 * a11y_audit.cjs — 键盘可达性走查
 * A1 Tab 焦点链遍历（记录焦点元素 + 焦点环可见性）
 * A2 Esc 关闭弹窗
 * A3 交互元素可访问名称（aria-label/title/文本）
 * A4 跳过导航（skip link）/ landmark 粗查
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');

const BASE = process.argv[2] || 'http://127.0.0.1:3000';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.join(__dirname, 'a11y_raw.json');

const ROUTES = [
  { role: 'user', route: '/home', name: '首页' },
  { role: 'user', route: '/products', name: '商品列表' },
  { role: 'user', route: '/product/1', name: '商品详情' },
  { role: 'user', route: '/cart', name: '购物车' },
  { role: 'user', route: '/profile', name: '个人中心' },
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

const PROBE = () => {
  const el = document.activeElement;
  if (!el || el === document.body) return null;
  const s = getComputedStyle(el);
  // el-input 的焦点样式在 wrapper（.el-input__wrapper.is-focus）上，不在 inner 上
  const wrapper = el.closest('.el-input__wrapper, .el-select__wrapper, .el-textarea__inner');
  const ws = wrapper ? getComputedStyle(wrapper) : null;
  const desc = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('placeholder') || '').trim().slice(0, 24);
  const outline = s.outlineStyle !== 'none' && parseFloat(s.outlineWidth || 0) > 0 ? `${s.outlineWidth} ${s.outlineStyle}` : '';
  const shadows = [s.boxShadow, ws?.boxShadow].filter((x) => x && /^(?!none)/.test(x));
  return {
    tag: el.tagName.toLowerCase(),
    cls: String(el.className).slice(0, 40),
    desc,
    type: el.getAttribute('type') || '',
    outline,
    shadow: shadows[0] ? shadows[0].slice(0, 40) : '',
    tabindex: el.getAttribute('tabindex'),
  };
};

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const results = [];

  for (const { role, route, name } of ROUTES) {
    const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
    const page = await ctx.newPage();
    try {
      await page.goto(BASE + '/login', { waitUntil: 'load' });
      await login(page, role);
      await page.goto(BASE + route, { waitUntil: 'load' });
      await page.waitForTimeout(1800);
      // A1: Tab 25 次记录焦点链
      const chain = [];
      for (let i = 0; i < 25; i++) {
        await page.keyboard.press('Tab');
        await page.waitForTimeout(60);
        const p = await page.evaluate(PROBE);
        if (p) chain.push(p);
      }
      // A3: 页面级可访问名称缺失元素（按钮/链接无文本且无 aria）
      const nameless = await page.evaluate(() => {
        const vis = (el) => !!el && !!(el.offsetParent || el.getClientRects().length);
        return [...document.querySelectorAll('button, a, [role="button"]')].filter((el) => {
          if (!vis(el)) return false;
          const t = (el.innerText || '').trim();
          return !t && !el.getAttribute('aria-label') && !el.getAttribute('title');
        }).map((el) => ({ tag: el.tagName.toLowerCase(), cls: String(el.className).slice(0, 50) }));
      });
      const noFocusRing = chain.filter((c) => !c.outline && !c.shadow);
      const focusableRatio = chain.length ? ((chain.length - noFocusRing.length) / chain.length * 100).toFixed(0) : '0';
      results.push({ role, route, name, tabChain: chain, nameless, noFocusRingCount: noFocusRing.length, focusRingRate: focusableRatio + '%' });
      const flag = noFocusRing.length ? '⚠' : '✔';
      console.log(`${flag} ${name}: Tab 焦点元素 ${chain.length} 个，焦点环可见率 ${focusableRatio}%，无名称按钮 ${nameless.length} 个`);
      if (noFocusRing.length) {
        const uniq = {};
        noFocusRing.forEach((c) => { const k = c.tag + '|' + c.cls.slice(0, 30); uniq[k] = (uniq[k] || 0) + 1; });
        Object.entries(uniq).slice(0, 5).forEach(([k, v]) => console.log(`    无焦点环: ${k} ×${v}`));
      }
    } catch (e) {
      results.push({ role, route, name, error: e.message.slice(0, 100) });
      console.log(`? ${name}: ERROR ${e.message.slice(0, 80)}`);
    }
    await ctx.close();
  }

  // A2: Esc 关闭弹窗（购物车删除确认 + 个人中心地址编辑）
  const escTests = [];
  const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
  const page = await ctx.newPage();
  try {
    await page.goto(BASE + '/login', { waitUntil: 'load' });
    await login(page, 'user');
    await page.goto(BASE + '/cart', { waitUntil: 'load' });
    await page.waitForTimeout(1800);
    const hasItem = await page.evaluate(() => document.querySelectorAll('.cart-item, .el-card').length > 0);
    if (hasItem) {
      // 找删除按钮点开确认弹窗
      const delBtn = await page.evaluate(() => {
        const btns = [...document.querySelectorAll('button')].filter((b) => b.offsetParent && /删除|移除/.test(b.innerText || ''));
        return btns.length ? btns[0].innerText : null;
      });
      if (delBtn) {
        await page.evaluate(() => {
          const b = [...document.querySelectorAll('button')].find((x) => x.offsetParent && /删除|移除/.test(x.innerText || ''));
          b && b.click();
        });
        await page.waitForTimeout(600);
        const opened = await page.evaluate(() => !!document.querySelector('.el-overlay, .el-dialog'));
        await page.keyboard.press('Escape');
        await page.waitForTimeout(400);
        const closed = await page.evaluate(() => !document.querySelector('.el-dialog:not([style*="display: none"])'));
        escTests.push({ scene: '购物车删除确认', opened, closed });
        console.log(`${opened && closed ? '✔' : '✗'} Esc 关闭购物车删除确认弹窗: opened=${opened} closed=${closed}`);
      }
    }
  } catch (e) { escTests.push({ scene: '购物车', error: e.message.slice(0, 80) }); }
  await ctx.close();

  await browser.close();
  const out = { results, escTests };
  fs.writeFileSync(OUT, JSON.stringify(out, null, 1));
  const total = results.length;
  const clean = results.filter((r) => r.noFocusRingCount === 0 && r.nameless.length === 0).length;
  console.log(`\n=== 汇总：${total} 路由，焦点环+名称全干净 ${clean} 个 ===`);
})().catch((e) => { console.error(e.message); process.exit(1); });
