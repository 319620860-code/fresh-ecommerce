/* 诊断「大字」按钮附近遮挡：在 1080 视口 + 大字模式下量测 header 元素几何 */
const { chromium } = require('playwright-core');

const BASE = process.argv[2] || 'http://localhost:8081';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const page = await browser.newPage({ viewport: { width: 1080, height: 700 } });
  await page.goto(BASE + '/home?' + require('./lib/live-site.cjs').scParam(), { waitUntil: 'domcontentloaded', timeout: 30000 });
  await page.waitForTimeout(2500);

  // 开启大字模式
  await page.evaluate(() => localStorage.setItem('fresh-large-font', '1'));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2500);

  const info = await page.evaluate(() => {
    const box = (sel) => {
      const el = document.querySelector(sel);
      if (!el) return null;
      const r = el.getBoundingClientRect();
      const cs = getComputedStyle(el);
      return { sel, x: +r.x.toFixed(1), w: +r.width.toFixed(1), right: +r.right.toFixed(1),
               text: (el.textContent || '').trim().slice(0, 12),
               zoom: cs.zoom, overflow: cs.overflow, display: cs.display };
    };
    return {
      vw: window.innerWidth,
      largeFont: document.documentElement.classList.contains('large-font'),
      items: [
        box('.header-search'),
        box('.search-input'),
        box('.header-search .el-button'),
        box('.font-toggle'),
        box('.header-right'),
        box('.notification-bell, [class*="bell" i], [class*="notification" i]'),
      ],
    };
  });
  console.log(JSON.stringify(info, null, 2));
  await page.screenshot({ path: 'docs/test-report/_largefont_1080_diag.png', clip: { x: 0, y: 0, width: 1080, height: 140 } });
  await browser.close();
})().catch((e) => { console.error('ERR', e.message); process.exit(1); });
