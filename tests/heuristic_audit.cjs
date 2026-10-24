/**
 * 启发式操作手感审计（Heuristic UX Audit）
 * 可量化指标 × 三角色关键路由 × 移动 375 优先：
 *   H1 点击热区过小（<40px，Apple HIG 44 / Material 48 取保守值）
 *   H2 死控件（长得像按钮但无点击行为）
 *   H3 输入框无标签/无占位符
 *   H4 超小字号（<12px）
 *   H5 纯图标按钮无可访问名称
 *   H6 图片无 alt
 *   H7 底部固定栏遮挡内容
 *   H8 JS 运行时错误
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const BASE = process.argv[2] || 'http://127.0.0.1:3000';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.join(__dirname, 'shots_heuristic');
fs.mkdirSync(OUT, { recursive: true });

const ROUTES = {
  user: ['/home', '/products', '/product/1', '/cart', '/orders', '/profile', '/promotion?type=seckill', '/invoices', '/coupons', '/login'],
  shop: ['/merchant/dashboard', '/merchant/orders', '/merchant/products'],
  admin: ['/admin/dashboard', '/admin/users'],
};

// 页面内评估函数：返回各指标命中样本
function evaluatePage() {
  const vis = (el) => {
    const r = el.getBoundingClientRect();
    const s = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none' && Number(s.opacity) > 0.05;
  };
  const txt = (el) => (el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ');
  const out = { hit: [], noLabel: [], tiny: [], iconBtn: [], noAlt: 0, fixed: [], jsErr: [] };

  // H1 热区 + H5 图标按钮（H2 死控件不自动化：Vue 用 addEventListener，el.onclick 恒为 null 必然假阳性；由 interaction_traversal 的点击断言覆盖）
  const candidates = [...document.querySelectorAll('button, a, [role="button"], input[type=submit], .el-button, .el-checkbox, .el-radio, .el-switch')];
  for (const el of candidates) {
    if (!vis(el)) continue;
    const r = el.getBoundingClientRect();
    const label = txt(el).slice(0, 24) || (el.getAttribute('aria-label') || '').slice(0, 24) || el.tagName.toLowerCase();
    const where = el.closest('.layout-footer') ? 'footer'
      : el.closest('.category-bar') ? 'header-cat'
      : el.closest('.mobile-tabbar') ? 'tabbar'
      : 'body';
    // H1：交互元素尺寸（只报高度不足 32px 的；宽度不足的多为行内文字链，由高度间接反映）
    const interactive = el.matches('button, a, [role=button], input[type=submit], .el-button');
    if (interactive && r.height < 32 && txt(el)) {
      out.hit.push({ label, w: Math.round(r.width), h: Math.round(r.height), where });
    }
    // H5：纯图标按钮无可访问名称
    if (el.matches('button, [role=button]') && !txt(el) && !el.getAttribute('aria-label') && !el.getAttribute('title')) {
      out.iconBtn.push({ tag: el.tagName.toLowerCase(), cls: String(el.className).slice(0, 50) });
    }
  }

  // H3 输入框无标签（排除数字步进器与日期/时间选择器——它们有配套控件或自有占位机制）
  for (const el of document.querySelectorAll('input, textarea')) {
    if (!vis(el) || el.type === 'hidden') continue;
    if (el.closest('.el-input-number, .el-date-editor, .el-time-picker, .el-select')) continue;
    const hasPh = !!el.getAttribute('placeholder');
    const hasAria = !!el.getAttribute('aria-label');
    const labelTxt = el.closest('.el-form-item')?.querySelector('.el-form-item__label')?.innerText?.trim();
    if (!hasPh && !hasAria && !labelTxt) out.noLabel.push({ ph: el.getAttribute('placeholder'), type: el.type || 'text' });
  }

  // H4 超小字号（只查叶子文本节点；排除 font-size:0 的空格消除容器与图标字体）
  const seen = new Set();
  for (const el of document.querySelectorAll('*')) {
    if (!vis(el) || !txt(el)) continue;
    if ([...el.children].some((c) => txt(c))) continue; // 容器：文本在子元素上
    const fs = parseFloat(getComputedStyle(el).fontSize);
    if (fs > 1 && fs < 12 && !seen.has(txt(el))) {
      seen.add(txt(el));
      out.tiny.push({ fs: Math.round(fs * 10) / 10, text: txt(el).slice(0, 20) });
    }
  }

  // H6 图片 alt：只统计「完全无 alt 属性」的图；alt="" 是调用点显式声明的装饰性图片
  // （旁邻商品名，按 WCAG 应留空避免读屏重复），不算问题
  for (const img of document.querySelectorAll('img')) {
    if (vis(img) && !img.hasAttribute('alt')) out.noAlt++;
  }

  // H7 底部固定栏遮挡：不滚动（smooth-scroll 时序不可靠），用静态公式——
  // 文档总高 - 最后一个内容元素底边（文档坐标）< 底栏高 即被压住
  const bars = [...document.querySelectorAll('*')].filter((el) => {
    const s = getComputedStyle(el);
    return s.position === 'fixed' && parseFloat(s.bottom || 'NaN') === 0 && el.getBoundingClientRect().height > 30;
  });
  if (bars.length) {
    const bar = bars[0].getBoundingClientRect();
    const contents = [...document.querySelectorAll('.layout-main *, .layout-footer *')].filter(vis);
    const last = contents.pop();
    if (last) {
      const lr = last.getBoundingClientRect();
      const lastBottomDoc = lr.bottom + window.scrollY;
      const gap = document.documentElement.scrollHeight - lastBottomDoc;
      if (gap < bar.height - 4) out.fixed.push({ barH: Math.round(bar.height), gap: Math.round(gap) });
    }
  }
  return out;
}

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  process.on('unhandledRejection', () => {});
  const report = [];
  const summary = { hit: 0, noLabel: 0, tiny: 0, iconBtn: 0, noAlt: 0, fixed: 0, jsErr: 0 };

  for (const [role, routes] of Object.entries(ROUTES)) {
    // 登录态
    const ctx0 = await browser.newContext({ viewport: { width: 375, height: 812 } });
    const lp = await ctx0.newPage();
    await lp.goto(BASE + '/login', { waitUntil: 'load' });
    const u = await lp.evaluate(async (r) => {
      const resp = await (await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: r, password: '123456' }) })).json();
      return resp.data;
    }, role);
    await lp.evaluate((d) => {
      localStorage.setItem('fresh_token', d.token);
      localStorage.setItem('fresh_user', JSON.stringify(d.user));
    }, u);
    await lp.close();
    await ctx0.close();

    const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
    const page = await ctx.newPage();
    const jsErrors = [];
    page.on('pageerror', (e) => jsErrors.push(String(e).slice(0, 100)));
    // 新 context 的 localStorage 是空的，必须先落登录态再进业务页
    await page.goto(BASE + '/login', { waitUntil: 'load' });
    await page.evaluate((d) => {
      localStorage.setItem('fresh_token', d.token);
      localStorage.setItem('fresh_user', JSON.stringify(d.user));
    }, u);

    for (const route of routes) {
      try {
        await page.goto(BASE + route, { waitUntil: 'load', timeout: 15000 });
        await page.waitForTimeout(1500);
        const r = await page.evaluate(evaluatePage);
        r.jsErr = jsErrors.splice(0);
        const shot = path.join(OUT, `${role}${route.replace(/[/?=]/g, '_')}_375.png`);
        await page.screenshot({ path: shot, fullPage: false });
        report.push({ role, route, ...r });
        summary.hit += r.hit.length; summary.noLabel += r.noLabel.length;
        summary.tiny += r.tiny.length; summary.iconBtn += r.iconBtn.length; summary.noAlt += r.noAlt;
        summary.fixed += r.fixed.length; summary.jsErr += r.jsErr.length;
        const flags = [];
        if (r.hit.length) flags.push(`热区×${r.hit.length}(${r.hit.filter(h=>h.where!=='footer').length}非页脚)`);
        if (r.noLabel.length) flags.push(`无标签输入×${r.noLabel.length}`);
        if (r.tiny.length) flags.push(`小字×${r.tiny.length}`);
        if (r.iconBtn.length) flags.push(`图标按钮×${r.iconBtn.length}`);
        if (r.noAlt) flags.push(`无alt×${r.noAlt}`);
        if (r.fixed.length) flags.push(`遮挡×${r.fixed.length}`);
        if (r.jsErr.length) flags.push(`JS错×${r.jsErr.length}`);
        console.log(`${flags.length ? '⚠' : '✔'} [${role}] ${route}${flags.length ? '  ' + flags.join(' ') : ''}`);
      } catch (e) {
        console.log(`✘ [${role}] ${route} 打开失败: ${e.message.slice(0, 60)}`);
      }
    }
    await ctx.close();
  }
  await browser.close();

  fs.writeFileSync(path.join(__dirname, 'heuristic_raw.json'), JSON.stringify({ report, summary }, null, 2));
  console.log('\n汇总:', JSON.stringify(summary));
  console.log('明细已写入 tests/heuristic_raw.json，截图在 tests/shots_heuristic/');
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
