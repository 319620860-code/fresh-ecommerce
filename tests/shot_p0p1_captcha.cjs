// P0/P1 验证：登录页图形验证码渲染 + 无 console 错误
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const OUT = path.join(__dirname, '..', 'docs', 'ui-audit', 'p0p1-captcha');
fs.mkdirSync(OUT, { recursive: true });

(async () => {
  const browser = await chromium.launch({
    executablePath: 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    headless: true
  });
  const page = await browser.newPage({ viewport: { width: 1280, height: 860 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()); });

  const BASE = 'http://localhost:8081';
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.evaluate(() => localStorage.clear());
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.waitForTimeout(800);

  // 切到「验证码登录」页签，展示图形验证码
  await page.locator('.el-tabs__item:has-text("验证码登录")').click();
  await page.waitForTimeout(600);

  const captchaImg = page.locator('img.captcha-img').first();
  const cnt = await captchaImg.count();
  let src = '';
  if (cnt > 0) src = await captchaImg.getAttribute('src');
  const isDataUri = typeof src === 'string' && src.startsWith('data:image/png;base64,');

  await page.screenshot({ path: path.join(OUT, 'login_sms_captcha.png'), fullPage: true });

  console.log('CAPTCHA_IMG_PRESENT:', cnt > 0);
  console.log('CAPTCHA_IS_DATA_URI:', isDataUri);
  console.log('CONSOLE_ERRORS:', errors.length ? errors.join(' | ') : 'none');

  await browser.close();
  if (cnt === 0 || !isDataUri) process.exit(2);
})().catch((e) => { console.error(e); process.exit(1); });
