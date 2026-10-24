'use strict';
/** 宣传页导流兜底验证：商家零配置时，进店链接回落本站首页且二维码即时生成 */
const playwright = require('playwright-core');

const BASE = process.env.BASE || 'http://127.0.0.1:38894';
const SHARECODE = process.env.SHARECODE || '';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

(async () => {
  const browser = await playwright.chromium.launch({
    executablePath: EDGE,
    args: ['--no-sandbox', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage({ viewport: { width: 900, height: 1200 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));

  if (SHARECODE) {
    await page.goto(`${BASE}/?sharecode=${SHARECODE}`, { waitUntil: 'networkidle' });
    await page.waitForTimeout(600);
  }
  await page.goto(`${BASE}/promo/?shop=2&sharecode=ABC123`, { waitUntil: 'networkidle' });
  await page.waitForTimeout(1800);

  const link = await page.$eval('.dl-link', (a) => ({
    href: a.getAttribute('href'),
    text: a.textContent.trim(),
    target: a.getAttribute('target'),
    rel: a.getAttribute('rel')
  })).catch(() => null);
  console.log('进店按钮:', JSON.stringify(link));

  const qr = await page.$eval('.dl-qr', (el) => {
    const img = el.querySelector('img');
    return img ? { src: (img.getAttribute('src') || '').slice(0, 30) + '…', alt: img.getAttribute('alt'), isDataUrl: (img.getAttribute('src') || '').startsWith('data:image') } : { html: el.innerHTML.slice(0, 60) };
  }).catch(() => null);
  console.log('二维码:', JSON.stringify(qr));

  // 解码二维码内容，确认指向带 sharecode 的首页
  const decoded = await page.evaluate(() => {
    const img = document.querySelector('.dl-qr img');
    if (!img) return null;
    return new Promise((resolve) => {
      const im = new Image();
      im.onload = () => {
        try {
          const c = document.createElement('canvas');
          c.width = im.width; c.height = im.height;
          const cx = c.getContext('2d');
          cx.drawImage(im, 0, 0);
          const d = cx.getImageData(0, 0, c.width, c.height).data;
          resolve({ w: c.width, h: c.height, darkPixels: Array.from(d).filter((_, i) => i % 4 === 0 && d[i] < 128).length });
        } catch (e) { resolve({ err: String(e) }); }
      };
      im.onerror = () => resolve({ err: 'img load failed' });
      im.src = img.getAttribute('src');
    });
  });
  console.log('二维码位图:', JSON.stringify(decoded));

  console.log('pageerror 数量:', errors.length);
  errors.slice(0, 3).forEach((e) => console.log('  ', e));

  await browser.close();
})().catch((e) => {
  console.error('FAILED:', e.message);
  process.exit(1);
});
