const { chromium } = require('playwright-core');
const EXEC = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

(async () => {
  const browser = await chromium.launch({
    executablePath: EXEC,
    headless: true,
    args: ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  const errors = [];
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
  page.on('pageerror', (e) => errors.push('PAGEERR: ' + e.message));

  await page.goto('http://127.0.0.1:4599/login?tab=register&role=MERCHANT', { waitUntil: 'load' });
  await page.waitForSelector('.el-tabs__item.is-active', { timeout: 10000 });
  await page.waitForTimeout(1200);

  const activeTab = await page.$eval('.el-tabs__item.is-active', (el) => el.textContent.trim()).catch(() => null);
  const merchantChecked = await page.evaluate(() => {
    const radios = [...document.querySelectorAll('.el-radio')];
    const m = radios.find((r) => r.textContent.includes('商家入驻'));
    return m ? m.classList.contains('is-checked') : null;
  });
  const regPaneVisible = await page.evaluate(() => {
    const pane = document.querySelector('.reg-pane');
    if (!pane) return false;
    const r = pane.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  });
  const shopNameVisible = await page.evaluate(() => {
    const inputs = [...document.querySelectorAll('.reg-pane input')];
    return inputs.some((inp) => (inp.placeholder || '').includes('店铺名称'));
  });

  console.log('ACTIVE_TAB=' + activeTab);
  console.log('MERCHANT_CHECKED=' + merchantChecked);
  console.log('REG_PANE_VISIBLE=' + regPaneVisible);
  console.log('SHOP_NAME_FIELD=' + shopNameVisible);
  console.log('CONSOLE_ERRORS=' + JSON.stringify(errors.slice(0, 5)));

  await page.screenshot({ path: 'tools/merchant_entry_check.png' });
  await browser.close();

  const ok = activeTab === '注册' && merchantChecked === true && regPaneVisible === true && shopNameVisible === true;
  console.log(ok ? 'VERIFY_PASS' : 'VERIFY_FAIL');
  process.exit(ok ? 0 : 1);
})().catch((e) => { console.error('ERR', e); process.exit(2); });
