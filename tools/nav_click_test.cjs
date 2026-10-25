'use strict';
// 实证测试：点击各导航入口，记录实际落地 URL，与预期比对。
// 仅读本地 web-online 副本（base 通过环境变量 BASE 传入）。
const { chromium } = require('playwright-core');

const BASE = process.env.BASE || 'http://127.0.0.1:4599';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';

// 每个用例：label=按钮文案；sel=定位器；expectPath + expectQuery=预期落地
const CASES = [
  { group: '页脚-关于平台', label: '商家入驻', sel: ".footer-link:has-text('商家入驻')", expect: { path: '/login', query: { tab: 'register', role: 'MERCHANT' } } },
  { group: '页脚-关于平台', label: '冰鲜专区', sel: ".footer-link:has-text('冰鲜专区')", expect: { path: '/products', query: { freshnessLevel: 'COLD' } } },
  { group: '页脚-关于平台', label: '冷冻专区', sel: ".footer-link:has-text('冷冻专区')", expect: { path: '/products', query: { freshnessLevel: 'FROZEN' } } },
  { group: '页脚-关于平台', label: '新鲜度分级', sel: ".footer-link:has-text('新鲜度分级')", expect: { path: '/products', query: { freshnessLevel: 'FRESH' } } },
  { group: '页脚-特色服务', label: '限时秒杀', sel: ".footer-link:has-text('限时秒杀')", expect: { path: '/promotion', query: { type: 'seckill' } } },
  { group: '页脚-特色服务', label: '产地预售', sel: ".footer-link:has-text('产地预售')", expect: { path: '/promotion', query: { type: 'presale' } } },
  { group: '页脚-购物指南', label: '冷链商品', sel: ".footer-link:has-text('冷链商品')", expect: { path: '/products', query: { coldChain: 'true' } } },
  { group: '页脚-购物指南', label: '临期折扣', sel: ".footer-link:has-text('临期折扣')", expect: { path: '/products', query: { discount: 'true' } } },
  { group: '特色卡片', label: '秒杀预售', sel: ".feature-card:has-text('秒杀预售')", expect: { path: '/promotion', query: { type: 'seckill' } } },
  { group: '特色卡片', label: '产地预售', sel: ".feature-card:has-text('产地预售')", expect: { path: '/promotion', query: { type: 'presale' } } },
  { group: '特色卡片', label: '冷链配送', sel: ".feature-card:has-text('冷链配送')", expect: { path: '/products', query: { coldChain: 'true' } } },
  { group: '特色卡片', label: '新鲜度分级', sel: ".feature-card:has-text('新鲜度分级')", expect: { path: '/products', query: { freshnessLevel: 'FRESH' } } },
  { group: '特色卡片', label: '临期折扣提醒', sel: ".feature-card:has-text('临期折扣提醒')", expect: { path: '/products', query: { discount: 'true' } } },
  { group: '特色卡片', label: '品牌馆', sel: ".feature-card:has-text('品牌馆')", expect: { path: '/brand-hall', query: {} } },
  { group: '顶部菜单', label: '限时促销', sel: ".header-menu >> text=限时促销", expect: { path: '/promotion', query: { type: 'seckill' } } },
  { group: '顶部菜单', label: '全部商品', sel: ".header-menu >> text=全部商品", expect: { path: '/products', query: {} } },
  { group: '分类快捷', label: '分类首条', sel: ".category-link >> nth=0", expect: { path: '/products', query: { categoryId: '*' } } },
  { group: 'Hero-未登录', label: '立即登录选购', sel: ".hero-cta >> text=立即登录选购", expect: { path: '/login', query: {} } },
  { group: 'Hero-未登录', label: '先逛逛', sel: ".hero-btn-ghost >> text=先逛逛", expect: { path: '/products', query: {} } },
];

function parseQuery(search) {
  const q = {};
  const sp = new URLSearchParams(search);
  for (const [k, v] of sp.entries()) q[k] = v;
  return q;
}

function matchExpect(actual, expect) {
  if (actual.path !== expect.path) return `PATH 不符(实际 ${actual.path})`;
  const eq = expect.query;
  for (const k of Object.keys(eq)) {
    if (eq[k] === '*') {
      if (!(k in actual.query)) return `缺 query.${k}`;
    } else if ((actual.query[k] || '') !== eq[k]) {
      return `query.${k} 不符(实际 ${actual.query[k] || '∅'})`;
    }
  }
  return null;
}

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true });
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  const results = [];
  for (const c of CASES) {
    let actual = { path: 'ERR', query: {} };
    let err = null;
    try {
      await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector(c.sel, { timeout: 5000 });
      await page.click(c.sel, { timeout: 5000 });
      await page.waitForTimeout(700);
      const url = page.url();
      const u = new URL(url);
      actual = { path: u.pathname, query: parseQuery(u.search) };
    } catch (e) {
      err = e.message.split('\n')[0];
    }
    const mismatch = err ? 'CLICK_FAIL: ' + err : matchExpect(actual, c.expect);
    results.push({ group: c.group, label: c.label, expect: c.expect, actual, ok: !mismatch, detail: mismatch });
    console.log(`[${mismatch ? 'FAIL' : 'PASS'}] ${c.group}/${c.label} -> ${actual.path}${Object.keys(actual.query).length ? '?' + new URLSearchParams(actual.query).toString() : ''}${mismatch ? '  << ' + mismatch : ''}`);
  }
  // 商家入驻额外检查：落地后注册 tab 是否激活 + MERCHANT 是否选中
  try {
    await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector(".footer-link:has-text('商家入驻')");
    await page.click(".footer-link:has-text('商家入驻')");
    await page.waitForTimeout(700);
    const regActive = await page.evaluate(() => {
      const tabs = [...document.querySelectorAll('.el-tabs__item')];
      const reg = tabs.find(t => t.textContent.includes('注册'));
      const merchant = [...document.querySelectorAll('.reg-pane input[type=radio], .reg-pane .el-radio')].some(x => x.textContent.includes('商家入驻'));
      return { activeTab: document.querySelector('.el-tabs__item.is-active')?.textContent || '', regHasMerchant: merchant };
    });
    console.log(`[INFO] 商家入驻落地: activeTab=${regActive.activeTab} regHasMerchant=${regActive.regHasMerchant}`);
  } catch (e) {
    console.log('[INFO] 商家入驻附加检查失败: ' + e.message.split('\n')[0]);
  }
  const fails = results.filter(r => !r.ok);
  console.log(`\n=== 汇总: ${results.length - fails.length}/${results.length} PASS, ${fails.length} FAIL ===`);
  await browser.close();
  process.exit(fails.length ? 1 : 0);
})().catch(e => { console.error('FATAL', e); process.exit(2); });
