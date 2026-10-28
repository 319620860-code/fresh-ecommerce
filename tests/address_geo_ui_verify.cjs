'use strict';
/**
 * 收货地址「定位坐标」UI 核验：弹窗可填、列表可见、编辑回填、保存后接口口径一致 + 截图
 * 用法：node tests/address_geo_ui_verify.cjs [baseUrl]
 */
const { chromium } = require('playwright-core');
const fs = require('fs');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const BASE = process.argv[2] || 'http://localhost:3000';
const OUT = 'docs/ui-audit/address-geo-20261026';
const RECEIVER = '坐标走查收件人';
const LAT = '30.6586';
const LNG = '104.0650';
fs.mkdirSync(OUT, { recursive: true });

const results = [];
function check(cond, name, extra = '') {
  results.push({ ok: !!cond, name, extra });
  console.log(`${cond ? '  ✔' : '  ✘'} ${name}${extra ? '  — ' + extra : ''}`);
}

(async () => {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1100 } });
  const page = await ctx.newPage();
  const errors = [];
  const badResponses = [];
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('response', (r) => { if (r.status() >= 400) badResponses.push(`${r.status()} ${r.url()}`); });

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.fill('input[placeholder^="用户名"]', 'user');
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  await page.waitForTimeout(1200);

  await page.goto(BASE + '/profile', { waitUntil: 'networkidle' });
  await page.waitForSelector('.addr-item', { timeout: 20000 });

  await page.locator('button:has-text("新增收货地址")').first().click();
  await page.waitForSelector('.el-dialog:visible', { timeout: 10000 });
  // Element Plus 弹窗淡入约 300ms，等足再截图/断言，避免抓到中间态被误判
  await page.waitForTimeout(600);
  const dialog = page.locator('.el-dialog:visible');

  const geoRow = dialog.locator('.addr-geo-row');
  check(await geoRow.locator('input').count() === 2, '定位坐标为两个可输入框（非只读占位）');
  const latInput = geoRow.locator('input').nth(0);
  const lngInput = geoRow.locator('input').nth(1);
  check((await latInput.getAttribute('placeholder') || '').includes('纬度'), '纬度框有示例占位',
    await latInput.getAttribute('placeholder'));
  check((await lngInput.getAttribute('placeholder') || '').includes('经度'), '经度框有示例占位',
    await lngInput.getAttribute('placeholder'));
  const latReadonly = await latInput.getAttribute('readonly');
  const latDisabled = await latInput.isDisabled();
  check(!latReadonly && !latDisabled, '纬度框可直接编辑', `readonly=${latReadonly} disabled=${latDisabled}`);
  const hintText = (await dialog.locator('.addr-geo-hint').innerText()).replace(/\s+/g, ' ').trim();
  check(hintText.includes('选填') && hintText.includes('就近派单'), '口径说明可见', hintText.slice(0, 46) + '…');

  async function fillByLabel(label, value) {
    const item = dialog.locator('.el-form-item').filter({ has: page.locator('.el-form-item__label', { hasText: label }) });
    await item.locator('input, textarea').first().fill(value);
  }
  await fillByLabel('收货人', RECEIVER);
  await fillByLabel('电话', '13800001234');
  await dialog.locator('input[placeholder="省"]').fill('四川省');
  await dialog.locator('input[placeholder="市"]').fill('成都市');
  await dialog.locator('input[placeholder="区/县"]').fill('武侯区');
  await fillByLabel('详细地址', '坐标走查路 1 号');
  await latInput.fill(LAT);
  await lngInput.fill(LNG);
  await page.locator('.el-dialog:visible').screenshot({ path: `${OUT}/01-dialog-geo-inputs.png` });

  await dialog.locator('.el-dialog__footer button:has-text("保存")').click();
  await page.waitForTimeout(1500);
  check(await page.locator('.el-dialog:visible').count() === 0, '保存后弹窗关闭');

  const item = page.locator('.addr-item').filter({ hasText: RECEIVER }).first();
  check(await item.count() === 1, '新地址出现在列表', RECEIVER);
  const tag = (await item.locator('.addr-geo-tag').innerText()).replace(/\s+/g, ' ').trim();
  check(tag.includes(`${LAT}, ${LNG}`) && tag.includes('就近派单'),
    '列表直接展示已存坐标与用途（不是只能靠接口回查）', tag);
  await page.locator('.addr-section').screenshot({ path: `${OUT}/02-list-geo-tag.png` });

  const apiRow = await page.evaluate(async (receiver) => {
    const token = localStorage.getItem('token') || localStorage.getItem('fresh_token');
    const res = await fetch('/api/addresses', { headers: { Authorization: 'Bearer ' + token } });
    const body = await res.json();
    return (body.data || []).find((a) => a.receiver === receiver) || null;
  }, RECEIVER);
  check(apiRow && Number(apiRow.latitude) === Number(LAT) && Number(apiRow.longitude) === Number(LNG),
    '接口回读坐标与填写值一致', apiRow ? `lat=${apiRow.latitude} lng=${apiRow.longitude}` : '未找到该地址');

  await item.locator('button:has-text("编辑")').click();
  await page.waitForSelector('.el-dialog:visible', { timeout: 10000 });
  await page.waitForTimeout(600);
  const editDialog = page.locator('.el-dialog:visible');
  const editLat = await editDialog.locator('.addr-geo-row input').nth(0).inputValue();
  const editLng = await editDialog.locator('.addr-geo-row input').nth(1).inputValue();
  // 后端按数值回传（104.0650 → 104.065），比对数值而非字符串，避免把尾零差异当成缺陷
  check(Number(editLat) === Number(LAT) && Number(editLng) === Number(LNG),
    '编辑弹窗回填已存坐标（保留编辑入口）', `${editLat} / ${editLng}`);
  await editDialog.screenshot({ path: `${OUT}/03-dialog-edit-prefill.png` });
  await editDialog.locator('.el-dialog__footer button:has-text("取消")').click();
  await page.waitForTimeout(600);

  // 越界坐标：前端不做数值校验时，后端返回的中文错误必须在弹窗上可见
  await item.locator('button:has-text("编辑")').click();
  await page.waitForSelector('.el-dialog:visible', { timeout: 10000 });
  await page.waitForTimeout(600);
  await page.locator('.el-dialog:visible .addr-geo-row input').nth(0).fill('91');
  await page.locator('.el-dialog:visible .el-dialog__footer button:has-text("保存")').click();
  await page.waitForTimeout(1200);
  const toastTexts = await page.locator('.el-message').allInnerTexts();
  const geoErrShown = toastTexts.join(' ').includes('纬度');
  check(geoErrShown, '纬度越界时后端提示可见（未静默失败）', toastTexts.join(' / ').slice(0, 60));
  await page.locator('.el-dialog:visible .addr-geo-row input').nth(0).fill(LAT);
  await page.locator('.el-dialog:visible .el-dialog__footer button:has-text("取消")').click();
  await page.waitForTimeout(600);

  const cleaned = await page.evaluate(async (id) => {
    const token = localStorage.getItem('token') || localStorage.getItem('fresh_token');
    const res = await fetch('/api/addresses/' + id, { method: 'DELETE', headers: { Authorization: 'Bearer ' + token } });
    return (await res.json()).code;
  }, apiRow.id);
  check(cleaned === 200, '测试地址已清理', `DELETE code=${cleaned}`);

  check(errors.length === 0, '无 JS 运行时错误', errors.slice(0, 3).join(' | '));
  check(badResponses.length === 0, '无 ≥400 响应', badResponses.slice(0, 3).join(' | '));

  await browser.close();
  const passed = results.filter((r) => r.ok).length;
  console.log(`\n结果: ${passed}/${results.length} 通过`);
  console.log(`截图: ${OUT}/01-dialog-geo-inputs.png、02-list-geo-tag.png、03-dialog-edit-prefill.png`);
  process.exit(passed === results.length ? 0 : 1);
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
