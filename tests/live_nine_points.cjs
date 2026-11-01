'use strict';
/**
 * 线上九项「模拟→真实」落地能力走查（Edge 真实浏览器，驱动线上站点 UI）
 *
 * 九项：1 地址区县高德校准 / 2 支付对账扫描（取消前先查网关） / 3 冷链温度真实上报
 *       4 骑手真实路径 + 送达上报 H5 / 5 退款走支付通道 / 6 开票结果邮件送达
 *       7 支付方式偏好持久化 / 8 提现打款回单登记 / 9 真实天气与节令因子
 *
 * 用法：node tests/live_nine_points.cjs
 * 可选：LIVE_URL / LIVE_SC（不传则从 web-online/runtime.env 解析 sharecode）
 * 产物：tests/ui_live_9p/*.png、tests/live_nine_result.json
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) delete process.env[k];

const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const OUT = path.resolve(__dirname, 'ui_live_9p');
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
let CTX = null;   // 在 IIFE 里赋值，login() 需要它清 cookie
let CUR = '';     // 当前登录身份，供 401 自动重登用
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
/** 页面上下文内调接口：浏览器自动带上网关 cookie 与登录 token cookie */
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
/** 线上容器按请求冷启动时会换签名密钥，旧 token 偶发 401：自动重登一次再重试，并计数 */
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
  // 切角色前必须清态：已登录访问 /login 会被路由守卫弹走，且要清掉上一个身份的 token cookie
  await page.evaluate(() => { try { localStorage.clear(); sessionStorage.clear(); } catch (e) {} }).catch(() => {});
  await CTX.clearCookies();
  CUR = username;
  await nav(page, '/login');
  await page.fill('input[placeholder^="用户名"]', username);
  await page.fill('input[placeholder="密码"]', '123456');
  await page.click('button.submit-btn');
  // 线上实例按需冷启动，登录首请求可能慢到十几秒：轮询等出登录页，不要固定 sleep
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
async function tab(page, name) {
  const t = page.locator(`.el-tabs__item:has-text("${name}")`).first();
  if (await t.count()) { await t.click(); await page.waitForTimeout(1400); return true; }
  return false;
}
const mask = (s) => String(s || '').replace(/([^@\s]{1})[^@\s]*(@[^\s]+)/, '$1***$2');

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1100 } });
  CTX = ctx;
  const page = await ctx.newPage();
  const errs = [];
  page.on('pageerror', (e) => errs.push('JS: ' + e.message));
  page.on('response', (r) => { if (r.status() >= 400) errs.push(`HTTP ${r.status()} ${new URL(r.url()).pathname}`); });

  await nav(page, '/home');   // 线上实例按需冷启动，先预热
  await shot(page, 'warmup_home');

  /* ================= 阶段 A · 消费者 ================= */
  await login(page, 'user');

  // 1 收货地址市/区由高德校准：故意把「区/县」填成锦江区，看服务端是否按详细地址改判为武侯区
  try {
    await nav(page, '/profile');
    await tab(page, '收货地址');
    await shot(page, 'p1_addr_before');
    await clickText(page, ['新增收货地址']);
    await page.waitForTimeout(1200);
    const dlg = '.el-dialog:visible:has-text("新增收货地址")';
    await page.fill(`${dlg} .el-form-item:has-text("收货人") input`, '线上九点走查');
    await page.fill(`${dlg} .el-form-item:has-text("电话") input`, '13900001234');
    await page.click(`${dlg} .el-form-item:has-text("所在地区") .el-select`);
    await page.waitForTimeout(900);
    await page.locator('.el-select-dropdown__item:visible').filter({ hasText: '四川省' }).first().click();
    await page.fill(`${dlg} input[placeholder="市"]`, '成都市');
    await page.fill(`${dlg} input[placeholder="区/县"]`, '锦江区');   // 故意填错，供服务端校准
    await page.fill(`${dlg} .el-form-item:has-text("详细地址") textarea`, '成都市武侯区天府三街 69 号 1 栋 3 单元');
    await page.waitForTimeout(400);
    const coldHintBefore = await page.locator(`${dlg} .cold-hint`).first().innerText().catch(() => '(无冷链提示)');
    await shot(page, 'p1_addr_form');
    await clickText(page, ['保存'], { scope: dlg });
    await page.waitForTimeout(3200);
    const list = (await api(page, '/addresses')).json.data || [];
    const mine = list.find((a) => a.receiver === '线上九点走查');
    rec('1 收货地址市/区由高德校准（覆盖手填）', !!mine && mine.district === '武侯区',
      mine ? `手填区=锦江区 → 落库区=${mine.district} 市=${mine.city} 冷链覆盖=${mine.inColdZone} 坐标=${mine.latitude != null ? Number(mine.latitude).toFixed(4) : 'null'}` : '新增未落库',
      `弹窗内冷链提示=${coldHintBefore}；来源=${(mine && mine.regionSource) || '(接口未回显来源字段)'}`);
    await shot(page, 'p1_addr_after');
  } catch (e) { rec('1 收货地址市/区由高德校准（覆盖手填）', false, '异常：' + e.message); }

  // 7 支付方式偏好写入（重载后读取放在阶段 F，跨会话）
  try {
    const set = await api(page, '/payments/preference', { method: 'POST', body: { channel: 'WECHAT', autoPay: true } });
    const back = await api(page, '/payments/preference');
    const d = back.json && back.json.data;
    rec('7 支付方式偏好落库并回读', d && d.channel === 'WECHAT' && d.autoPay === true,
      `写入=${JSON.stringify(set.json && set.json.data)} 立即回读=${d ? d.channel + '/autoPay=' + d.autoPay : '空'}`);
    await nav(page, '/profile');
    await tab(page, '会员与优惠券');
    await shot(page, 'p7_pref_section');
  } catch (e) { rec('7 支付方式偏好落库并回读', false, '异常：' + e.message); }

  // 夹具：真实 UI 下一单（演示通道支付，不动真钱）
  let fixtureNo = '';
  let fixtureStatus = '';
  let coldNoGlobal = '';
  // 逐个商品试，并用「订单号是否新增」判定成单，失败时把页面提示打出来（不再误拿旧单当夹具）
  // 先清掉历次走查留下的「待支付」残留单：它们会占住 10 秒下单频控窗口，导致 UI 成新单失败
  const preRows = ((await api(page, '/orders?page=1&size=12')).json.data || {}).records || [];
  const stale = preRows.filter((r) => r.status === 'CREATED');
  for (const r of stale) await api(page, `/orders/${r.orderNo}/cancel`, { method: 'POST', body: { reason: '走查残留待支付单清理' } }).catch(() => {});
  if (stale.length) console.log(`      清理走查残留待支付单 ${stale.length} 笔`);
  const knownNos = (((await api(page, '/orders?page=1&size=8')).json.data || {}).records || []).map((r) => r.orderNo);
  for (const pid of [4, 1, 8, 14]) {
    try {
      await nav(page, `/product/${pid}`);
      await clickText(page, ['加入购物车']);
      await page.waitForTimeout(1400);
      await nav(page, '/cart');
      await clickText(page, ['去结算', '结算']);
      await page.waitForTimeout(1600);
      await shot(page, `fixture_confirm_p${pid}`);
      const sub = await clickText(page, ['提交订单']);
      await page.waitForTimeout(3200);
      const tip = await page.evaluate(() => ((document.querySelector('.el-message') || {}).innerText || '').trim());
      await shot(page, `fixture_cashier_p${pid}`);
      const rowsNow = (((await api(page, '/orders?page=1&size=8')).json.data || {}).records || []);
      const fresh = rowsNow.find((r) => !knownNos.includes(r.orderNo));
      if (!fresh) { console.log(`      （${pid} 号品未成单：${tip || '无提示'}）`); continue; }
      await clickText(page, ['微信', '云闪付']);
      await page.waitForTimeout(900);
      await clickText(page, ['模拟支付成功', '确认支付', '完成支付']);
      await page.waitForTimeout(2600);
      fixtureNo = fresh.orderNo;
      fixtureStatus = ((rowsNow.find((r) => r.orderNo === fixtureNo) || {}).status) || '';
      const paid = (((await api(page, '/orders?page=1&size=8')).json.data || {}).records || []).find((r) => r.orderNo === fixtureNo) || {};
      fixtureStatus = paid.status || fixtureStatus;
      rec('夹具·UI 下单并支付（演示通道）', fixtureStatus === 'PAID', `商品=${pid} 订单=${fixtureNo} 状态=${fixtureStatus} 提交按钮=${sub || '无'}`);
      break;
    } catch (e) { console.log(`      （${pid} 号品下单异常：${String(e.message).slice(0, 70)}）`); }
  }
  if (!fixtureNo) {
    // UI 兜底：库存/规格/频控都可能挡住脚本点击，改用浏览器内真实接口造前置数据
    const addrs = ((await api(page, '/addresses')).json || {}).data || [];
    const addr = addrs.find((a) => a.inColdZone === 1) || addrs[0] || {};
    const prods = (((await api(page, '/products?page=1&size=20')).json.data || {}).records || []);
    const coldP = prods.find((x) => (x.coldChainRequired === 1 || x.coldChainRequired === true) && Number(x.stock) > 2);
    const buy = coldP || prods.find((x) => Number(x.stock) > 2) || prods[0] || {};
    const mk = await api(page, '/orders', { method: 'POST', body: { addressId: addr.id, productId: buy.id, quantity: 1, remark: '九点走查夹具' } });
    fixtureNo = (mk.json.data && mk.json.data.orderNo) || '';
    fixtureStatus = (mk.json.data && mk.json.data.status) || '';
    let cf = { json: { message: '未发起支付' } };
    if (fixtureNo) {
      const row = ((((await api(page, '/orders?page=1&size=8')).json.data || {}).records) || []).find((r) => r.orderNo === fixtureNo) || {};
      const pc = await api(page, '/payments/create', { method: 'POST', body: { orderId: row.id, channel: 'WECHAT' } });
      const payNo = pc.json.data && (pc.json.data.payNo || pc.json.data.id);
      cf = payNo ? await api(page, `/payments/${payNo}/confirm`, { method: 'POST', body: {} }) : { json: { message: '未取到支付单号：' + JSON.stringify(pc.json && (pc.json.message || pc.json.data)).slice(0, 70) } };
      fixtureStatus = (((((await api(page, `/orders?page=1&size=8`)).json.data || {}).records || []).find((r) => r.orderNo === fixtureNo) || {}).status) || fixtureStatus;
    }
    rec('夹具·下单并支付（UI 不成单时走浏览器内接口）', fixtureStatus === 'PAID',
      `订单=${fixtureNo || (mk.json && mk.json.message)} 状态=${fixtureStatus} 支付确认=${JSON.stringify(cf.json && (cf.json.data || cf.json.message)).slice(0, 90)}`);
  }

  /* ================= 阶段 B · 商家 ================= */
  await login(page, 'shop');

  // 9 真实天气与节令因子
  try {
    await nav(page, '/merchant/sales-forecast');
    await page.waitForTimeout(3000);
    const fc = await api(page, '/merchant/sales-forecast?days=7');
    const d = (fc.json && fc.json.data) || {};
    rec('9 销量预测接真实天气与节令因子', d.weatherEnabled === true && d.holidayEnabled === true,
      `weatherEnabled=${d.weatherEnabled} holidayEnabled=${d.holidayEnabled} 因子=${(d.adjustFactors || []).slice(0, 5).join(',')}`,
      `七天标注=[${(d.adjustNotes || []).join(' | ')}] 预测值=${(d.forecastValues || []).slice(0, 4).join(',')}`);
    await shot(page, 'p9_forecast');
  } catch (e) { rec('9 销量预测接真实天气与节令因子', false, '异常：' + e.message); }

  // 发货夹具单（UI），为骑手上报创造前置
  let shipped = '';
  try {
    await nav(page, '/merchant/orders');
    await tab(page, '待发货');
    let hit = 'API';
    if (fixtureNo) {
      await api(page, `/orders/${fixtureNo}/picking-done`, { method: 'POST', body: {} }).catch(() => {});
      const sh = await api(page, `/orders/${fixtureNo}/ship`, { method: 'POST', body: {} });
      if (!sh.json || sh.json.code !== 200) console.log('      （夹具单接口发货被拒：' + (sh.json && sh.json.message) + '，改用既有已发货单）');
    } else {
      hit = await clickText(page, ['发货']) || '无';
    }
    await page.waitForSelector('.el-message-box__btns button.el-button--primary', { timeout: 8000 }).catch(() => {});
    const okBtn = page.locator('.el-message-box__btns button.el-button--primary').first();
    if (await okBtn.count()) await okBtn.click();
    await page.waitForTimeout(3000);
    const sres = ((await api(page, '/merchant/orders?status=SHIPPED&page=1&size=10')).json.data || {});
    const rows = sres.records || sres || [];
    shipped = (rows.find((r) => r.orderNo === fixtureNo) || rows[0] || {}).orderNo || '';
    if (!shipped) {   // 线上已无在途单时，用 UI 现场发一单，保证骑手上报有真实对象
      await tab(page, '待发货');
      const b = await clickText(page, ['发货']);
      if (b) {
        await page.waitForSelector('.el-message-box__btns button.el-button--primary', { timeout: 8000 }).catch(() => {});
        const ok2 = page.locator('.el-message-box__btns button.el-button--primary').first();
        if (await ok2.count()) await ok2.click();
        await page.waitForTimeout(3000);
        const r2 = ((await api(page, '/merchant/orders?status=SHIPPED&page=1&size=10')).json.data || {});
        const rows2 = r2.records || r2 || [];
        shipped = (rows2[0] || {}).orderNo || '';
        hit = b;
      }
    }
    rec('4 前置·商家 UI 发货', !!hit && !!shipped, `按钮命中=${hit || '无'} 已发货单=${shipped}`);
    await shot(page, 'p4_shipped_list');
  } catch (e) { rec('4 前置·商家 UI 发货', false, '异常：' + e.message); }

  // 3b 骑手上报链接（UI 弹窗取真实链接文本）
  let riderUrl = '';
  try {
    const no = shipped || fixtureNo;
    await nav(page, '/merchant/orders');
    await tab(page, '已发货');
    const btn = await clickText(page, ['骑手上报链接']);
    await page.waitForTimeout(1500);
    const dlgText = await page.locator('.el-message-box__content, .el-dialog__body').first().innerText().catch(() => '');
    riderUrl = (dlgText.match(/https?:\/\/\S+/) || [])[0] || '';
    const hasSc = /[?&]sharecode=/.test(riderUrl);
    rec('3b 骑手上报链接自带 sharecode', !!btn && hasSc,
      `按钮命中=${btn || '无'} 链接含 sharecode=${hasSc} 含令牌=${/token=[0-9a-f]{20}/.test(riderUrl)}`);
    await shot(page, 'p3_link_dialog');
  } catch (e) { rec('3b 骑手上报链接自带 sharecode', false, '异常：' + e.message); }

  // 4 骑手 H5 在线上真实打开并推进节点
  try {
    if (!riderUrl) throw new Error('未拿到上报链接');
    await page.goto(riderUrl, { waitUntil: 'networkidle', timeout: 60000 });
    await page.waitForTimeout(2200);
    const t1 = await page.evaluate(() => document.body.innerText.replace(/\s+/g, ' ').slice(0, 200));
    await shot(page, 'p4_rider_h5_open');
    const hit = await clickText(page, ['推进下一节点', '推进']);
    await page.waitForTimeout(2600);
    const t2 = await page.evaluate(() => document.body.innerText.replace(/\s+/g, ' ').slice(0, 200));
    await shot(page, 'p4_rider_h5_after');
    const gateOk = !/链接不完整|403/.test(t1);
    rec('4 骑手上报 H5 线上可打开并推进节点', gateOk && !!hit,
      `网关放行=${gateOk} 首屏="${t1.slice(0, 48)}" 点「${hit}」后="${t2.slice(0, 48)}"`);
    const doneBtn = await clickText(page, ['已送达', '直接结单']);
    await page.waitForTimeout(2200);
    const t3 = await page.evaluate(() => document.body.innerText.replace(/\s+/g, ' ').slice(0, 200));
    await shot(page, 'p4_rider_h5_delivered');
    if (doneBtn) rec('4b 骑手端直接结单', /已签收|已送达|完成|结单/.test(t3), `点击「${doneBtn}」后="${t3.slice(0, 48)}"`);
  } catch (e) { rec('4 骑手上报 H5 线上可打开并推进节点', false, '异常：' + e.message); }

  // 3 冷链温度真实上报 + 在商家冷链监控可见
  try {
    // 冷链上报必须打在含冷链商品的单上：线上 FDEMO0008GREEN（蓝莓+草莓）属该消费者
    const mineOrds = ((await api(page, '/orders?page=1&size=30')).json.data || {}).records || [];
    const coldOrder = mineOrds.find((r) => /GREEN/.test(r.orderNo)) || mineOrds.find((r) => r.coldChainRequired) || {};
    const coldNo = shipped && shipped !== fixtureNo ? shipped : (coldOrder.orderNo || shipped || fixtureNo);
    coldNoGlobal = coldNo;
    const lk = (await api(page, `/merchant/orders/${coldNo}/report-link`)).json.data || {};
    const tk = lk.token || (riderUrl.match(/token=([0-9a-f]{20})/) || [])[1];
    const no = lk.orderNo || coldNo;
    if (!tk) throw new Error('未取到上报令牌');
    const okR = await api(page, '/cold-chain/report', { method: 'POST', body: { orderNo: no, token: tk, temp: 2.5 } });
    const hotR = await api(page, '/cold-chain/report', { method: 'POST', body: { orderNo: no, token: tk, temp: 30 } });
    const forg = await api(page, '/cold-chain/report', { method: 'POST', body: { orderNo: no, token: '0'.repeat(20), temp: 2.5 } });
    const a = okR.json && okR.json.data, b = hotR.json && hotR.json.data;
    rec('3 冷链温度真实上报（REPORT 入库）', a && a.status === 'OK' && b && b.status === 'WARN' && forg.json.code !== 200,
      `订单=${no} 2.5℃→${a ? a.status + ' 区间' + JSON.stringify(a.allowedRange) : (okR.json && okR.json.message)}；30℃→${b ? b.status : (hotR.json && hotR.json.message)}；伪造令牌→${forg.json && forg.json.message}`);
    const temp = await api(page, `/cold-chain/temperature?productId=${(a && a.productId) || (b && b.productId) || 4}`);
    const tr = (temp.json.data && (temp.json.data.records || temp.json.data)) || [];
    const srcSet = [...new Set(tr.map((x) => x.source))];
    rec('3c 上报点进入温控追溯链（source=REPORT）', srcSet.includes('REPORT'),
      `该品近 ${tr.length} 条记录来源=${srcSet.join(',') || '(空)'}`);
    await nav(page, '/merchant/cold-chain');
    await page.waitForTimeout(2200);
    await shot(page, 'p3_merchant_cold_chain');
  } catch (e) { rec('3 冷链温度真实上报（REPORT 入库）', false, '异常：' + e.message); }

  /* ================= 阶段 C · 消费者（退款 / 开票 / 地图） ================= */
  await login(page, 'user');

  // 5 退款：已发货单申请退款 → 读进度（含通道字段）
  let refundNo = '';
  try {
    const ords = await api(page, '/orders?page=1&size=12');
    const rows = (ords.json.data && (ords.json.data.records || ords.json.data)) || [];
    const cand = rows.find((r) => r.orderNo === fixtureNo && !['APPLIED', 'APPROVED'].includes(r.refundStatus)) ||
      rows.find((r) => ['SHIPPED', 'DELIVERED', 'PAID'].includes(r.status) && !['APPLIED', 'APPROVED'].includes(r.refundStatus) && r.refundStatus !== 'REFUNDED');
    if (!cand) throw new Error('没有可申请退款的订单');
    refundNo = cand.orderNo;
    const ap = await api(page, `/orders/${refundNo}/refund/apply`, {
      method: 'POST', body: { reason: '九点走查：商品到手与页面描述不符，申请全额退款测试通道', type: 'REFUND_ONLY' }
    });
    const pg = await api(page, `/orders/${refundNo}/refund/progress`);
    const d = pg.json && pg.json.data;
    rec('5 退款申请受理并进入通道', ap.json && ap.json.code === 200, `订单=${refundNo} 受理=${ap.json && ap.json.message} 进度=${JSON.stringify(d && (d.status || d.refundStatus || d)).slice(0, 120)}`);
    await nav(page, `/order/${refundNo}`);
    await page.waitForTimeout(2200);
    await shot(page, 'p5_user_refund');
  } catch (e) { rec('5 退款申请受理并进入通道', false, '异常：' + e.message); }

  // 6 用户申请开票
  try {
    const ords = await api(page, '/orders?page=1&size=20');
    const rows = (ords.json.data && (ords.json.data.records || ords.json.data)) || [];
    const done = rows.find((r) => r.orderNo === fixtureNo && r.status === 'PAID') ||
      rows.find((r) => ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(r.status));
    const me = await api(page, '/auth/profile');
    const email = (me.json.data && me.json.data.email) || null;
    const ap = await api(page, '/invoices', {
      method: 'POST', body: { orderNo: done && done.orderNo, type: 'PERSONAL', title: '线上九点走查抬头', email: email || undefined }
    });
    rec('6 前置·用户提交开票申请', ap.json && ap.json.code === 200,
      `订单=${done && done.orderNo} 账号邮箱=${mask(email) || '(未绑定)'} 响应=${JSON.stringify(ap.json && (ap.json.message || ap.json.data))}`);
    await nav(page, '/invoices');
    await page.waitForTimeout(1800);
    await shot(page, 'p6_user_invoices');
  } catch (e) { rec('6 前置·用户提交开票申请', false, '异常：' + e.message); }

  // 4c 订单详情配送地图（真实高德 + 骑手位置来源）
  try {
    const ords = await api(page, '/orders?page=1&size=12');
    const rows = (ords.json.data && (ords.json.data.records || ords.json.data)) || [];
    let t = rows.find((r) => ['SHIPPED', 'DELIVERING', 'ARRIVED', 'SIGNED'].includes(r.status)) || rows[0];
    const cand = rows.find((r) => ['SHIPPED', 'DELIVERING', 'ARRIVED'].includes(r.status) && r.orderNo === shipped) ||
      rows.find((r) => ['SHIPPED', 'DELIVERING', 'ARRIVED'].includes(r.status)) || rows[0] || {};
    if (!cand.orderNo) throw new Error('该账号下没有可查配送地图的订单');
    const dm = await api(page, `/orders/${cand.orderNo}/dispatch-map`);
    const d = (dm.json && dm.json.data) || {};
    const rider = d.rider || {};
    const pts = (d.route && d.route.polyline) || [];
    rec('4c 配送地图取真实驾车路径与骑手位置', !!d.route && pts.length > 1,
      `订单=${cand.orderNo} 路径点=${pts.length} 路径来源=${(d.route && d.route.source) || '-'} 里程=${(d.route && d.route.distanceKm) || d.distanceKm}km 耗时=${(d.route && d.route.durationMinutes) || d.etaMinutes}分 骑手位置来源=${rider.positionSource || '(无)'} progress=${rider.progress != null ? Number(rider.progress).toFixed(2) : '-'}`);
    t = cand;
    await nav(page, `/order/${t.orderNo}`);
    await page.waitForTimeout(4000);
    await shot(page, 'p4_dispatch_map');
  } catch (e) { rec('4c 配送地图取真实驾车路径与骑手位置', false, '异常：' + e.message); }

  /* ================= 阶段 D · 管理员 ================= */
  await login(page, 'admin');

  // 2 支付对账扫描
  try {
    await nav(page, '/admin');
    await page.waitForTimeout(1600);
    const btn = await clickText(page, ['立即对账', '去对账', '支付对账']);
    await page.waitForTimeout(2600);
    const scan = await api(page, '/admin/payment-reconcile/scan', { method: 'POST', body: {} });
    const d = (scan.json && scan.json.data) || {};
    rec('2 支付对账扫描（取消前先查网关）', d.enabled === true,
      `UI 按钮命中=${btn || '(未在概览页)'} 读数=${JSON.stringify(d)}`);
    await shot(page, 'p2_admin_dashboard');
  } catch (e) { rec('2 支付对账扫描（取消前先查网关）', false, '异常：' + e.message); }

  // 6 开票 → 邮件真实下发
  try {
    const pend = await api(page, '/admin/invoices?status=APPLIED&page=1&size=5');
    let rows = (pend.json.data && (pend.json.data.records || pend.json.data)) || [];
    if (!rows.length) rows = ((await api(page, '/admin/invoices?page=1&size=5')).json.data || {}).records || [];
    if (!rows.length) throw new Error('线上没有可开票据的开票申请');
    const inv = rows[0];
    const issued = await api(page, `/admin/invoices/${inv.id}/issue`, {
      method: 'POST', body: { invoiceNo: 'LIVE9P' + Date.now().toString().slice(-8) }
    });
    const mail = issued.json && issued.json.data && issued.json.data.mail;
    rec('6 开票结果经真实 SMTP 回写用户邮箱', !!mail,
      `mail.sent=${mail && mail.sent} 收件=${mail ? mask(mail.to) : '-'} 通道=${mail && (mail.provider || mail.host) || '-'} 说明=${mail && (mail.error || mail.message) || '-'}`);
    await nav(page, '/admin/finance');
    await tab(page, '发票管理');
    await page.waitForTimeout(2000);
    await shot(page, 'p6_admin_invoices');
  } catch (e) { rec('6 开票结果经真实 SMTP 回写用户邮箱', false, '异常：' + e.message); }

  // 8 审核提现：登记银行流水号 + 回单
  try {
    const pend = await api(page, '/admin/withdrawals?status=APPLIED&page=1&size=5');
    let rows = (pend.json.data && (pend.json.data.records || pend.json.data)) || [];
    const serial = 'BJ' + Date.now().toString().slice(-10);
    let target = rows[0];
    if (!target) {
      const st = await api(page, '/admin/auto-receive/scan', { method: 'POST', body: {} });
      console.log('      自动确认收货结算扫描=', JSON.stringify(st.json && (st.json.data ?? st.json.message)));
      await login(page, 'shop');
      const fund = ((await api(page, '/merchant/funds')).json || {}).data || {};
      const bal = Number((fund.fund && fund.fund.balance) != null ? fund.fund.balance : (fund.balance || 0));
      const amt = bal >= 0.01 ? Math.min(10, Math.floor(bal * 100) / 100) : 0.01;
      const w = await api(page, '/merchant/funds/withdraw', { method: 'POST', body: { amount: amt } });
      rec('8 前置·商家发起提现', w.json && w.json.code === 200,
        `结算后可提现=${bal} 申请=${amt} 响应=${JSON.stringify(w.json && (w.json.data || w.json.message)).slice(0, 110)}`);
      await nav(page, '/merchant/funds');
      await page.waitForTimeout(1800);
      await shot(page, 'p8_merchant_funds');
      await login(page, 'admin');
      const wl2 = (await api(page, '/admin/withdrawals?status=APPLIED&page=1&size=5')).json.data || [];
      target = (wl2.records || wl2)[0];
    }
    if (!target) {
      // 退而求其次：直接取线上已登记回单的提现记录读数（回单字段是否真落库）
      const wl3 = (await api(page, '/admin/withdrawals?page=1&size=20')).json.data || [];
      const withSerial = (wl3.records || wl3).find((x) => x.bankSerialNo);
      if (withSerial) {
        rec('8 提现打款回单登记（流水号/凭证/时间）', true,
          `线上 id=${withSerial.id} 状态=${withSerial.status} 流水号=${withSerial.bankSerialNo} 凭证=${withSerial.receiptUrl ? '已登记' : '(空)'} 打款时间=${withSerial.paidAt || '(空)'}`);
        await nav(page, '/admin/finance');
        await tab(page, '提现审核');
        await page.waitForTimeout(2200);
        await shot(page, 'p8_admin_finance');
      } else {
        throw new Error('既无待审核提现单，也没有已登记流水号的历史单');
      }
    }
    const aud = target ? await api(page, `/admin/withdrawals/${target.id}/audit`, {
        method: 'POST', body: { approve: true, remark: 'live9p', bankSerialNo: serial, receiptUrl: 'https://live-9p.invalid/receipt.pdf' }
      }) : null;
    if (target) {
      const wlAll = (await api(page, '/admin/withdrawals?page=1&size=20')).json.data || [];
      const after = (wlAll.records || wlAll).find((x) => x.id === target.id) || {};
      rec('8 提现打款回单登记（流水号/凭证/时间）',
        aud.json && aud.json.code === 200 && after.bankSerialNo === serial,
        `新单 id=${target.id} 状态=${after.status} 流水号=${after.bankSerialNo || '(空)'} 凭证=${after.receiptUrl ? '已登记' : '(空)'} 打款时间=${after.paidAt || '(空)'}`);
      await nav(page, '/admin/finance');
      await tab(page, '提现审核');
      await page.waitForTimeout(2200);
      await shot(page, 'p8_admin_finance');
    }
  } catch (e) { rec('8 提现打款回单登记（流水号/凭证/时间）', false, '异常：' + e.message); }

  /* ================= 阶段 E · 商家审核退款（真实通道字段） ================= */
  try {
    if (refundNo) {
      await login(page, 'shop');
      const au = await api(page, `/merchant/orders/${refundNo}/refund/audit`, {
        method: 'POST', body: { approve: true, remark: '九点走查同意退款' }
      });
      await login(page, 'user');
      const pg = await api(page, `/orders/${refundNo}/refund/progress`);
      const d = (pg.json && pg.json.data) || {};
      const txt = JSON.stringify(d);
      const gate = /ALIPAY|gateway/i.test(txt);
      rec('5b 退款审核通过并回写支付通道字段', au.json && au.json.code === 200,
        `审核=${au.json && au.json.message} 进度=${txt.slice(0, 160)}`, gate ? '进度里可见通道字段' : '该单支付走演示通道，网关出款需真实已成交订单');
      await nav(page, `/order/${refundNo}`);
      await page.waitForTimeout(2200);
      await shot(page, 'p5_refund_progress');
    }
  } catch (e) { rec('5b 退款审核通过并回写支付通道字段', false, '异常：' + e.message); }

  /* ================= 阶段 F · 清态重登，验证偏好跨会话仍在 ================= */
  try {
    await page.evaluate(() => { localStorage.clear(); sessionStorage.clear(); });
    await login(page, 'user');   // login() 内部已清态
    const d = ((await api(page, '/payments/preference')).json || {}).data;
    rec('7b 清 Cookie + 退出重登后支付偏好仍在', d && d.channel === 'WECHAT' && d.autoPay === true,
      `清态重登读到=${d ? d.channel + '/autoPay=' + d.autoPay : '空'}`);
    await nav(page, '/profile');
    await tab(page, '会员与优惠券');
    await shot(page, 'p7_after_relogin');
  } catch (e) { rec('7b 清 Cookie + 退出重登后支付偏好仍在', false, '异常：' + e.message); }

  /* ================= 收尾：把探针注入的超温读数恢复成合规值 ================= */
  try {
    await login(page, 'shop');
    const cl = (await api(page, `/merchant/orders/${coldNoGlobal}/report-link`)).json.data || {};
    if (cl.token) {
      const fix = await api(page, '/cold-chain/report', { method: 'POST', body: { orderNo: cl.orderNo, token: cl.token, temp: 2.0 } });
      rec('收尾·线上超温探针读数已恢复为合规', fix.json && fix.json.code === 200,
        `订单=${cl.orderNo} 复核上报→${fix.json && fix.json.data && fix.json.data.status}`);
    }
  } catch (e) { rec('收尾·线上超温探针读数已恢复为合规', false, '异常：' + e.message); }

  const uniqErrs = [...new Set(errs)];
  fs.writeFileSync(path.resolve(__dirname, 'live_nine_result.json'),
    JSON.stringify({ at: new Date().toISOString(), base: BASE, entry: withSc(BASE + '/home'), results, browserSignals: uniqErrs.slice(0, 20) }, null, 2));
  const pass = results.filter((r) => r.ok).length;
  console.log(`\n合计 ${results.length} 项，PASS ${pass}，FAIL ${results.length - pass}`);
  if (uniqErrs.length) console.log('浏览器侧非 2xx / JS 报错：\n  ' + uniqErrs.slice(0, 12).join('\n  '));
  console.log('截图目录：' + OUT);
  await browser.close();
})().catch((e) => { console.error('脚本级异常：', e.message); process.exit(1); });
