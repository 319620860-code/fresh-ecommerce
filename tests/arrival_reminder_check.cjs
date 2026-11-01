'use strict';
/**
 * 到货提醒触发器回归测试（镜像端）
 *
 * 覆盖本轮修复：登记侧只写了一条 bizNo=ARRIVAL:{userId}:{productId} 的「已登记」站内信，
 * 全仓没有任何消费方——用户点了到货提醒、商家补了货，谁也不会收到通知。
 * 现在 pushStockLog 在「断货→有货」的那一刻扇出通知并注销订阅。
 *
 * 用法：node tests/arrival_reminder_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'arrival-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'arrival-secret-0123456789abcdef';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3158));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());

  const userTok = (await post('/api/auth/login', { username: 'user', password: '123456' })).data.token;
  const shopTok = (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token;
  const uid = (await get('/api/auth/profile', userTok)).data.id;

  // 选一件本店在售商品，制造断货
  const p = db.state.products.find((x) => x.merchantId === 1 && x.status === 1);
  p.stock = 0;
  const sup = db.state.suppliers.find((s) => s.merchantId === 1) || null;

  const reg = await post(`/api/products/${p.id}/arrival-reminder`, {}, userTok);
  const subs = () => db.state.notifications.filter((n) => n.bizNo === `ARRIVAL:${uid}:${p.id}`);
  // 每次触发的 bizNo 带时间戳（同一商品可多次订阅多次触发），按前缀统计
  const firedOf = () => db.state.notifications.filter((n) => String(n.bizNo || '').startsWith(`ARRIVAL_FIRED:${uid}:${p.id}:`));
  check('1 登记到货提醒成功且留下订阅记录', reg.code === 200 && subs().length === 1,
    `登记响应码=${reg.code} 订阅数=${subs().length}`);

  // 未到货时不得打扰
  await post(`/api/products/${p.id}/arrival-reminder`, {}, userTok);
  check('2 重复登记不产生多条订阅（bizNo 幂等）', subs().length === 1, `订阅数=${subs().length}`);
  let fired = firedOf();
  check('3 库存仍为 0 时不触发提醒', fired.length === 0, `已触发 ${fired.length} 条`);

  // 真实入库：采购建单 → 入库
  const mk = await post('/api/merchant/purchases',
    { productId: p.id, quantity: 8, supplierId: sup ? sup.id : undefined, remark: '到货提醒回归夹具' }, shopTok);
  const pid = mk.data && mk.data.id;
  const rc = await post(`/api/merchant/purchases/${pid}/receive`, {}, shopTok);
  check('4 采购入库链路可用', !!pid && rc.code === 200 && Number(p.stock) > 0,
    `入库后库存=${p.stock} 响应=${rc.message}`);

  fired = firedOf();
  check('5 断货→有货触发到货通知（含商品名）',
    fired.length === 1 && String(fired[0].content).includes(p.name),
    fired.length ? `「${fired[0].title}」${fired[0].content.slice(0, 42)}…` : '无通知');
  check('6 触发后订阅被注销（一次性）', subs().length === 0, `剩余订阅=${subs().length}`);

  const unread = ((await get('/api/notifications/unread-count', userTok)).data);
  check('7 通知计入用户未读', Number(unread && (unread.count ?? unread)) >= 1, `未读数=${JSON.stringify(unread)}`);

  // 二次入库不得再次打扰
  const mk2 = await post('/api/merchant/purchases',
    { productId: p.id, quantity: 5, supplierId: sup ? sup.id : undefined, remark: '第二次入库' }, shopTok);
  await post(`/api/merchant/purchases/${mk2.data && mk2.data.id}/receive`, {}, shopTok);
  fired = firedOf();
  check('8 未重新订阅时不再触发', fired.length === 1, `累计触发 ${fired.length} 条`);

  // 重新订阅后再次断货→到货，应再次触发
  const re = await post(`/api/products/${p.id}/arrival-reminder`, {}, userTok);
  console.log(`      重新订阅：响应码=${re.code} 订阅数=${subs().length} 当前库存=${p.stock}`);
  p.stock = 0;
  const mk3 = await post('/api/merchant/purchases',
    { productId: p.id, quantity: 3, supplierId: sup ? sup.id : undefined, remark: '第三次入库' }, shopTok);
  await post(`/api/merchant/purchases/${mk3.data && mk3.data.id}/receive`, {}, shopTok);
  fired = firedOf();
  check('9 重新订阅后可再次触发（订阅未被永久烧掉）', fired.length === 2, `累计触发 ${fired.length} 条`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
