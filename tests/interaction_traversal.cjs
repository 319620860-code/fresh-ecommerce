'use strict';
/**
 * 全站交互遍历（Interaction Traversal）
 * 三角色 × 全部路由遍历：每页断言「无 JS 报错、无白屏」，页面可点元素逐个点击，
 * 断言结果为「跳转 / 弹窗 / 提示 / 无反应(WARN)」之一；另含语义定点断言
 * （待支付订单进度=0、已开票发票有查看按钮、已领券按钮置灰）。
 *
 * 背景：今天的几十个 bug 大多属于「API 回归盲区」——按钮态、跳转断链、布局散架、
 * 语义错误。本脚本把「用户每页每按钮点一遍」的机械劳动自动化。
 *
 * 用法: node tests/interaction_traversal.cjs [baseUrl]
 * 注意: 遍历会产生业务副作用（领券等），请在本地 mock 库上跑，跑完可重置种子。
 */
const { chromium } = require('playwright-core');

const BASE = process.argv[2] || 'http://127.0.0.1:8081';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const MAX_CLICKS_PER_PAGE = 10;
const CLICK_SEL = 'button, a[href], .el-menu-item, .el-tabs__item, .el-radio-button, .el-switch';
const VISIBILITY_FN = `(el) => !!(el.offsetWidth || el.offsetHeight || el.getClientRects().length)`;

let PASS = 0, FAIL = 0, WARN = 0, CLICKED_TOTAL = 0;
const failures = [];

function ok(name, cond, extra = '') {
  if (cond) { PASS++; console.log(`  \u2714 ${name}${extra ? '  — ' + extra : ''}`); }
  else { FAIL++; failures.push(name + (extra ? ' ' + extra : '')); console.log(`  \u2718 ${name}${extra ? '  — ' + extra : ''}`); }
}
function warn(name, extra = '') { WARN++; console.log(`  \u26A0 ${name}${extra ? '  — ' + extra : ''}`); }

/* 含这些词的按钮会产生业务写入或杀会话，跳过点击只断言可见。
   比对前必须去掉空白：登录页按钮文案在源码里就带空格（Login.vue「登 录」/「注 册」），
   原样 includes 匹配不上，一旦某页掉回登录页，遍历就会把「登 录」当普通按钮连点。 */
const DANGEROUS = ['退出', '注销', '提交', '支付', '删除', '保存', '确认订单', '确认收货', '确认', '结算', '下单', '立即购买', '申请', '红冲', '开具', '审核', '通过', '拒绝', '发货', '评价', '清空', '领取', '抢购', '兑换', '修改', '重置', '取消', '登录', '注册', '关注', '收藏', '回复', '评分'];

const ROUTES = {
  user: ['/home', '/profile', '/products', '/promotion', '/cart', '/orders', '/invoices'],
  shop: ['/merchant/dashboard', '/merchant/products', '/merchant/marketing-templates', '/merchant/orders', '/merchant/funds', '/merchant/cold-chain', '/merchant/stock-alerts', '/merchant/sales-forecast', '/merchant/dynamic-pricing', '/merchant/activity-recommend', '/merchant/activity-recommend/detail', '/merchant/activity-mine', '/merchant/reviews', '/merchant/purchases', '/merchant/suppliers', '/merchant/stock-logs'],
  admin: ['/admin/dashboard', '/admin/users', '/admin/merchants', '/admin/stock-alerts', '/admin/analytics', '/admin/finance', '/admin/coupons']
};
const CREDS = { user: 'user', shop: 'shop', admin: 'admin' };

/** API 登录并注入 localStorage，返回 user 对象 */
async function loginByApi(page, username) {
  return page.evaluate(async ({ username }) => {
    const res = await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username, password: '123456' }) });
    const j = await res.json();
    if (j.code !== 200) return null;
    localStorage.setItem('fresh_token', j.data.token);
    localStorage.setItem('fresh_user', JSON.stringify(j.data.user));
    return j.data.user;
  }, { username });
}

