'use strict';
/**
 * 走查收尾：清掉本会话在线上留下的测试痕迹（地址「线上九点走查」/ 残留待支付单），并回读最终状态
 * 用法：node tests/live_walk_cleanup.cjs
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const f = path.resolve(__dirname, '..', 'web-online', 'runtime.env');
const SC = process.env.LIVE_SC || fs.readFileSync(f, 'utf8').replace(/\r/g, '').match(/ALIPAY_RETURN_URL=[^\n]*[?&]sharecode=([^&\s]+)/)[1];
const BASE = process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host';

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  const page = await ctx.newPage();
  const go = async (p) => { await page.goto(p + (p.includes('?') ? '&' : '?') + 'sharecode=' + encodeURIComponent(SC), { waitUntil: 'networkidle', timeout: 60000 }); await page.waitForTimeout(1000); };
  await go(BASE + '/login');
  await page.fill('input[placeholder^="用户名"]', 'user');
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  for (let i = 0; i < 24; i++) { if (!page.url().includes('/login')) break; await page.waitForTimeout(800); }
  if (page.url().includes('/login')) throw new Error('登录失败');

  const api = async (p, o = {}) => page.evaluate(async ([pp, mm, bb]) => {
    const r = await fetch('/api' + pp, { method: mm, headers: { 'Content-Type': 'application/json' }, body: bb === undefined ? undefined : JSON.stringify(bb) });
    return await r.json().catch(() => null);
  }, [p, o.method || 'GET', o.body]);

  const addrs = (await api('/addresses')).data || [];
  const junk = addrs.filter((a) => a.receiver === '线上九点走查');
  for (const a of junk) await api(`/addresses/${a.id}`, { method: 'DELETE' });
  const left = ((await api('/addresses')).data || []).map((a) => `${a.receiver}/${a.province}${a.city}${a.district}/冷链=${a.inColdZone}`);
  console.log(`删除走查测试地址 ${junk.length} 条，剩余 ${left.length} 条：`, left.join(' ; '));

  const ords = (((await api('/orders?page=1&size=12')).data || {}).records) || [];
  const created = ords.filter((o) => o.status === 'CREATED');
  for (const o of created) await api(`/orders/${o.orderNo}/cancel`, { method: 'POST', body: { reason: '走查残留清理' } });
  console.log(`清理待支付残留 ${created.length} 笔`);
  const after = (((await api('/orders?page=1&size=12')).data || {}).records) || [];
  console.log('走查产生的夹具单现状：', after.filter((o) => /F20261101/.test(o.orderNo)).map((o) => `${o.orderNo}:${o.status}${o.refundStatus ? '/' + o.refundStatus : ''}`).join(' ; ') || '(无)');
  await browser.close();
})().catch((e) => { console.error('异常：', e.message); process.exit(1); });
