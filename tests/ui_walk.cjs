'use strict';
/**
 * 全站遍历走查（Edge headless + CDP）：
 *  1) 逐页：截图、控制台错误、失败请求、破图、横向溢出、白屏判据
 *  2) 逐按钮：点击后判定「弹窗 / 跳转 / 提示 / 无反应」，无反应即记录为功能性问题
 * 输出：tests/ui_walk/report.json + tests/ui_walk/summary.txt + 截图
 * 用法：node tests/ui_walk.cjs [baseUrl] [role]
 */
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');

const BASE = process.argv[2] || 'http://127.0.0.1:3341';
const ONLY_ROLE = process.argv[3] || '';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const PORT = 9347;
const PROFILE = path.join(__dirname, '..', '.ui-walk-profile');
const OUT = path.join(__dirname, 'ui_walk');
fs.mkdirSync(OUT, { recursive: true });

const PAGES = [
  { role: 'USER', path: '/home', name: '首页' },
  { role: 'USER', path: '/products', name: '全部商品' },
  { role: 'USER', path: '/product/9', name: '商品详情' },
  { role: 'USER', path: '/promotion', name: '限时促销' },
  { role: 'USER', path: '/seckill', name: '秒杀' },
  { role: 'USER', path: '/presale', name: '预售' },
  { role: 'USER', path: '/blind-box', name: '惜食盲盒' },
  { role: 'USER', path: '/brand-hall', name: '品牌馆' },
  { role: 'USER', path: '/compare', name: '商品对比' },
  { role: 'USER', path: '/cart', name: '购物车' },
  { role: 'USER', path: '/orders', name: '我的订单' },
  { role: 'USER', path: '/invoices', name: '我的发票' },
  { role: 'USER', path: '/profile', name: '个人中心' },
  { role: 'USER', path: '/scan', name: '扫码购' },
  { role: 'MERCHANT', path: '/merchant/dashboard', name: '商家-经营概览' },
  { role: 'MERCHANT', path: '/merchant/shop', name: '商家-店铺资料' },
  { role: 'MERCHANT', path: '/merchant/products', name: '商家-商品管理' },
  { role: 'MERCHANT', path: '/merchant/orders', name: '商家-订单管理' },
  { role: 'MERCHANT', path: '/merchant/funds', name: '商家-资金中心' },
  { role: 'MERCHANT', path: '/merchant/cold-chain', name: '商家-冷链监控' },
  { role: 'MERCHANT', path: '/merchant/stock-alerts', name: '商家-库存预警' },
  { role: 'MERCHANT', path: '/merchant/sla-alerts', name: '商家-履约告警' },
  { role: 'MERCHANT', path: '/merchant/sales-forecast', name: '商家-销量预测' },
  { role: 'MERCHANT', path: '/merchant/dynamic-pricing', name: '商家-智能定价' },
  { role: 'MERCHANT', path: '/merchant/marketing-templates', name: '商家-营销模板' },
  { role: 'MERCHANT', path: '/merchant/promo', name: '商家-店铺宣传页' },
  { role: 'MERCHANT', path: '/merchant/activity-recommend', name: '商家-活动推荐' },
  { role: 'MERCHANT', path: '/merchant/activity-mine', name: '商家-我的活动' },
  { role: 'MERCHANT', path: '/merchant/blind-boxes', name: '商家-盲盒管理' },
  { role: 'MERCHANT', path: '/merchant/reviews', name: '商家-评价管理' },
  { role: 'MERCHANT', path: '/merchant/purchases', name: '商家-采购入库' },
  { role: 'MERCHANT', path: '/merchant/suppliers', name: '商家-供应商档案' },
  { role: 'MERCHANT', path: '/merchant/stock-logs', name: '商家-库存流水' },
  { role: 'ADMIN', path: '/admin/dashboard', name: '平台-总览' },
  { role: 'ADMIN', path: '/admin/users', name: '平台-用户管理' },
  { role: 'ADMIN', path: '/admin/merchants', name: '平台-商家审核' },
  { role: 'ADMIN', path: '/admin/delivery-zones', name: '平台-配送区域' },
  { role: 'ADMIN', path: '/admin/stock-alerts', name: '平台-库存预警' },
  { role: 'ADMIN', path: '/admin/image-audit', name: '平台-图片巡检' },
  { role: 'ADMIN', path: '/admin/interventions', name: '平台-介入工单' },
  { role: 'ADMIN', path: '/admin/analytics', name: '平台-数据分析' },
  { role: 'ADMIN', path: '/admin/finance', name: '平台-资金与发票' },
  { role: 'ADMIN', path: '/admin/coupons', name: '平台-优惠券' },
  { role: 'ADMIN', path: '/admin/card-keys', name: '平台-卡密管理' },
];
const USERS = { USER: 'user', MERCHANT: 'shop', ADMIN: 'admin' };
const SKIP_BTN = /^(登 录|登录|退出登录|返回商城|全部已读|刷新|导出|上一页|下一页|\d+|上一页|下一页)$/;
const DESTRUCTIVE = /(删除|作废|停用|取消订单|取消并退款|驳回|退款|下架|清空|注入)/;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function login(role) {
  const res = await fetch(BASE + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: USERS[role], password: '12345' + '6' })
  });
  const j = await res.json();
  return { token: j.data.token, user: j.data.user };
}

