'use strict';
/**
 * 宣传页导流「只看这家店」筛选校验
 * - /products?merchant=N 必须带出可关闭的店铺筛选条，且店名来自列表返回的 merchantName
 * - 列表请求必须真的带上 merchantId，返回的商品必须全部属于该商家
 * - 点筛选条上的关闭按钮后，URL 与请求都必须去掉商家条件
 * 用法：BASE=http://127.0.0.1:3124 node tests/merchant_filter_check.cjs
 */
const playwright = require('playwright-core');

const BASE = process.env.BASE || 'http://127.0.0.1:3124';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const OUT = process.env.OUT || 'D:/biyesheji/fresh-ecommerce/docs/merchant_filter_check.png';

const results = [];
function check(name, ok, detail) {
  results.push({ name, ok, detail });
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' ｜ ' + detail : ''}`);
}

(async () => {
  const browser = await playwright.chromium.launch({
    executablePath: EDGE,
    args: ['--no-sandbox', '--disable-dev-shm-usage']
  });
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));

  // 店铺 id 从商品列表取（两套后端都有 merchantId/merchantName），不依赖只存在于演示后端的品牌馆接口
  const any = await (await fetch(`${BASE}/api/products?size=1`)).json();
  const first = (any.data.records || [])[0];
  if (!first || !first.merchantId) throw new Error('商品列表里没有带商家的商品，无法校验店铺筛选');
  const shop = { id: first.merchantId, shopName: first.merchantName };

  const apiCalls = [];
  page.on('request', (r) => {
    const u = r.url();
    if (u.includes('/api/products?')) apiCalls.push(u);
  });

  await page.goto(`${BASE}/products?merchant=${shop.id}`, { waitUntil: 'networkidle' });
  await page.waitForTimeout(900);

  const filtered = apiCalls.find((u) => u.includes('merchantId=' + shop.id));
  check('列表请求带上 merchantId', !!filtered, filtered || apiCalls.join(' | '));

  const body = await (await fetch(`${BASE}/api/products?merchantId=${shop.id}&size=100`)).json();
  const records = body.data.records || [];
  const foreign = records.filter((p) => p.merchantId !== shop.id);
  check('返回商品全部属于该商家', records.length > 0 && foreign.length === 0,
    `total=${body.data.total} 越店=${foreign.length}`);

  const tags = await page.$$eval('.filter-row .el-tag', (els) => els.map((e) => e.textContent.trim()));
  const tagText = tags.find((t) => t.includes('只看')) || '';
  check('店铺筛选条可见且店名正确', tagText.includes(shop.shopName), tagText || '（筛选条未渲染）');

  await page.screenshot({ path: OUT });

  const cardCount = await page.$$eval('.product-card', (els) => els.length).catch(() => 0);
  check('商品网格按该店渲染', cardCount > 0, `卡片数=${cardCount}`);

  apiCalls.length = 0;
  await page.click('.filter-row .el-tag .el-tag__close').catch(() => {});
  await page.waitForTimeout(900);
  const urlAfter = page.url();
  check('关闭筛选后 URL 去掉 merchant', !urlAfter.includes('merchant='), urlAfter);
  const stillFiltered = apiCalls.some((u) => u.includes('merchantId='));
  check('关闭筛选后请求去掉 merchantId', !stillFiltered, apiCalls.join(' | '));
  const tagsAfter = await page.$$eval('.filter-row .el-tag', (els) => els.map((e) => e.textContent.trim()));
  check('关闭筛选后店铺筛选条消失', !tagsAfter.some((t) => t.includes('只看')), tagsAfter.join(' ｜ ') || '无标签');

  check('页面无 JS 异常', errors.length === 0, errors.join(' ｜ '));
  await browser.close();

  const failed = results.filter((r) => !r.ok);
  console.log(`\n合计 ${results.length} 项，PASS=${results.length - failed.length} FAIL=${failed.length}`);
  console.log('截图:', OUT);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(failed.length ? 1 : 0), 250);
})().catch((e) => {
  console.error('脚本异常:', e);
  process.exit(2);
});
