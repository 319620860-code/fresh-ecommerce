'use strict';
/**
 * 预售到点才发货门控回归（P2-2）
 *
 * 镜像把活动的 expectedDeliveryTime 记在订单上，却从不校验：商家可以在预售还在收单时就把货发出去，
 * 「产地到期统一发货」的业务语义被破坏。Java LogisticsServiceImpl#ship（R-02）早有这道门，
 * 本检查同时钉住「未到点拒发」「到点放行」「普通单不受影响」三条。
 *
 * 用法：node tests/presale_ship_gate_check.cjs
 * 夹具直接改内存态里的发货时间，不靠种子的时间窗（种子漂转会制造假红/假绿）。
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'presale-ship-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'presale-ship-secret-012345678a';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3223));
for (const k of Object.keys(process.env)) if (k.startsWith('ALIPAY_')) delete process.env[k];

const SVR_ENTRY = process.env.SERVER_ENTRY || path.resolve(__dirname, '..', 'web-preview', 'server.js');
const SVR_ROOT = path.dirname(SVR_ENTRY);
const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  require(SVR_ENTRY);
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.join(SVR_ROOT, 'lib', 'store'));
  const U = require(path.join(SVR_ROOT, 'lib', 'util'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const login = async (username) => (await post('/api/auth/login', { username, password: '123456' })).data.token;

  // 夹具 A：一张已支付的预售单，发货时间钉在明天（未到点）
  const presale = db.state.orders.find((o) => o.orderType === 'PRESALE' && o.status === 'PAID'
    && !['APPLIED', 'APPROVED'].includes(o.refundStatus));
  if (!presale) {
    console.log('FAIL | 夹具 | 种子里没有已支付的预售单');
    setTimeout(() => process.exit(1), 250);
    return;
  }
  const mer = db.state.merchants.find((m) => m.id === presale.merchantId);
  const merAccount = db.state.users.find((u) => u.id === mer.userId);
  const buyer = db.state.users.find((u) => u.id === presale.userId);
  const mt = await login(merAccount.username);
  presale.expectedDeliveryTime = U.fmt(Date.now() + 24 * 3600e3);
  console.log(`      预售单=${presale.orderNo} 商家=${merAccount.username} 买家=${buyer.username} 发货时间=${presale.expectedDeliveryTime}`);

  const rejected = await post(`/api/orders/${presale.orderNo}/ship`, {}, mt);
  check('1 未到活动发货时间的预售单被拒（与 Java R-02 同文案）',
    rejected.code === 500 && /尚未到发货时间/.test(String(rejected.message || ''))
    && /统一发货/.test(String(rejected.message || '')),
    `${rejected.code} ${(rejected.message || '').slice(0, 52)}`);
  check('2 被拒后订单仍停在已支付（门控只拦发货，不误改状态）', presale.status === 'PAID' && !presale.shipTime,
    `status=${presale.status} shipTime=${presale.shipTime || '(无)'}`);

  // 夹具 B：把发货时间挪到一小时前 —— 同一张单应当放行
  presale.expectedDeliveryTime = U.fmt(Date.now() - 3600e3);
  const allowed = await post(`/api/orders/${presale.orderNo}/ship`, {}, mt);
  check('3 过了发货时间即可正常发货（门控不是一刀切禁发）',
    allowed.code === 200 && presale.status === 'SHIPPED',
    `${allowed.code} status=${presale.status}｜${(allowed.message || '').slice(0, 40)}`);

  // 夹具 C：普通单即便带着未来的发货时间，也不受这条门影响（门只认 orderType=PRESALE）
  const normal = db.state.orders.find((o) => o.id !== presale.id && o.status === 'PAID'
    && o.orderType !== 'PRESALE' && o.deliveryType !== 'COLD_CHAIN'
    && !['APPLIED', 'APPROVED'].includes(o.refundStatus));
  if (normal) {
    const nMer = db.state.merchants.find((m) => m.id === normal.merchantId);
    const nMt = await login((db.state.users.find((u) => u.id === nMer.userId) || {}).username);
    normal.expectedDeliveryTime = U.fmt(Date.now() + 24 * 3600e3);
    const nShip = await post(`/api/orders/${normal.orderNo}/ship`, {}, nMt);
    check('4 普通单带未来发货时间不受预售门控（门按 orderType 生效）',
      nShip.code === 200 && normal.status === 'SHIPPED',
      `${nShip.code} status=${normal.status}｜${(nShip.message || '').slice(0, 40)}`);
  } else {
    check('4 普通单带未来发货时间不受预售门控', false, '没有可用作对照的已支付普通单');
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