function cdp(ws) {
  let id = 0;
  const pending = new Map();
  ws.addEventListener('message', (m) => {
    const msg = JSON.parse(m.data);
    if (msg.id && pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
  });
  return (method, params) => new Promise((resolve) => {
    const mid = ++id;
    pending.set(mid, resolve);
    ws.send(JSON.stringify({ id: mid, method, params: params || {} }));
  });
}

(async () => {
  const edge = spawn(EDGE, ['--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${PROFILE}`,
    '--window-size=1440,900', '--disable-gpu', '--no-sandbox', 'about:blank'], { detached: true, stdio: 'ignore' });
  await sleep(2500);
  const list = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
  const target = list.find((t) => t.type === 'page');
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((r) => ws.addEventListener('open', r));
  const send = cdp(ws);
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Network.enable');
  await send('Log.enable');

  let consoleErrors = [];
  let failedReqs = [];
  ws.addEventListener('message', (m) => {
    const msg = JSON.parse(m.data);
    if (msg.method === 'Runtime.exceptionThrown') consoleErrors.push(String((msg.params.exceptionDetails.exception || {}).description || '').slice(0, 160));
    if (msg.method === 'Log.entryAdded' && msg.params.entry.level === 'error') consoleErrors.push(String(msg.params.entry.text).slice(0, 160));
    if (msg.method === 'Network.loadingFailed' && !msg.params.errorText.includes('ERR_ABORTED')) {
      failedReqs.push(String(msg.params.errorText) + ' ' + String(msg.params.type));
    }
  });

  const ev = async (expr) => {
    const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
    return r.result && r.result.result ? r.result.result.value : null;
  };

  const report = [];
  const roles = ['USER', 'MERCHANT', 'ADMIN'].filter((r) => !ONLY_ROLE || r === ONLY_ROLE);

  for (const role of roles) {
    const auth = await login(role);
    await send('Page.navigate', { url: BASE + '/home' });
    await sleep(1500);
    await ev(`localStorage.setItem('fresh_token', ${JSON.stringify(auth.token)});localStorage.setItem('fresh_user', ${JSON.stringify(JSON.stringify(auth.user))});1`);

    for (const page of PAGES.filter((p) => p.role === role)) {
      consoleErrors = []; failedReqs = [];
      await send('Page.navigate', { url: BASE + page.path });
      await sleep(2600);
      const meta = await ev(`(function(){
        var imgs=[].slice.call(document.images).filter(function(i){return i.complete&&i.naturalWidth===0}).length;
        return {
          title: document.title,
          textLen: (document.body.innerText||'').trim().length,
          overflow: document.documentElement.scrollWidth - window.innerWidth,
          brokenImgs: imgs,
          url: location.pathname,
          btns: [].slice.call(document.querySelectorAll('button')).map(function(b){return (b.innerText||'').trim().replace(/\\s+/g,'')}).filter(Boolean)
        }})()`);
      const shot = path.join(OUT, `${role}-${page.name}.png`);
      const shotRes = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true });
      if (shotRes.result && shotRes.result.data) fs.writeFileSync(shot, Buffer.from(shotRes.result.data, 'base64'));

      // 按钮走查：去重、跳过导航/危险类，最多 8 个
      const uniq = [...new Set(meta.btns)].filter((t) => !SKIP_BTN.test(t) && !DESTRUCTIVE.test(t)).slice(0, 8);
      const btnResults = [];
      for (const label of uniq) {
        const before = await ev('location.pathname');
        const click = await ev(`(function(){
          var bs=document.querySelectorAll('button');
          for(var i=0;i<bs.length;i++){ if((bs[i].innerText||'').trim().replace(/\\s+/g,'')===${JSON.stringify(label)} && !bs[i].disabled){ bs[i].click(); return 'clicked' } }
          return 'notfound_or_disabled'})()`);
        await sleep(900);
        const after = await ev(`(function(){
          var dlg=[].slice.call(document.querySelectorAll('.el-dialog,.el-message-box')).filter(function(d){return d.offsetParent!==null}).length;
          var msg=[].slice.call(document.querySelectorAll('.el-message')).length;
          return { path: location.pathname, dialog: dlg, toast: msg }})()`);
        await send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
        await sleep(250);
        const moved = after.path !== before;
        btnResults.push({
          label, click,
          result: after.dialog ? '弹窗' : (moved ? '跳转:' + after.path : (after.toast ? '提示' : '无反应'))
        });
        if (moved) { await send('Page.navigate', { url: BASE + page.path }); await sleep(1500); }
      }

      report.push({
        role, name: page.name, path: page.path,
        url: meta.url, textLen: meta.textLen, overflow: meta.overflow, brokenImgs: meta.brokenImgs,
        consoleErrors: consoleErrors.slice(0, 5), failedReqs: [...new Set(failedReqs)].slice(0, 5),
        buttons: btnResults, shot
      });
      console.log(`[${role}] ${page.name} text=${meta.textLen} overflow=${meta.overflow} broken=${meta.brokenImgs} btn=${btnResults.length} noop=${btnResults.filter((b) => b.result === '无反应').length}`);
    }
  }

  fs.writeFileSync(path.join(OUT, 'report.json'), JSON.stringify(report, null, 1));
  const noops = report.flatMap((p) => p.buttons.filter((b) => b.result === '无反应').map((b) => `${p.role}/${p.name} → ${b.label}`));
  const lines = [
    `页数=${report.length} 按钮=${report.reduce((s, p) => s + p.buttons.length, 0)}`,
    `无反应按钮(${noops.length}):`, ...noops,
    `横向溢出: ` + JSON.stringify(report.filter((p) => p.overflow > 2).map((p) => p.name + ':' + p.overflow)),
    `破图: ` + JSON.stringify(report.filter((p) => p.brokenImgs > 0).map((p) => p.name + ':' + p.brokenImgs)),
    `控制台错误: ` + JSON.stringify(report.filter((p) => p.consoleErrors.length).map((p) => p.name + ':' + p.consoleErrors[0]).slice(0, 10)),
    `请求失败: ` + JSON.stringify(report.filter((p) => p.failedReqs.length).map((p) => p.name + ':' + p.failedReqs[0]).slice(0, 10)),
    `疑似白屏(正文<80字): ` + JSON.stringify(report.filter((p) => p.textLen < 80).map((p) => p.name))
  ];
  fs.writeFileSync(path.join(OUT, 'summary.txt'), lines.join('\n'), 'utf8');
  console.log('\n' + lines.join('\n'));
  try { process.kill(-edge.pid); } catch (e) { edge.kill(); }
  process.exit(0);
})();
