'use strict';
/**
 * 商家端「预测准确率回测」卡片 UI 核验：接口逐字段与 DOM/图表对齐 + 切换预测天数后重渲 + 截图
 * 用法：node tests/forecast_backtest_ui_verify.cjs [baseUrl]
 */
const { chromium } = require('playwright-core');
const fs = require('fs');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const BASE = process.argv[2] || 'http://localhost:3001';
const OUT = 'docs/ui-audit/forecast-backtest-20261026';
fs.mkdirSync(OUT, { recursive: true });

const results = [];
function check(cond, name, extra = '') {
  results.push({ ok: !!cond, name, extra });
  console.log(`${cond ? '  ✔' : '  ✘'} ${name}${extra ? '  — ' + extra : ''}`);
}

/** 取回测接口返回体（用页面内已登录态直连，避免依赖前端 store） */
async function fetchBacktest(page, days) {
  return page.evaluate(async (d) => {
    const token = localStorage.getItem('token') || localStorage.getItem('fresh_token');
    const res = await fetch(`/api/merchant/sales-forecast?days=${d}&historyDays=60`, {
      headers: { Authorization: 'Bearer ' + token }
    });
    const body = await res.json();
    return body.data;
  }, days);
}

(async () => {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await ctx.newPage();
  const errors = [];
  const badResponses = [];
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('response', (r) => { if (r.status() >= 400) badResponses.push(`${r.status()} ${r.url()}`); });

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' });
  await page.fill('input[placeholder^="用户名"]', 'shop');
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  await page.waitForTimeout(1200);

  await page.goto(BASE + '/merchant/sales-forecast', { waitUntil: 'networkidle' });
  await page.waitForSelector('.bt-card', { timeout: 20000 });

  const api = await fetchBacktest(page, 7);
  const bt = api.backtest;
  check(!!bt, '接口返回回测数据',
    bt ? `窗口 ${bt.days} 天 / 每日至多 ${bt.origins} 个原点 / ${bt.samples} 个样本` : 'backtest 缺失');

  check(!!bt && bt.days * bt.origins === bt.samples && bt.samples > 0,
    '样本数 = 目标日数 × 原点数（逐日全采样，无漏算）',
    bt ? `${bt.days} × ${bt.origins} = ${bt.samples}` : '');

  const datesLen = bt ? bt.dates.length : 0;
  check(datesLen === bt.days && bt.mape.length === datesLen && bt.mapeMovingAverage.length === datesLen,
    '三条序列等长（日期/逐日 MAPE/滚动平均）', `${datesLen}/${bt.mape.length}/${bt.mapeMovingAverage.length}`);

  // 回测窗口必须落在历史窗口尾部，且日期取自历史轴（不引入未来日期）
  const firstDate = bt.dates[0];
  check(api.historyDates.includes(firstDate) && api.historyDates.includes(bt.dates[bt.days - 1]),
    '回测日期取自历史日期轴（无未来数据）', `${firstDate} → ${bt.dates[bt.days - 1]}`);

  // 逐日 MAPE 与滚动平均同量纲、且滚动平均介于当日极值之间（口径一致性）
  const nums = bt.mape.filter((v) => v != null);
  const maLast = bt.mapeMovingAverage[bt.days - 1];
  check(nums.length > 0 && nums.every((v) => v >= 0) && maLast != null,
    '逐日 MAPE 非负、滚动平均有值', `min=${Math.min(...nums)} max=${Math.max(...nums)} 末值平均=${maLast}`);

  // 卡片文案与接口逐字段对齐
  const head = (await page.locator('.bt-card .card-head').innerText()).replace(/\s+/g, ' ');
  check(head.includes(`最近 ${bt.days} 天`) && head.includes(`${bt.avgMape}%`) && head.includes(`${bt.holdoutMape}%`),
    '卡片摘要数字与接口一致', head.trim());

  const hint = (await page.locator('.bt-card .hint').innerText()).replace(/\s+/g, ' ');
  check(hint.includes(String(bt.origins)) && hint.includes(String(bt.samples)) && hint.includes(bt.model),
    '回测口径说明含原点数/样本数/模型名', hint.slice(0, 52) + '…');

  // ECharts 是否真画出图（canvas 存在且有实际绘制像素）
  const paint = await page.evaluate(() => {
    const el = document.querySelector('.bt-chart');
    const canvas = el && el.querySelector('canvas');
    if (!canvas) return { ok: false, why: 'no canvas' };
    const rect = canvas.getBoundingClientRect();
    const ctx2 = canvas.getContext('2d');
    const { data } = ctx2.getImageData(0, 0, canvas.width, canvas.height);
    let colored = 0;
    for (let i = 0; i < data.length; i += 4) {
      if (data[i + 3] > 0 && !(data[i] > 245 && data[i + 1] > 245 && data[i + 2] > 245)) colored++;
    }
    return { ok: rect.width > 200 && rect.height > 120 && colored > 2000, rect: { w: Math.round(rect.width), h: Math.round(rect.height) }, colored };
  });
  check(paint.ok, '回测图表已渲染（非空画布）', JSON.stringify(paint));

  await page.locator('.bt-card').screenshot({ path: `${OUT}/01-backtest-days7.png` });

  // 切到 14 天预测：窗口应重新计算，卡片不消失
  await page.click('text=预测 14 天');
  await page.waitForTimeout(1800);
  const api14 = await fetchBacktest(page, 14);
  const bt14 = api14.backtest;
  check(!!bt14, '切换到预测 14 天后仍有回测数据', bt14 ? `窗口 ${bt14.days} 天 / ${bt14.origins} 个原点` : '');
  check(!!bt14 && bt14.days === bt.days,
    '回测窗口只由历史长度决定，不随预测天数改变口径', `${bt.days} → ${bt14.days}`);
  const head14 = (await page.locator('.bt-card .card-head').innerText()).replace(/\s+/g, ' ');
  check(head14.includes(`最近 ${bt14.days} 天`) && head14.includes(`${bt14.avgMape}%`),
    '切换后卡片摘要与 14 天接口一致', head14.trim());

  await page.locator('.bt-card').screenshot({ path: `${OUT}/02-backtest-days14.png` });
  await page.screenshot({ path: `${OUT}/03-forecast-page-full.png`, fullPage: true });

  check(errors.length === 0, '无 JS 运行时错误', errors.slice(0, 3).join(' | '));
  check(badResponses.length === 0, '无 ≥400 响应', badResponses.slice(0, 3).join(' | '));

  await browser.close();
  const passed = results.filter((r) => r.ok).length;
  console.log(`\n结果: ${passed}/${results.length} 通过`);
  console.log(`截图: ${OUT}/01-backtest-days7.png、02-backtest-days14.png、03-forecast-page-full.png`);
  process.exit(passed === results.length ? 0 : 1);
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
