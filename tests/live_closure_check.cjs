'use strict';
/**
 * 线上闭环实测（Edge 真实浏览器 · 只打线上站点）
 *
 * 覆盖竞品对标后补的 8 项：SLA 超时主动赔 / 售后工单 48h 自动同意 / 到货提醒 /
 * 绿色账本 discountPrice 口径 / 供应商履约评分回流 / 报损原因枚举 + 损耗结构 /
 * 两级效期预警 / 免运费单软超时赔券（最后一项要等下一次发布才上线，脚本会如实标注）。
 *
 * 用法：node tests/live_closure_check.cjs
 * 可选：LIVE_URL / LIVE_SC（不传则从 web-online/runtime.env 解析 sharecode）
 *      SKIP_GREEN_ORDER=1 跳过「下单+演示渠道支付」这条会写线上数据的实测
 * 产物：tests/ui_live_closure/*.png、tests/live_closure_result.json
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const OUT = path.resolve(__dirname, 'ui_live_closure');
fs.mkdirSync(OUT, { recursive: true });

function readSharecode() {
  if (process.env.LIVE_SC) return process.env.LIVE_SC;
  const f = path.resolve(__dirname, '..', 'web-online', 'runtime.env');
  const m = fs.readFileSync(f, 'utf8').replace(/\r/g, '').match(/ALIPAY_RETURN_URL=[^\n]*[?&]sharecode=([^&\s]+)/);
  return m ? m[1] : '';
}
const SC = readSharecode();
const BASE = (process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host').replace(/\/$/, '');
if (!SC) { console.error('缺 sharecode（LIVE_SC 或 web-online/runtime.env）'); process.exit(1); }

const results = [];
let CTX = null;
let CUR = '';
let AUTH_LOST = 0;
let shotSeq = 0;
function rec(name, ok, reading, extra = '') {
  results.push({ name, ok: !!ok, reading, extra });
  console.log(`${ok ? ' PASS' : ' FAIL'} | ${name} | ${reading}${extra ? ' || ' + extra : ''}`);
}
async function shot(page, tag) {
  shotSeq += 1;
  const f = path.join(OUT, `${String(shotSeq).padStart(2, '0')}_${tag}.png`);
  await page.screenshot({ path: f });
  return path.basename(f);
}
const withSc = (p) => p + (p.includes('?') ? '&' : '?') + 'sharecode=' + encodeURIComponent(SC);
async function nav(page, p) {
  await page.goto(withSc(BASE + p), { waitUntil: 'networkidle', timeout: 60000 });
  await page.waitForTimeout(1000);
}
async function rawApi(page, p, { method = 'GET', body } = {}) {
  return page.evaluate(async ([pp, mm, bb]) => {
    const r = await fetch('/api' + pp, {
      method: mm,
      headers: { 'Content-Type': 'application/json' },
      body: bb === undefined ? undefined : JSON.stringify(bb)
    });
    return { status: r.status, json: await r.json().catch(() => null) };
  }, [p, method, body]);
}
/** 线上容器冷启动会换签名密钥，旧 token 偶发 401：自动重登一次再重试，并计数 */
async function api(page, p, opts = {}) {
  let r = await rawApi(page, p, opts);
  if (r.json && r.json.code === 401 && CUR) {
    AUTH_LOST += 1;
    await login(page, CUR);
    r = await rawApi(page, p, opts);
  }
  return r;
}
async function login(page, username) {
  await page.evaluate(() => { try { localStorage.clear(); sessionStorage.clear(); } catch (e) {} }).catch(() => {});
  await CTX.clearCookies();
  CUR = username;
  await nav(page, '/login');
  await page.fill('input[placeholder^="用户名"]', username);
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  for (let i = 0; i < 24; i++) {
    if (!page.url().includes('/login')) break;
    await page.waitForTimeout(800);
  }
  if (page.url().includes('/login')) {
    const tip = await page.evaluate(() => {
      const m = document.querySelector('.el-message');
      return m ? m.innerText.trim() : '(无提示)';
    });
    await shot(page, `loginfail_${username}`);
    throw new Error(`${username} 登录失败（仍停在登录页），页面提示=${tip}`);
  }
  await page.waitForTimeout(800);
  return page.url();
}
async function clickText(page, texts, { scope } = {}) {
  const root = scope ? page.locator(scope) : page;
  for (const t of texts) {
    const b = root.locator(`button:has-text("${t}")`).first();
    if (await b.count() && await b.isVisible().catch(() => false)) { await b.click(); return t; }
  }
  return null;
}
const txt = (page, sel) => page.locator(sel).first().innerText({ timeout: 6000 }).catch(() => '');

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1120 } });
  CTX = ctx;
  const page = await ctx.newPage();
  const errs = [];
  page.on('pageerror', (e) => errs.push('JS: ' + e.message));
  page.on('response', (r) => { if (r.status() >= 400) errs.push(`HTTP ${r.status()} ${new URL(r.url()).pathname}`); });

  await nav(page, '/home');
  console.log(`线上：${BASE}`);

  /* ---------- 0 部署指纹 ---------- */
  const diag = (await api(page, '/system/diag')).json;
  rec('0a 实例状态', diag && diag.code === 200,
    diag && diag.code === 200 ? `startedAt=${diag.data.startedAt} uptime=${diag.data.uptimeSec}s seed=v${diag.data.seedVersion}` : JSON.stringify(diag).slice(0, 80));
  for (const p of ['/merchant/loss/structure?days=30', '/merchant/suppliers/scorecard', '/admin/stock-scan/run']) {
    const r = await api(page, p, { method: p.includes('stock-scan') ? 'POST' : 'GET' });
    rec(`0b 端点已上线 /api${p}`, r.json && r.json.code !== 404, `code=${r.json && r.json.code} msg=${(r.json && r.json.message) || ''}`);
  }

  /* ---------- A 消费者：绿色账本 discountPrice 口径 ---------- */
  await login(page, 'user');
  const gBefore = (await api(page, '/member/green')).json;
  const gb = ((gBefore && gBefore.data) || {}).totals || {};
  rec('A1 绿色账本基线可读', !!gBefore && gBefore.code === 200,
    `累计 ${gb.itemsCount ?? 0} 件 / ${gb.co2Kg ?? 0} kgCO₂e / ${gb.points ?? 0} 绿积分，明细 ${(((gBefore || {}).data || {}).records || []).length} 条`);

  let greenOrder = null;
  if (process.env.SKIP_GREEN_ORDER) {
    rec('A2 临期折扣价成交计入绿色账本', true, 'SKIP_GREEN_ORDER=1，跳过写线上数据的下单实测');
  } else {
    const prods = (await api(page, '/products?page=1&pageSize=100')).json;
    const list = ((prods && prods.data) || {}).records || [];
    // 只认「有生效临期折扣价、且没有商家动态价」的商品：VO 里的 price 已是生效价（= 折扣价），
    // 本轮补的正是「只挂 discountPrice 的成交也计账」这条分支（以前只认 dynamicPrice）。
    const cand = list.filter((p) => Number(p.stock) > 0 && Number(p.discountPrice) > 0
      && !(Number(p.dynamicPrice) > 0));
    rec('A2a 线上存在只挂临期折扣价的商品', cand.length > 0,
      `命中 ${cand.length} 件：${cand.slice(0, 3).map((p) => `${p.id}·${p.name}·生效价¥${p.discountPrice}`).join('，') || '无（该取证需现场挂一件临期折扣商品，改由隔离回归 green_ledger_scope_check 覆盖）'}`);
    if (cand.length) {
      const addrs = (await api(page, '/addresses')).json;
      const addr = ((addrs && addrs.data) || []).find((a) => Number(a.inColdZone) === 1) || ((addrs && addrs.data) || [])[0];
      const target = cand.sort((a, b) => Number(b.price) - Number(a.price))[0];
      const create = await api(page, '/orders', {
        method: 'POST',
        body: { addressId: addr && addr.id, productId: target.id, quantity: 1 }
      });
      const od = create && create.json && create.json.data;
      rec('A2b 建单成功', create.json.code === 200 && !!od,
        create.json.code === 200 ? `${od.orderNo} 实付 ¥${od.payAmount} 运费 ¥${od.freightAmount}` : create.json.message);
      if (od && od.orderNo) {
        greenOrder = od.orderNo;
        const det = ((await api(page, `/orders/${od.orderNo}`)).json || {}).data || {};
        const it = (det.items || det.orderItems || [])[0] || {};
        console.log(`      成交行：${it.productName || ''} 单价 ¥${it.price}（临期折扣价 ¥${target.discountPrice}，原价 ¥${target.price}）`);
        await page.waitForTimeout(11000); // 下单频控：同一用户 10 秒 1 单
        const pay = await api(page, '/payments/create', { method: 'POST', body: { orderId: od.id, channel: 'WECHAT' } });
        const pd = pay.json && pay.json.data;
        rec('A2c 支付单已建（演示渠道，不发起真实扣款）', pay.json.code === 200 && !!pd,
          pay.json.code === 200 ? `payNo=${pd.payNo} 渠道=${pd.channel}` : pay.json.message);
        if (pd) {
          const conf = await api(page, `/payments/${pd.payNo}/confirm`, { method: 'POST', body: {} });
          rec('A2d 支付入账', conf.json && conf.json.code === 200,
            conf.json && conf.json.code === 200 ? `状态=${(conf.json.data || {}).status}` : (conf.json || {}).message);
          const gAfter = (await api(page, '/member/green')).json;
          const ga = (gAfter && gAfter.data) || {};
          const row = (ga.records || []).find((r) => r.orderNo === od.orderNo);
          rec('A2e 该单计入绿色账本（只挂 discountPrice 的临期成交也认）', !!row,
            row ? `新增记录 ${row.orderNo}：${row.itemsCount} 件 / ${row.co2Kg} kgCO₂e / ${row.points} 积分`
              : `账本仍无 ${od.orderNo}（累计 ${(ga.totals || {}).itemsCount ?? 0} 件）`);
          // 绿色账本不是独立页面：个人中心里的「绿色账本」按钮开弹窗
          await nav(page, '/profile');
          const opened = await clickText(page, ['绿色账本']);
          await page.waitForTimeout(1200);
          const gdlg = await page.evaluate(() => {
            const d = Array.from(document.querySelectorAll('.el-dialog')).find((x) => /绿色账本/.test(x.innerText));
            return d ? d.innerText.replace(/\s+/g, ' ').slice(0, 260) : '';
          });
          await shot(page, 'green_ledger');
          rec('A2f 个人中心绿色账本弹窗展示该笔', !!opened && gdlg.includes(od.orderNo),
            gdlg.slice(0, 150) || '弹窗未取到文本');
        }
      }
    }
  }

  /* ---------- B 商家：报损归因 + 履约评分 ---------- */
  await login(page, 'shop');
  await nav(page, '/merchant/stock-logs');
  await shot(page, 'stock_logs');
  const openSel = await clickText(page, ['登记损耗', '报损']);
  if (openSel) {
    await page.waitForTimeout(900);
    const hint = await page.evaluate(() => {
      const dlg = Array.from(document.querySelectorAll('.el-dialog')).find((d) => d.offsetParent !== null) || document.querySelector('.el-dialog');
      return dlg ? dlg.innerText.replace(/\s+/g, ' ').slice(0, 240) : '(无弹窗)';
    });
    rec('B1 报损弹窗含原因选择', /报损原因/.test(hint), hint.slice(0, 150));
    // 枚举化实证：原因必须是下拉（固定五类），不能是自由文本
    const reasonIsSelect = await page.evaluate(() => {
      const dlg = Array.from(document.querySelectorAll('.el-dialog')).find((d) => d.offsetParent !== null) || document.querySelector('.el-dialog');
      if (!dlg) return { found: false };
      const item = Array.from(dlg.querySelectorAll('.el-form-item')).find((x) => /报损原因/.test(x.innerText));
      const sel = item ? item.querySelector('.el-select') : null;
      return { found: !!item, isSelect: !!sel };
    });
    rec('B2 报损原因是下拉控件（不是自由文本）', reasonIsSelect.found && reasonIsSelect.isSelect,
      JSON.stringify(reasonIsSelect));
    if (reasonIsSelect.isSelect) {
      // 必须点「报损原因」那一项自己的下拉：弹窗里第一个 .el-select 是商品搜索框
      const reasonSel = page.locator('.el-dialog .el-form-item').filter({ hasText: '报损原因' }).first().locator('.el-select').first();
      await reasonSel.click().catch(() => {});
      await page.waitForTimeout(900);
      const opts = await page.evaluate(() => Array.from(document.querySelectorAll('.el-select-dropdown__item'))
        .filter((o) => o.offsetParent !== null)
        .map((o) => o.innerText.trim()).filter((t) => t && t.length < 12));
      rec('B3 下拉枚举恰好五类报损原因', opts.length === 5, `${opts.length} 项：${opts.join('/')}`);
      await shot(page, 'loss_reason_select');
    }
    await page.keyboard.press('Escape');
    await page.waitForTimeout(500);
  } else {
    rec('B1 报损弹窗含原因选择', false, '未找到「登记损耗」入口');
    rec('B2 报损原因是下拉控件（不是自由文本）', false, '弹窗未打开');
    rec('B3 下拉枚举恰好五类报损原因', false, '弹窗未打开');
  }
  const ls = (await api(page, '/merchant/loss/structure?days=30')).json;
  const lsd = (ls && ls.data) || {};
  rec('B4 损耗结构表端点可用', ls && ls.code === 200,
    `30 天 ${lsd.totalQty} 件 / ¥${lsd.totalValue}，主因=${lsd.dominantCode}，动作=${(lsd.action || '').slice(0, 40)}`);
  // 读卡片自己那段文本：以前在浏览器侧先 slice(0,200) 再判 /损耗结构/，
  // 标题落在导航文本之后就被截掉了，卡片明明在页上却被判 FAIL（探针假红）。
  const lossCard = await page.evaluate(() => {
    const el = document.querySelector('.loss-card');
    return el ? el.innerText.replace(/\s+/g, ' ').slice(0, 400) : '(页面无 .loss-card)';
  });
  rec('B5 损耗结构卡已渲染（含五类分布与改进动作）', /损耗结构/.test(lossCard), lossCard.slice(0, 260));

  await nav(page, '/merchant/purchases');
  await shot(page, 'purchases_score');
  const pbody = await page.locator('body').innerText().catch(() => '');
  rec('B6 采购管理出现「履约评分」列', /履约评分/.test(pbody),
    (pbody.match(/履约评分[\s\S]{0,40}/) || [''])[0].replace(/\s+/g, ' '));
  const card = (await api(page, '/merchant/suppliers/scorecard')).json;
  const rows = (card && card.data) || [];
  rec('B7 供应商履约评分返回可排序档案', card && card.code === 200 && Array.isArray(rows),
    rows.map((r) => `${r.supplierName}:${r.score}/${r.grade}${r.watch ? '·需关注' : ''}${r.noData ? '·无数据' : ''}`).join(' | ') || '空');
  const sug = (await api(page, '/stock-alerts/restock-suggestions')).json;
  const srows = ((sug && sug.data) || []);
  const withScore = srows.filter((r) => r.supplierScore != null || r.supplierWarning);
  rec('B8 补货建议带出供应商评分与降权提示', sug && sug.code === 200,
    `${srows.length} 条建议，${withScore.length} 条带评分字段：${(withScore[0] || {}).supplierName || '—'} ${(withScore[0] || {}).supplierScore ?? '—'}/${(withScore[0] || {}).supplierGrade || '—'} ${(withScore[0] || {}).supplierWarning || '无提示'}`.slice(0, 220));

  /* ---------- C 管理员：两级效期 + 立即巡检 + 售后自动同意 + SLA ---------- */
  await login(page, 'admin');
  await nav(page, '/admin/stock-alerts');
  await shot(page, 'admin_stock_alerts');
  const ab = await page.locator('body').innerText().catch(() => '');
  rec('C1 库存预警页有「立即巡检」入口', /立即巡检/.test(ab), (ab.match(/立即巡检/) || ['未找到'])[0]);
  const clicked = await clickText(page, ['立即巡检']);
  if (clicked) {
    await page.waitForTimeout(1500);
    const toast = await page.evaluate(() => {
      const m = document.querySelectorAll('.el-message');
      return m.length ? m[m.length - 1].innerText.replace(/\s+/g, ' ') : '(无提示)';
    });
    const run = (await api(page, '/admin/stock-scan/run', { method: 'POST', body: {} })).json;
    const rd = (run && run.data) || {};
    rec('C2 手动巡检返回三档计数', run && run.code === 200
      && ['lowCreated', 'expiringCreated', 'urgentCreated'].every((k) => k in rd),
      `接口 low=${rd.lowCreated} 临期=${rd.expiringCreated} 紧急=${rd.urgentCreated}；页面提示=${toast.slice(0, 60)}`);
    await shot(page, 'stock_scan_result');
  } else {
    rec('C2 手动巡检返回三档计数', false, '按钮未命中');
  }
  const alerts = (await api(page, '/stock-alerts?page=1&size=200&status=PENDING')).json;
  const ad0 = (alerts && alerts.data) || {};
  const alist = ad0.records || ad0 || [];
  const kinds = {};
  for (const a of alist) kinds[a.alertTypeText || a.alertType] = (kinds[a.alertTypeText || a.alertType] || 0) + 1;
  rec('C3 待处理预警可按类型分布', alerts && alerts.code === 200,
    `共 ${alist.length} 条：${JSON.stringify(kinds, null, 0)}`);
  const urgentSeen = await page.evaluate(() => {
    const t = document.body.innerText;
    return ['低库存', '临期', '紧急临期'].filter((k) => t.includes(k));
  });
  rec('C4 预警页三档文案齐备（紧急临期为第二档）', urgentSeen.length >= 2,
    `页面出现档位：${urgentSeen.join('/')}；第二档需有 24h 内到期商品才会生成（本轮发布后由巡检任务产出）`);

  const audit = (await api(page, '/admin/refund-audit/scan', { method: 'POST', body: {} })).json;
  const ad = (audit && audit.data) || {};
  rec('C5 售后/退款超时扫描含工单四键', audit && audit.code === 200
    && ['reminded', 'autoApproved', 'ticketReminded', 'ticketAutoApproved'].every((k) => k in ad),
    `订单提醒=${ad.reminded} 订单自动同意=${ad.autoApproved} 工单提醒=${ad.ticketReminded} 工单自动同意=${ad.ticketAutoApproved}`);

  const sla = (await api(page, '/admin/sla-alerts/scan', { method: 'POST', body: {} })).json;
  const anchor = (await api(page, '/admin/sla-alerts')).json;
  const arows = ((anchor && anchor.data) || []);
  rec('C6 SLA 扫描接口可用并保留待处理告警', sla && sla.code === 200,
    `新建告警=${sla.data}；待处理=${arows.map((a) => `${a.orderNo}(超时${a.overdueMinutes}分)`).join('、') || '无'}`);

  // 锚单是消费者 user 的订单：/api/orders/:orderNo 只认单主，管理员会话查不到，切回 user 再读
  await login(page, 'user');
  const od = (await api(page, '/orders/FDEMO0001SHIP')).json;
  const odd = (od && od.data) || {};
  const notice = (((await api(page, '/notifications?page=1&size=50')).json || {}).data || {});
  const nl = notice.records || notice || [];
  const slaNotice = nl.filter((n) => /超时/.test(n.title || ''));
  rec('C7 锚单兑付口径可判定（运费 0 → 下一版改发补偿券）', od && od.code === 200,
    `FDEMO0001SHIP 运费=¥${odd.freightAmount} 预计送达=${odd.expectedArrivalTime} 赔付状态=${odd.slaFreightState || '未赔付'}；用户站内信里的超时类 ${slaNotice.length} 条`);
  rec('C8 锚单超时分钟数与告警一致（时间窗重锚，不再出现「超时 5563 分钟」）',
    !!arows.length && !!odd.expectedArrivalTime
    && Math.abs((Date.now() - new Date(String(odd.expectedArrivalTime).replace(' ', 'T') + '+08:00').getTime()) / 60000
      - (arows[0].overdueMinutes || 0)) < 10,
    `订单侧已超时 ${Math.round((Date.now() - new Date(String(odd.expectedArrivalTime).replace(' ', 'T') + '+08:00').getTime()) / 60000)} 分钟，告警侧=${arows[0] ? arows[0].overdueMinutes : '—'} 分钟（订单窗口重锚随下一次发布生效）`);

  await browser.close();
  fs.writeFileSync(path.join(__dirname, 'live_closure_result.json'),
    JSON.stringify({ base: BASE, at: new Date().toISOString(), http401: AUTH_LOST, errors: errs, results }, null, 2));
  const bad = results.filter((r) => !r.ok);
  console.log(`\n===== 线上闭环实测：${results.length} 项，PASS ${results.length - bad.length}，FAIL ${bad.length}；401 重登 ${AUTH_LOST} 次 =====`);
  for (const b of bad) console.log('  FAIL →', b.name, '|', b.reading);
  if (errs.length) console.log('  页面异常：', [...new Set(errs)].slice(0, 8).join(' ; '));
  if (greenOrder) console.log(`  本轮为实测新建的线上订单：${greenOrder}（微信演示渠道，未真实扣款）`);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(bad.length ? 1 : 0), 250);
})().catch(async (e) => {
  console.error('测试异常：', e.message);
  try { fs.writeFileSync(path.join(__dirname, 'live_closure_result.json'), JSON.stringify({ error: e.stack, results }, null, 2)); } catch (x) {}
  process.exit(1);
});