/* 可重启的 browser 引用（Edge headless 偶发崩溃，可恢复） */
function makeBrowserRef() {
  let b = null;
  return {
    get() { return b; },
    async open() { b = await chromium.launch({ executablePath: EDGE, headless: true }); },
    async relaunch() { if (b) { await b.close().catch(() => {}); } b = null; b = await chromium.launch({ executablePath: EDGE, headless: true }); },
    async close() { if (b) { await b.close().catch(() => {}); b = null; } }
  };
}

/* playwright 内部 dispose 偶发抛 TargetClosedError 的未捕获 rejection，防止其杀进程 */
process.on('unhandledRejection', (e) => {
  if (/TargetClosed|Browser has been closed|Session closed/i.test(String(e))) return;
  console.error('未捕获 rejection:', String(e).slice(0, 120));
});

/**
 * 原子化「挑下一个未点过的控件并立刻点击」
 * 旧实现分两步：先按 DOM 序号收集清单，再按同一序号重取元素点击。只要中间页面重排
 * （筛选页签切换、表格刷新、弹窗开合），序号就指向另一个元素——实测 /admin/finance
 * 收集时 idx=14 是页签「已驳回」，点击时同一序号已是「已红冲」，于是把业务写操作
 * 当成普通按钮点了出去。危险词清单里的控件（退出登录、红冲等）也会经这条路径被点中，
 * 10-28 一次 admin 遍历在 dashboard 之后 6 页全部落到登录页（会话丢失）即此类点击所致，
 * 具体是哪个控件未留取证，改为原子化后不再复现。
 * 现在挑选、危险词复核、点击在同一次 page.evaluate 内完成，不存在过期句柄；
 * 已点过的按 key 去重，页面重排后仍能继续覆盖新出现的控件。
 */
async function clickNextUnvisited(page, visitedKeys) {
  return page.evaluate(({ CLICK_SEL, VISIBILITY_FN, visitedKeys, DANGEROUS }) => {
    const vis = new Function('return ' + VISIBILITY_FN)();
    const els = Array.from(document.querySelectorAll(CLICK_SEL)).filter((el) => !el.disabled && vis(el));
    const seen = new Set();
    const visited = new Set(visitedKeys);
    for (const el of els) {
      const text = (el.innerText || el.textContent || '').trim().slice(0, 24);
      if (!text) continue;
      const key = el.tagName + '|' + text;
      if (seen.has(key)) continue;
      seen.add(key);
      const flat = text.replace(/\s+/g, '');
      if (DANGEROUS.some((w) => flat.includes(w))) continue;
      if (visited.has(key)) continue;
      el.click();
      return { text, key };
    }
    return null;
  }, { CLICK_SEL, VISIBILITY_FN, visitedKeys, DANGEROUS });
}

/** 遍历单页：白屏/报错断言 + 元素点击（context 已登录，直接开 page）
    返回 'ok' 或 'auth-lost'（登录态丢失，页面其实是登录页，不能算通过） */
