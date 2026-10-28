'use strict';
/**
 * 线上修复后截图（WorkBuddy 分享链接）。分享码由环境变量注入，不入库：
 *   SITE_BASE=https://<host> SHARECODE=<code> node tests/live_afternoon_fix_shots.cjs
 * 输出：docs/test-report/shots/live-20261025/*.png 与 live-afternoon-fix-shots.json
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const BASE = process.env.SITE_BASE;
const SC = process.env.SHARECODE;
if (!BASE || !SC) {
  console.error('缺少 SITE_BASE / SHARECODE');
  process.exit(2);
}
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = path.resolve(__dirname, '../docs/test-report/shots/live-20261025');
fs.mkdirSync(OUT, { recursive: true });

const results = [];
function log(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail: String(detail) });
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  — ' + detail : ''}`);
}
function withSc(p) {
  return BASE + p + (p.includes('?') ? '&' : '?') + 'sharecode=' + encodeURIComponent(SC);
}
async function go(page, p) {
  await page.goto(withSc(p), { waitUntil: 'networkidle', timeout: 45000 });
}
async function shot(page, name, opts = {}) {
  const file = path.join(OUT, name);
  await page.screenshot({ path: file, fullPage: !!opts.fullPage });
  return file;
}
async function uiLogin(page, username) {
  await go(page, '/login');
  await page.evaluate(() => localStorage.clear());
  await go(page, '/login');
  await page.fill('input[placeholder="用户名 / 手机号"]', username);
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  await page.waitForTimeout(2200);
}

// 脚本侧 API（独立 cookie jar）：用于在浏览器操作前制造前置条件
let apiCookie = '';
async function liveApi(method, p, body) {
  const url = withSc(p);
  const res = await fetch(url, {
    method,
    headers: { 'Content-Type': 'application/json', ...(apiCookie ? { Cookie: apiCookie } : {}) },
    body: body ? JSON.stringify(body) : undefined
  });
  for (const c of res.headers.getSetCookie ? res.headers.getSetCookie() : []) {
    const kv = c.split(';')[0];
    if (kv.startsWith('token=')) apiCookie = kv;
  }
  return res.json();
}
async function apiLogin(username) {
  const r = await liveApi('POST', '/api/auth/login', { username, password: '123456' });
  if (!r || r.code !== 200) throw new Error('live api login failed: ' + JSON.stringify(r).slice(0, 120));
}

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  const page = await ctx.newPage();
  const pageErrors = [];
  page.on('pageerror', (e) => pageErrors.push(e.message));

  // 网关预热：首个带码请求写 __wb_rsc cookie
  await go(page, '/');

  /* ================= 商家：A1/G1 智能补货建议供应商可选 ================= */
  await uiLogin(page, 'shop');
  await go(page, '/merchant/purchases');
  const sugCard = page.locator('.sug-card');
  await sugCard.waitFor({ timeout: 15000 });
  await page.waitForTimeout(800);
  const firstSelect = sugCard.locator('.el-table__body .el-select').first();
  if (await firstSelect.isVisible().catch(() => false)) {
    await firstSelect.click();
    await page.waitForTimeout(600);
    const dd = page.locator('.el-select-dropdown:visible').first();
    const items = dd.locator('.el-select-dropdown__item');
    const optCount = await items.count();
    const expiredOpt = dd.locator('.el-select-dropdown__item.is-disabled', { hasText: '资质过期' });
    const expiredCount = await expiredOpt.count();
    await shot(page, 'live-01-restock-supplier-select.png');
    const usable = dd.locator('.el-select-dropdown__item:not(.is-disabled)').first();
    const usableName = ((await usable.textContent().catch(() => '')) || '').trim();
    await usable.click();
    await page.waitForTimeout(600);
    const selText = ((await firstSelect.innerText().catch(() => '')) || '').replace(/\s+/g, ' ').trim();
    const chosen = await firstSelect.locator('input').inputValue().catch(() => '');
    const usableCount = optCount - expiredCount;
    log('A1 智能补货建议供应商可点选，过期项置灰', optCount > 0 && usableCount > 0 && expiredCount > 0
      && (!!usableName && (selText.includes(usableName) || chosen.includes(usableName))),
      `options=${optCount} usable=${usableCount} expiredDisabled=${expiredCount} picked=${usableName} shown=${selText || chosen}`);
    await page.keyboard.press('Escape');
    await page.waitForTimeout(300);
    // 未选供应商的行：一键生成必须被拦下，而不是静默生成待选供应商的采购单
    const tipRow = sugCard.locator('.el-table__body tr', { has: page.locator('.sug-sup-tip') }).first();
    if (await tipRow.isVisible().catch(() => false)) {
      await tipRow.getByRole('button', { name: '一键生成采购单' }).click();
      await page.waitForTimeout(700);
      const warn = (await page.locator('.el-message').first().textContent().catch(() => '')) || '';
      log('A1b 未选供应商时一键生成被拦截并给出下一步', /请先为.*选择供应商/.test(warn),
        warn.trim().slice(0, 70));
      await shot(page, 'live-01b-restock-no-supplier-blocked.png');
      await page.waitForTimeout(1600);
    } else {
      log('A1b 存在未选供应商的建议行', false, '所有建议行均已带默认供应商');
    }
  } else {
    log('A1 智能补货建议卡片可见', false, '未找到供应商选择器');
  }

  /* ================= 商家：A2 待入库单改供应商 ================= */
  await go(page, '/merchant/purchases');
  await page.waitForTimeout(1500);
  await shot(page, 'live-02-purchases-overview.png', { fullPage: true });
  const editBtn = page.locator('tr', { hasText: '待选供应商' }).getByRole('button', { name: '改供应商' }).first();
  const anyEditBtn = (await editBtn.isVisible().catch(() => false)) ? editBtn : page.getByRole('button', { name: '改供应商' }).first();
  if (await anyEditBtn.isVisible().catch(() => false)) {
    await anyEditBtn.click();
    await page.locator('.el-dialog').waitFor({ timeout: 8000 });
    await page.waitForTimeout(600);
    const dlgText = (await page.locator('.el-dialog').textContent().catch(() => '')) || '';
    log('A2 待入库单可改供应商/采购单价', /修改供应商/.test(dlgText) && /采购单价/.test(dlgText),
      dlgText.replace(/\s+/g, ' ').slice(0, 80));
    await page.locator('.el-dialog .el-select').first().click();
    await page.waitForTimeout(500);
    await shot(page, 'live-03-purchase-edit-supplier.png');
    await page.keyboard.press('Escape');
    await page.keyboard.press('Escape');
    await page.waitForTimeout(300);
  } else {
    log('A2 待入库单存在「改供应商」入口', false, '无待入库采购单');
  }

  /* ================= 商家：B1 超温曲线橙色 ================= */
  await go(page, '/merchant/cold-chain');
  await page.locator('.probe-card').first().waitFor({ timeout: 15000 });
  // 注入一条 WARN 采样，让「最近 3 条」窗口内必定含超温点
  const berry = page.locator('.probe-card', { hasText: '丹东' }).first();
  if (await berry.isVisible().catch(() => false)) {
    await berry.getByRole('button', { name: '注入超温' }).click();
    await page.waitForTimeout(1800);
    const warnCard = page.locator('.probe-card.probe-warn', { hasText: '丹东' }).first();
    await warnCard.click();
    await page.waitForTimeout(1200);
  }
  await page.locator('.chart canvas').first().waitFor({ timeout: 15000 });
  await page.waitForTimeout(1200);
  const orangePixels = await page.evaluate(() => {
    const c = document.querySelector('.chart canvas');
    if (!c) return -1;
    const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
    let n = 0;
    for (let i = 0; i < d.length; i += 4) {
      const r = d[i];
      const g = d[i + 1];
      const b = d[i + 2];
      if (r > 200 && g > 100 && g < 195 && b < 90) n++;
    }
    return n;
  });
  const warnVisible = (await page.locator('.warn-flag').count()) > 0;
  log('B1 温度曲线出现橙色超温段/超温标记', orangePixels > 0 && warnVisible,
    `orangePixels=${orangePixels} warnFlags=${await page.locator('.warn-flag').count()}`);
  await shot(page, 'live-04-coldchain-orange.png', { fullPage: true });

  /* ================= 商家：C2/C3 通知定位与模拟配送 ================= */
  await go(page, '/merchant/orders');
  await page.waitForTimeout(1200);
  async function clickSlaNotify() {
    await page.locator('.bell-btn').click();
    const item = page.locator('.noti-item', { hasText: '履约超时' }).first();
    await item.waitFor({ timeout: 8000 });
    await item.click();
    await page.waitForTimeout(1600);
  }
  await clickSlaNotify();
  const highlighted1 = (await page.locator('tr.order-locate').count()) > 0;
  log('C2 通知首次进入订单高亮', highlighted1, page.url());
  await shot(page, 'live-05-merchant-order-locate.png');
  await clickSlaNotify();
  const highlighted2 = (await page.locator('tr.order-locate').count()) > 0;
  log('C2 同订单二次点通知仍重新高亮定位', highlighted2 && /_locate=/.test(page.url()), page.url());
  await shot(page, 'live-06-merchant-order-locate-2.png');

  const simBtn = page.getByRole('button', { name: '模拟配送' }).first();
  if (await simBtn.isVisible().catch(() => false)) {
    await simBtn.click();
    await page.waitForTimeout(1200);
    const toast = (await page.locator('.el-message').textContent().catch(() => '')) || '';
    log('C3 模拟配送推进节点且不报订单不存在', /推进|成功/.test(toast) && !/不存在/.test(toast), toast.trim());
    await shot(page, 'live-07-simulate-delivery.png');
  } else {
    log('C3 模拟配送按钮可见', false, '未找到按钮');
  }

  /* ================= 用户：C1/E1 平台介入与通知二次点击 ================= */
  await uiLogin(page, 'user');
  await go(page, '/order/FDEMO0001SHIP');
  await page.waitForTimeout(1500);
  const escalate = page.getByRole('button', { name: /联系平台|申请平台介入/ }).first();
  if (await escalate.isVisible().catch(() => false)) {
    await escalate.click();
    await page.locator('.el-dialog').waitFor({ timeout: 8000 });
    await page.waitForTimeout(600);
    const t = (await page.locator('.el-dialog').textContent().catch(() => '')) || '';
    log('C1 超时订单联系平台弹窗含热线与工单状态/类型',
      /400-800-1234/.test(t) && /(配送严重超时|正在处理中)/.test(t), t.replace(/\s+/g, ' ').slice(0, 90));
    await shot(page, 'live-08-order-platform-entry.png');
    await page.keyboard.press('Escape');
    await page.waitForTimeout(500);
  } else {
    log('C1 联系平台入口可见', false, '未找到入口');
  }

  async function clickRejectNotify() {
    await page.locator('.bell-btn').click();
    const item = page.locator('.noti-item', { hasText: '退款申请已驳回' }).first();
    await item.waitFor({ timeout: 8000 });
    await item.click();
    await page.locator('.el-dialog').waitFor({ timeout: 8000 }).catch(() => {});
    await page.waitForTimeout(600);
    return (await page.locator('.el-dialog').textContent().catch(() => '')) || '';
  }
  const t1 = await clickRejectNotify();
  log('C1 驳回通知直达联系平台弹窗', /400-800-1234/.test(t1), t1.replace(/\s+/g, ' ').slice(0, 70));
  await shot(page, 'live-09-notify-escalate-first.png');
  await page.keyboard.press('Escape');
  await page.waitForTimeout(500);
  const t2 = await clickRejectNotify();
  log('E1 同页二次点同一通知仍弹窗（路由参数二次生效）', /400-800-1234/.test(t2), t2.replace(/\s+/g, ' ').slice(0, 70));
  await shot(page, 'live-10-notify-escalate-second.png');
  await page.keyboard.press('Escape');
  await page.waitForTimeout(400);

  /* ================= 用户：B2 冷链超温结算拦截 ================= */
  await apiLogin('shop');
  const inj = await liveApi('POST', '/api/cold-chain/simulate-breach?productId=3');
  log('B2 前置：注入最新超温采样', inj && inj.code === 200, JSON.stringify(inj?.data || inj).slice(0, 80));
  await go(page, '/order/confirm?productId=3&quantity=1');
  await page.waitForTimeout(2000);
  const submit = page.getByRole('button', { name: /提交订单|去支付/ }).first();
  if (await submit.isVisible().catch(() => false)) {
    await submit.click();
    const coldDlg = page.locator('.el-dialog', { hasText: '冷链温控异常' });
    const hasCold = await coldDlg.waitFor({ timeout: 8000 }).then(() => true).catch(() => false);
    if (!hasCold) {
      const t = (await page.locator('.el-message').textContent().catch(() => '')) || '';
      log('B2 超温结算被拦截（提示可见）', /温控|冷链/.test(t), t.trim());
    } else {
      const txt = (await coldDlg.textContent().catch(() => '')) || '';
      log('B2 超温结算弹窗给出可执行处理方式', /温控异常/.test(txt) && /(换购同类商品|到货提醒|移除该商品)/.test(txt),
        txt.replace(/\s+/g, ' ').slice(0, 110));
      await page.waitForTimeout(700);
    }
    await shot(page, 'live-11-cold-chain-block.png');
  } else {
    log('B2 结算提交按钮可见', false, page.url());
  }

  /* ================= 用户：E2 聚合页入口切换 ================= */
  await go(page, '/promotion?type=seckill');
  await page.locator('.promo-banner').waitFor({ timeout: 15000 });
  await page.waitForTimeout(800);
  await shot(page, 'live-12-promotion-seckill.png');
  await page.locator('.footer-link', { hasText: '产地预售' }).first().click();
  const presale = await page.locator('.promo-banner.mode-presale').waitFor({ timeout: 8000 })
    .then(() => true).catch(() => false);
  log('E2 页内切换入口后横幅/场次落预售', presale, page.url());
  await shot(page, 'live-13-promotion-presale.png');

  /* ================= 用户：D1 会员复购 ================= */
  await go(page, '/profile');
  await page.locator('.member-card').waitFor({ timeout: 15000 });
  await page.waitForTimeout(800);
  const card = (await page.locator('.member-card').textContent().catch(() => '')) || '';
  log('D1 会员卡展示近 90 天复购次数', /你近\s*90\s*天复购/.test(card), card.match(/你近[^；]*/)?.[0] || '');
  await page.locator('.member-card').screenshot({ path: path.join(OUT, 'live-14-member-repurchase.png') });
  await shot(page, 'live-15-profile-full.png');

  /* ================= 平台：D1 复购对比 + C1 介入工单 ================= */
  await uiLogin(page, 'admin');
  await go(page, '/admin/analytics');
  const rp = page.locator('.rp-compare-card').first();
  await rp.waitFor({ timeout: 15000 }).catch(() => {});
  await page.waitForTimeout(1500);
  const rpText = (await rp.textContent().catch(() => '')) || '';
  log('D1 平台复购卡含复购率与样本人数', /复购率/.test(rpText) && /人）/.test(rpText), rpText.replace(/\s+/g, ' ').slice(0, 120));
  await rp.screenshot({ path: path.join(OUT, 'live-16-admin-repurchase.png') }).catch(() => {});
  await shot(page, 'live-17-admin-analytics.png', { fullPage: true });

  await go(page, '/admin/interventions');
  await page.waitForTimeout(1500);
  const tableText = (await page.locator('.el-table').first().textContent().catch(() => '')) || '';
  log('C1 平台待办出现该介入工单', /FDEMO0001SHIP/.test(tableText) && /PT/.test(tableText), tableText.replace(/\s+/g, ' ').slice(0, 100));
  await shot(page, 'live-18-admin-interventions.png', { fullPage: true });

  log('页面无 JS 运行时错误', pageErrors.length === 0, pageErrors.slice(0, 3).join(' | '));

  await browser.close();
  fs.writeFileSync(path.resolve(__dirname, '../docs/test-report/live-afternoon-fix-shots.json'),
    JSON.stringify({ base: BASE, out: OUT, results, pageErrors, at: new Date().toISOString() }, null, 2));
  const failed = results.filter((r) => !r.ok);
  console.log(`\n线上截图：${results.length - failed.length}/${results.length} 项通过，图片目录 ${OUT}`);
  process.exit(failed.length ? 1 : 0);
})().catch((e) => {
  console.error(e);
  process.exit(2);
});
