'use strict';
/**
 * 活动单（秒杀/预售）门控齐平回归（P2-5）
 *
 * 镜像的活动单是一条自建瘦链路：主链路的三道门控（配送区域、商家半径、冷链温控前置）一道都没有，
 * 而且 `zoneFor(city, price, true)` 把「豁免起送价」连带实现成「豁免区域校验」——
 * 外地地址可零运费抢本地场次。另外它先扣库存再算运费，被拒的单把库存悄悄吃掉不回补。
 * Java 侧活动单复用 createFromLines，三道门本来就在。
 *
 * 用法：node tests/activity_gate_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'act-gate-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'act-gate-secret-0123456789abcd';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3267));
for (const k of Object.keys(process.env)) if (k.startsWith('ALIPAY_')) delete process.env[k];

const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  const SVR_ENTRY = process.env.SERVER_ENTRY || path.resolve(__dirname, '..', 'web-preview', 'server.js');
  require(SVR_ENTRY);
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'store'));
  const U = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'util'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const login = async (username) => (await post('/api/auth/login', { username, password: '123456' })).data.token;

  const buyer = db.state.users.find((u) => u.username === 'user');
  const bt = await login('user');
  const at = await login('admin');
  const nowS = U.fmt(Date.now());
  const ongoing = db.state.seckills.find((s) => s.status === 1 && s.startTime <= nowS && s.endTime >= nowS
    && (db.state.products.find((p) => p.id === s.productId) || {}).stock > 1);
  if (!ongoing) { console.log('SKIP | 没有进行中的秒杀场次'); process.exit(0); }
  const product = db.state.products.find((p) => p.id === ongoing.productId);
  const merchant = db.state.merchants.find((m) => m.id === product.merchantId);
  const soldOf = () => db.state.seckillOrders.filter((x) => x.activityId === ongoing.id).length;
  console.log(`      场次=${ongoing.title} 商品=${product.name}(库存${product.stock}) 商家半径=${merchant.deliveryRadiusKm}km`);

  const mkAddress = async (city, district, lat, lng) => {
    const r = await post('/api/addresses', {
      receiver: '门控夹具', phone: '1380000' + String(1000 + Math.floor(Math.random() * 8999)),
      province: city === '拉萨市' ? '西藏自治区' : '四川省', city, district,
      detail: '门控夹具路 1 号', latitude: lat, longitude: lng, isDefault: 0
    }, bt);
    // 该接口 data 直接返回新地址 id（数字），写成 r.data.id 会拿到 undefined 并回落默认地址（假绿源）
    return typeof r.data === 'number' ? r.data : (r.data || {}).id;
  };
  // 秒杀每人限购 1 件：逐条门控各自验证前清掉这名用户在本场的占额记录，
  // 否则第一次成功之后所有分支都被「限购」拦住，读到的是限购文案而不是门控文案。
  const resetLimit = (activityId) => {
    for (let i = db.state.seckillOrders.length - 1; i >= 0; i--) {
      if (db.state.seckillOrders[i].activityId === (activityId || ongoing.id) && db.state.seckillOrders[i].userId === buyer.id) {
        db.state.seckillOrders.splice(i, 1);
      }
    }
  };

  // 1) 区域外地址：必须拒绝，且不消耗库存/名额
  const farCityAddr = await mkAddress('拉萨市', '城关区', 29.65, 91.14);
  const stock0 = product.stock; const sold0 = soldOf();
  const r1 = await post(`/api/seckills/${ongoing.id}/kill?addressId=${farCityAddr}`, {}, bt);
  // 草莓是冷链商品，会先被「冷链配送区域」这道旧门拦下；两条文案都属于区域门，
  // 关键是修复前根本拦不住（返回 200 并生成零运费单）。
  check('1 城市不在任何配送区域时抢购被拒（活动单不再豁免区域校验）',
    !!farCityAddr && r1.code !== 200 && /(不在配送范围|不在冷链配送区域)/.test(String(r1.message || '')),
    `地址 id=${farCityAddr} ${r1.code} ${(r1.message || '').slice(0, 46)}`);
  const nonCold = db.state.seckills.filter((s) => s.status === 1 && s.startTime <= nowS && s.endTime >= nowS)
    .map((s) => ({ s, p: db.state.products.find((x) => x.id === s.productId) }))
    .filter((x) => x.p && x.p.coldChainRequired !== 1)[0];
  if (nonCold) {
    const stockN = nonCold.p.stock;
    const rc = await post(`/api/seckills/${nonCold.s.id}/kill?addressId=${farCityAddr}`, {}, bt);
    check('1b 非冷链活动单同样被区域/半径门拦下（证明通用校验已生效，且不再先扣库存）',
      rc.code !== 200 && /(不在配送范围|超出商家配送范围)/.test(String(rc.message || '')) && nonCold.p.stock === stockN,
      `${nonCold.p.name} ${rc.code} ${(rc.message || '').slice(0, 46)} 库存 ${stockN}→${nonCold.p.stock}`);
  }
  check('2 被拒的抢购不消耗商品库存与场次名额',
    product.stock === stock0 && soldOf() === sold0,
    `库存 ${stock0}→${product.stock}，名额 ${sold0}→${soldOf()}`);

  // 3) 区域内但超出商家半径
  resetLimit();
  const farAddr = await mkAddress('成都市', '高新区', merchant.latitude + 1.2, merchant.longitude);
  const stock1 = product.stock;
  const r2 = await post(`/api/seckills/${ongoing.id}/kill?addressId=${farAddr}`, {}, bt);
  check('3 在覆盖城市但超出商家配送半径被拒（约 '
    + Math.round(U.distanceKm(merchant.latitude, merchant.longitude, merchant.latitude + 1.2, merchant.longitude))
    + 'km > 半径）',
    !!farAddr && r2.code !== 200 && /超出商家配送范围/.test(String(r2.message || '')),
    `${r2.code} ${(r2.message || '').slice(0, 46)}`);
  check('4 半径被拒同样不消耗库存', product.stock === stock1, `库存 ${stock1}→${product.stock}`);

  // 5) 合规地址必须仍能抢（门不是一刀切）
  resetLimit();
  const okAddr = await mkAddress('成都市', '高新区', merchant.latitude, merchant.longitude);
  const r3 = await post(`/api/seckills/${ongoing.id}/kill?addressId=${okAddr}`, {}, bt);
  check('5 半径内的合规地址照常抢到', r3.code === 200 && product.stock === stock1 - 1,
    `${r3.code} 库存 ${stock1}→${product.stock}｜${(r3.message || '').slice(0, 40)}`);

  // 6) 冷链温控前置拦截：注入超温后，冷链商品的抢购当场被拒（主链有、活动单曾漏）
  const cold = db.state.seckills.filter((s) => s.status === 1 && s.startTime <= nowS && s.endTime >= nowS)
    .map((s) => ({ s, p: db.state.products.find((x) => x.id === s.productId) }))
    .filter((x) => x.p && x.p.coldChainRequired === 1 && x.p.stock > 1)[0];
  if (!cold) {
    check('6 冷链商品温控异常时抢购被拒', false, '没有进行中的冷链秒杀场次可注入超温');
  } else {
    resetLimit(cold.s.id);
    const br = await post(`/api/cold-chain/simulate-breach?productId=${cold.p.id}`, {}, at);
    const before = cold.p.stock;
    const r4 = await post(`/api/seckills/${cold.s.id}/kill?addressId=${okAddr}`, {}, bt);
    check('6 冷链商品温控异常时抢购被拒（不再让用户付完款才发现发不出）',
      br.code === 200 && r4.code !== 200 && /温控异常/.test(String(r4.message || '')) && cold.p.stock === before,
      `注入=${br.code} 抢购=${r4.code} ${(r4.message || '').slice(0, 46)} 库存 ${before}→${cold.p.stock}`);
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
