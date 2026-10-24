'use strict';
/**
 * 供应商档案「主体四要素」前端校验（法定代表人 / 开户行）
 * - 列表必须有「主体要素（法人 / 开户行）」列
 * - 新增弹窗必须能录入法定代表人与开户行，保存后列表按该值回显
 * - 校验完删除本次造的供应商，不给演示数据留垃圾
 * 用法：BASE=http://127.0.0.1:3122 node tests/supplier_identity_ui_verify.cjs
 */
const playwright = require('playwright-core');

const BASE = process.env.BASE || 'http://127.0.0.1:3122';
const EDGE = process.env.EDGE || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = process.env.OUT || 'D:/biyesheji/fresh-ecommerce/docs/supplier_identity_ui.png';

const results = [];
function check(name, ok, detail) {
  results.push({ name, ok, detail });
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' ｜ ' + detail : ''}`);
}

const formInput = (label) =>
  `.el-dialog .el-form-item:has(> .el-form-item__label:text-is("${label}")) input`;

(async () => {
  const browser = await playwright.chromium.launch({
    executablePath: EDGE, args: ['--no-sandbox', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));

  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' });
  await page.fill('input[placeholder^="用户名"]', 'shop');
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('.submit-btn');
  await page.waitForTimeout(1500);
  check('商家登录成功进入档案页', !page.url().endsWith('/login'), page.url());

  await page.goto(`${BASE}/merchant/suppliers`, { waitUntil: 'networkidle' });
  await page.waitForSelector('.el-table__row', { timeout: 15000 });

  const headers = await page.$$eval('.el-table__header th', (els) => els.map((e) => e.textContent.trim()));
  const identCol = headers.find((h) => h.includes('主体要素'));
  check('列表有「主体要素（法人 / 开户行）」列', !!identCol, identCol || headers.join(' | '));

  const name = '主体要素UI校验-' + Date.now();
  await page.click('button:has-text("新增供应商")');
  await page.waitForSelector('.el-dialog:visible', { timeout: 8000 });

  const hasLegal = await page.locator(formInput('法定代表人')).count();
  const hasBank = await page.locator(formInput('开户行')).count();
  check('新增弹窗可录入法定代表人与开户行', hasLegal === 1 && hasBank === 1,
    `法人框=${hasLegal} 开户行框=${hasBank}`);

  await page.fill(formInput('供应商名称'), name);
  await page.fill(formInput('法定代表人'), '陈建国');
  await page.fill(formInput('开户行'), '中国银行福州鼓楼支行');
  await page.click('.el-dialog:visible button:has-text("保存")');
  await page.waitForTimeout(1500);

  const rowText = await page.$$eval('.el-table__row', (els) => els.map((e) => e.innerText));
  const hit = rowText.find((t) => t.includes(name));
  check('保存后列表回显法人/开户行', !!hit && hit.includes('陈建国') && hit.includes('中国银行福州鼓楼支行'),
    (hit || '（未找到该供应商行）').replace(/\s+/g, ' '));

  await page.screenshot({ path: OUT });

  if (hit) {
    const row = page.locator('.el-table__row', { hasText: name }).first();
    await row.locator('button:has-text("删除")').click();
    await page.waitForTimeout(600);
    await page.locator('.el-message-box:visible button.el-button--primary').first().click().catch(() => {});
    await page.waitForTimeout(1200);
    const left = await page.$$eval('.el-table__row', (els, n) => els.filter((e) => e.innerText.includes(n)).length, name);
    check('清理本次造的供应商', left === 0, `残留 ${left} 行`);
  }

  check('页面无 JS 异常', errors.length === 0, errors.join(' ｜ '));
  await browser.close();

  const failed = results.filter((r) => !r.ok);
  console.log(`\n合计 ${results.length} 项，PASS=${results.length - failed.length} FAIL=${failed.length}`);
  console.log('截图:', OUT);
  process.exit(failed.length ? 1 : 0);
})().catch((e) => {
  console.error('脚本异常:', e);
  process.exit(2);
});