async function traversePage(browser, context, url, label) {
  const page = await context.newPage();
  let pageErrors = [];
  page.on('pageerror', (e) => pageErrors.push(String(e).slice(0, 120)));
  try {
    await page.goto(BASE + url, { waitUntil: 'load', timeout: 15000 });
    await page.waitForTimeout(1400);
    /* 路由守卫把未授权请求重定向到 /login，此时页面有 100+ 字表单，
       只比 bodyLen 会把「掉回登录页」判成无白屏（曾经 admin 6 页全是登录页却全绿） */
    const landedUrl = page.url();
    if (url !== '/login' && landedUrl.includes('/login')) {
      ok(`${label} 保持登录态`, false, `被重定向到 ${landedUrl.replace(BASE, '')}`);
      return 'auth-lost';
    }
    const bodyLen = await page.evaluate(() => (document.body.innerText || '').trim().length);
    ok(`${label} 打开无白屏`, bodyLen > 10, `${bodyLen} 字`);
    ok(`${label} 无 JS 报错`, pageErrors.length === 0, pageErrors[0] || '');

    const visited = [];
    let clicked = 0;
    let clickErr = null;
    while (clicked < MAX_CLICKS_PER_PAGE) {
      const c = await clickNextUnvisited(page, visited);
      if (!c) break;
      visited.push(c.key);
      pageErrors = [];
      const urlBefore = page.url();
      clicked++;
      CLICKED_TOTAL++;
      await page.waitForTimeout(700);
      const dialogOpen = await page.evaluate(() => !!document.querySelector('.el-dialog,.el-drawer,.el-message-box'));
      if (dialogOpen) await page.keyboard.press('Escape').catch(() => {});
      await page.waitForTimeout(250);
      if (pageErrors.length > 0) { ok(`${label} 点击「${c.text}」无报错`, false, pageErrors[0]); clickErr = clickErr || pageErrors[0]; continue; }
      if (page.url().includes('/login') && !urlBefore.includes('/login')) {
        ok(`${label} 点击「${c.text}」后掉出登录态`, false, page.url().replace(BASE, ''));
        return 'auth-lost';
      }
      if (page.url() !== urlBefore) { /* 跳转：合法 */ }
      else {
        const reacted = await page.evaluate(() => !!document.querySelector('.el-message,.el-dialog,.el-drawer,.el-message-box'));
        if (!reacted) warn(`${label} 「${c.text}」点击无反应（可能为悬停/选中类控件）`);
      }
      if (page.url() !== urlBefore) {
        await page.goto(BASE + url, { waitUntil: 'load', timeout: 15000 });
        await page.waitForTimeout(800);
      }
    }
    if (clicked > 0) ok(`${label} 点击 ${clicked} 个控件均无 JS 报错`, !clickErr);
    return 'ok';
  } catch (e) {
    ok(`${label} 遍历异常`, false, String(e).slice(0, 100));
    return 'ok';
  } finally {
    await page.close().catch(() => {});
  }
}

/** 带崩溃恢复的角色遍历（共享已登录 context，每页新 page） */
async function traverseRole(br, role, routes) {
  async function makeContext() {
    const context = await br.get().newContext({ viewport: { width: 1440, height: 900 } });
    const page = await context.newPage();
    await page.goto(BASE + '/login', { waitUntil: 'load' });
    const u = await loginByApi(page, CREDS[role]);
    if (!u) throw new Error(role + ' 登录失败');
    await page.close();
    return context; // localStorage 在 context 内跨页面共享
  }
  let context = await makeContext();

  let i = 0;
  while (i < routes.length) {
    try {
      const result = await traversePage(br.get(), context, routes[i], `[${role}] ${routes[i]}`);
      if (result === 'auth-lost') {
        // 已记 FAIL；重建登录态后只重跑一次，避免同一页反复掉线导致死循环
        console.log(`  \u21BB [${role}] ${routes[i]} 登录态丢失，重新登录后继续下一页`);
        await context.close().catch(() => {});
        context = await makeContext();
      }
      i++;
    } catch (e) {
      if (/TargetClosed|Browser has been closed|Session closed/i.test(String(e))) {
        console.log(`  \u21BB 浏览器崩溃，重启继续（剩余 ${routes.length - i} 页）`);
        await context.close().catch(() => {});
        await br.relaunch();
        context = await makeContext();
      } else { throw e; }
    }
  }
  await context.close().catch(() => {});
}

