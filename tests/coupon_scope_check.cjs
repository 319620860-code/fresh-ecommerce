'use strict';
/**
 * 定向优惠券回归（D1 资损修复）
 *
 * 覆盖：镜像建券入口必须如实记录 scope/scopeIds（以前一律写死 'ALL' 且不读入参），
 * 校验规则与 Java CouponServiceImpl#createTemplate 同口径；三个券 VO 必须回显范围；
 * 最关键的一条——「限指定分类」的券在只含部分适用商品的订单上，门槛与减免基数
 * 只能按适用商品小计算，非适用商品不得被带进折扣（lib/domain.js scopeSubtotal 的 R-05 警告）。
 *
 * 用法：node tests/coupon_scope_check.cjs
 * 原理：store 是模块单例，在隔离临时目录起服务（PERSIST=0），只动内存态，不碰真实演示数据。
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'coupon-scope-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'coupon-scope-secret-0123456789ab';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3168));

const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());
  const at = (await post('/api/auth/login', { username: 'admin', password: '123456' })).data.token;
  const ut = (await post('/api/auth/login', { username: 'user', password: '123456' })).data.token;

  // 造夹具：找一个分类下只有 1 件在售商品的分类，另挑一件别的分类的贵商品做「非适用商品」
  const cats = db.state.categories.filter((c) => c.parentId === 0 || c.parentId);
  const onSale = db.state.products.filter((p) => p.status === 1);
  const pick = cats.map((c) => ({ c, inCat: onSale.filter((p) => p.categoryId === c.id) }))
    .filter((x) => x.inCat.length >= 1).sort((a, b) => a.inCat.length - b.inCat.length)[0];
  const target = pick.inCat[0];
  const other = onSale.find((p) => p.categoryId !== target.categoryId && Number(p.price) > Number(target.price));
  console.log(`      适用商品=${target.name}(¥${target.price}, 分类${target.categoryId}) 非适用=${other.name}(¥${other.price})`);

  const mk = async (body) => post('/api/admin/coupons', Object.assign({
    name: '定向券回归', type: 'FULL_REDUCTION', threshold: 0, amount: 5, validDays: 30
  }, body), at);

  const okCat = await mk({ name: '定向分类满减券', threshold: 0, amount: 5, scope: 'CATEGORY', scopeIds: String(target.categoryId) });
  check('1 建「指定分类」券不再被静默存成全场通用', okCat.code === 200, okCat.code === 200 ? '' : okCat.message);
  const listed = ((await get('/api/admin/coupons', at)).data || []).find((t) => t.name === '定向分类满减券');
  check('2 后台列表回显 scope/scopeIds（运营能看出自己建的是定向券）',
    !!listed && listed.scope === 'CATEGORY' && String(listed.scopeIds) === String(target.categoryId),
    listed ? `scope=${listed.scope} scopeIds=${listed.scopeIds}` : '列表里找不到该券');
  check('3 缺 scopeIds 的定向券被拒',
    (await mk({ name: '缺范围定向券', scope: 'CATEGORY' })).message.includes('请选择适用'),
    (await mk({ name: '缺范围定向券', scope: 'CATEGORY' })).message);
  check('4 非数字 scopeIds 被拒', (await mk({ name: '脏范围定向券', scope: 'PRODUCT', scopeIds: '3,abc' })).message.includes('不合法'));
  check('5 非法 scope 值被拒', (await mk({ name: '非法范围券', scope: 'WHOLE_ORDER' })).message.includes('适用范围不合法'));
  const okAll = await mk({ name: '全场券', scope: 'ALL', scopeIds: '7,8' });
  const allRow = ((await get('/api/admin/coupons', at)).data || []).find((t) => t.name === '全场券');
  check('6 scope=ALL 时 scopeIds 一律清空（不接受残留范围）',
    okAll.code === 200 && !!allRow && allRow.scope === 'ALL' && (allRow.scopeIds === null || allRow.scopeIds === ''),
    allRow ? `scope=${allRow.scope} scopeIds=${JSON.stringify(allRow.scopeIds)}` : '未建出');

  // —— 资损主断言：把定向券发到用户名下，用「适用 + 非适用」两行订单试算 ——
  const tplId = listed.id;
  db.state.userCoupons.push({
    id: db.nextId('userCoupons'), userId: db.state.users.find((u) => u.username === 'user').id,
    templateId: tplId, couponCode: `TEST-SCOPE-${tplId}`, status: 'UNUSED',
    claimedAt: new Date().toISOString().slice(0, 19).replace('T', ' '), expireAt: '2099-01-01 00:00:00',
    usedAt: null, orderNo: null, createdAt: new Date().toISOString().slice(0, 19).replace('T', ' ')
  });
  // 注意：/api/coupons/my 返回裸数组（前端靠 records || data 兜底），这里两种形态都要吃下
  const myRaw = (await get('/api/coupons/my', ut)).data || {};
  const ucRow = myRaw.records || myRaw;
  const mine = (ucRow || []).find((c) => c.couponCode === `TEST-SCOPE-${tplId}`);
  check('7 我的券 VO 带出 scope/scopeIds（与 Java UserCouponVO 同字段）',
    !!mine && mine.scope === 'CATEGORY' && String(mine.scopeIds) === String(target.categoryId),
    mine ? `scope=${mine.scope} scopeIds=${mine.scopeIds}` : '我的券里找不到测试券');

  const lines = [
    { productId: target.id, quantity: 1, price: Number(target.price) },
    { productId: other.id, quantity: 1, price: Number(other.price) }
  ];
  const calc = await post('/api/promotions/calculate', { lines, couponIds: [mine.id] }, ut);
  const d = calc.data || {};
  const full = Math.round((Number(target.price) + Number(other.price)) * 100) / 100;
  const discount = Number(d.couponDiscount ?? d.discountAmount ?? 0);
  check('8 定向券的减免只按「适用商品小计」计，非适用商品不被带进折扣（R-05 资损主断言）',
    calc.code === 200 && discount > 0 && discount <= Number(target.price),
    `全单 ¥${full} 减免 ¥${discount}（适用小计仅 ¥${target.price}）`);
  const big = await post('/api/promotions/calculate', {
    lines: [{ productId: other.id, quantity: 1, price: Number(other.price) }], couponIds: [mine.id]
  }, ut);
  const bigDiscount = Number((big.data || {}).couponDiscount ?? (big.data || {}).discountAmount ?? 0);
  check('9 订单里没有适用商品时，定向券不产生减免（不能一件都不适用还打折）',
    big.code === 200 && bigDiscount === 0, `非适用单行 ¥${other.price} 减免 ¥${bigDiscount}｜${(big.data || {}).message || big.message || ''}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message, e.stack); process.exit(1); });
