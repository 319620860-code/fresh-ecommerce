'use strict';
/**
 * 补充取证：管理端「资金与发票」两张关键视图
 *  1) 提现审核 → 已打款：看流水号 / 打款凭证 / 打款时间三列是否真有值
 *  2) 发票管理：看开票后的票据行
 * 用法：node tests/live_finance_shots.cjs
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const OUT = path.resolve(__dirname, 'ui_live_9p');
const f = path.resolve(__dirname, '..', 'web-online', 'runtime.env');
const SC = (process.env.LIVE_SC || fs.readFileSync(f, 'utf8').replace(/\r/g, '').match(/ALIPAY_RETURN_URL=[^\n]*[?&]sharecode=([^&\s]+)/)[1]);
const BASE = process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host';

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await ctx.newPage();
  const go = async (p) => { await page.goto(p + (p.includes('?') ? '&' : '?') + 'sharecode=' + encodeURIComponent(SC), { waitUntil: 'networkidle', timeout: 60000 }); await page.waitForTimeout(1200); };
  await go(BASE + '/login');
  await page.fill('input[placeholder^="用户名"]', 'admin');
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  for (let i = 0; i < 24; i++) { if (!page.url().includes('/login')) break; await page.waitForTimeout(800); }
  if (page.url().includes('/login')) throw new Error('管理员登录失败');

  await go(BASE + '/admin/finance');
  const clickTxt = async (sel) => { const b = page.locator(sel).first(); if (await b.count()) { await b.click(); await page.waitForTimeout(1800); return true; } return false; };
  const radio = async (t) => { const r = page.locator(`.el-radio-button__inner:has-text("${t}")`).first(); if (await r.count()) { await r.click(); await page.waitForTimeout(1800); return true; } return false; };
  console.log('  状态筛选「全部」命中=', await radio('全部'));
  console.log('  状态筛选「已打款」命中=', await radio('已打款'));
  await page.waitForTimeout(1500);
  await page.screenshot({ path: path.join(OUT, '30_p8_withdraw_paid.png') });
  const rows = await page.evaluate(() => [...document.querySelectorAll('.el-table__body tbody tr')].slice(0, 5).map((tr) =>
    [...tr.querySelectorAll('td')].map((td) => td.innerText.trim()).join(' | ')));
  console.log('已打款行：');
  rows.forEach((r) => console.log('  ', r.slice(0, 190)));

  console.log('  页签「发票管理」命中=', await clickTxt('.el-tabs__item:has-text("发票管理")'));
  await page.waitForTimeout(1600);
  await page.screenshot({ path: path.join(OUT, '31_p6_invoice_admin.png') });
  const inv0 = await page.evaluate(() => [...document.querySelectorAll('.el-table__body tbody tr')].slice(0, 4).map((tr) =>
    [...tr.querySelectorAll('td')].map((td) => td.innerText.trim()).join(' | ')));
  console.log('发票行（默认筛选）：');
  inv0.forEach((r) => console.log('  ', r.slice(0, 190)));
  console.log('  状态筛选「已开票」命中=', await radio('已开票'));
  console.log('  状态筛选「已红冲」命中=', await radio('已红冲'));
  console.log('  状态筛选「全部」命中=', await radio('全部'));
  await page.waitForTimeout(1600);
  await page.screenshot({ path: path.join(OUT, '32_p6_invoice_issued.png') });
  // 只看当前可见页签里的表格，避免抓到提现页签的表
  const inv = await page.evaluate(() => {
    const pane = [...document.querySelectorAll('.el-tab-pane')].find((p) => p.style.display !== 'none');
    return [...(pane || document).querySelectorAll('.el-table__body tbody tr')].slice(0, 5).map((tr) =>
      [...tr.querySelectorAll('td')].map((td) => td.innerText.trim()).join(' | '));
  });
  console.log('已开票行：');
  inv.forEach((r) => console.log('  ', r.slice(0, 200)));
  await browser.close();
})().catch((e) => { console.error('异常：', e.message); process.exit(1); });