(async () => {
  const br = makeBrowserRef();
  await br.open();

  /* ===== 用户端 ===== */
  console.log('\n== 用户端遍历 ==');
  {
    // 动态详情页参数
    let context = await br.get().newContext({ viewport: { width: 1440, height: 900 } });
    const page = await context.newPage();
    await page.goto(BASE + '/login', { waitUntil: 'load' });
    const u = await loginByApi(page, 'user');
    const token = await page.evaluate(() => localStorage.getItem('fresh_token'));
    const pid = await page.evaluate(async (tk) => {
      const r = await (await fetch('/api/products?page=1&size=1', { headers: { Authorization: 'Bearer ' + tk } })).json();
      const list = Array.isArray(r.data) ? r.data : (r.data && r.data.records) || [];
      return list[0] ? list[0].id : null;
    }, token).catch(() => null);
    await page.close();
    await context.close().catch(() => {});

    const userRoutes = [...ROUTES.user];
    if (pid) userRoutes.push('/product/' + pid);
    await traverseRole(br, 'user', userRoutes);

    /* —— 语义定点断言 —— */
    console.log('\n-- 语义定点断言 --');
    const ctx2 = await br.get().newContext({ viewport: { width: 1440, height: 900 } });
    const sp = await ctx2.newPage();
    await sp.goto(BASE + '/login', { waitUntil: 'load' });
    await loginByApi(sp, 'user');

    // 1) 待支付订单进度必须为 0（报障：显示 6%）
    const createdNo = await sp.evaluate(async (tk) => {
      const r = await (await fetch('/api/orders?page=1&size=50', { headers: { Authorization: 'Bearer ' + tk } })).json();
      const list = (r.data && r.data.records) || [];
      const t = list.find((o) => o.status === 'CREATED');
      return t ? t.orderNo : null;
    }, token).catch(() => null);
    if (createdNo) {
      await sp.goto(BASE + '/order/' + createdNo, { waitUntil: 'load' });
      await sp.waitForTimeout(1800);
      // 配送地图进度文案（DeliveryTrackMap progressText = Math.round(progress*100)%）
      const prog = await sp.evaluate(() => {
        const m = document.body.innerText.match(/(\d+)%/g) || [];
        return m.map((s) => parseInt(s)).filter((n) => n >= 0 && n <= 100);
      });
      if (!prog.length) warn('语义断言跳过：待支付详情页无进度百分比文本');
      else ok(`待支付订单配送进度为 0%（页面百分比: ${prog.join(',')}）`, prog.every((n) => n === 0));
    } else warn('语义断言跳过：无待支付订单');

    // 2) 已开票（ISSUED）发票行必有「查看发票」（报障：发票本体不可见）
    await sp.goto(BASE + '/invoices', { waitUntil: 'load' });
    await sp.waitForTimeout(1500);
    const invCheck = await sp.evaluate(() => {
      const rows = Array.from(document.querySelectorAll('.el-table__row'));
      const issued = rows.filter((r) => r.innerText.includes('已开票'));
      if (!issued.length) return { skip: true };
      return { skip: false, withBtn: issued.filter((r) => Array.from(r.querySelectorAll('button')).some((b) => b.innerText.includes('查看发票'))).length, total: issued.length };
    });
    if (invCheck.skip) warn('语义断言跳过：无已开票发票（可先在 admin 开一张）');
    else ok(`已开票发票 ${invCheck.total} 行全部有「查看发票」按钮`, invCheck.withBtn === invCheck.total);

    // 3) 领券中心已领按钮置灰（报障：已领券仍可点）
    await sp.goto(BASE + '/profile', { waitUntil: 'load' });
    await sp.waitForTimeout(1800);
    const couponCheck = await sp.evaluate(() => {
      const btns = Array.from(document.querySelectorAll('button')).filter((b) => b.innerText.includes('已领取'));
      return { found: btns.length, allDisabled: btns.every((b) => b.disabled) };
    });
    if (couponCheck.found === 0) warn('语义断言跳过：领券中心无「已领取」按钮（可先领一张券）');
    else ok(`「已领取」按钮 ${couponCheck.found} 个全部置灰不可点`, couponCheck.allDisabled);
    await sp.close();
    await ctx2.close().catch(() => {});
    void u;
  }

  /* ===== 商家端 ===== */
  console.log('\n== 商家端遍历 ==');
  await traverseRole(br, 'shop', ROUTES.shop);

  /* ===== 平台端 ===== */
  console.log('\n== 平台端遍历 ==');
  await traverseRole(br, 'admin', ROUTES.admin);

  await br.close();
  console.log('\n==========================================');
  console.log(`  交互遍历结果: ${PASS} 通过 / ${FAIL} 失败 / ${WARN} 提示 / 实际点击 ${CLICKED_TOTAL} 个控件`);
  console.log('==========================================');
  if (FAIL) { console.log('FAIL: ' + failures.join(' | ')); process.exit(1); }
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
