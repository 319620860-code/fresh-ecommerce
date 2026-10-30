'use strict';
/**
 * 单测：验证镜像 computePromotion 已对齐后端 R-05 scope 逻辑。
 * 运行：PERSIST=0 STATE_DIR=<tmp> node test_scope_unify.js
 * 不依赖运行中的 3164 实例，零副作用（STATE_DIR 指向临时目录）。
 */
process.env.PERSIST = '0';
process.env.STATE_DIR = process.env.STATE_DIR || 'C:/Users/asus/AppData/Local/Temp/rtc_scope_ut';

const db = require('D:/biyesheji/fresh-ecommerce/web-preview/lib/store');
const D = require('D:/biyesheji/fresh-ecommerce/web-preview/lib/domain');

let pass = 0, fail = 0;
function check(name, cond, detail) {
  if (cond) { pass++; console.log(`  PASS  ${name}  ${detail || ''}`); }
  else { fail++; console.log(`  FAIL  ${name}  ${detail || ''}`); }
}

// 取一个普通会员用户
const user = db.state.users.find((u) => u.memberLevelId === 1) || db.state.users[0];
const products = db.state.products;
console.log(`seed: users=${db.state.users.length} products=${products.length} coupons=${db.state.couponTemplates.length}`);

// 选两个不同分类的商品，构造 scope 场景
const prodA = products.find((p) => p.status === 1 && p.categoryId != null);
const prodB = products.find((p) => p.status === 1 && p.categoryId != null && p.categoryId !== prodA.categoryId);
console.log(`prodA id=${prodA.id} cat=${prodA.categoryId} price=${prodA.price} ; prodB id=${prodB.id} cat=${prodB.categoryId} price=${prodB.price}`);

// 工具：构造一张 scope 券模板 + 对应用户券
let nextTpl = 90001, nextUc = 900001;
function makeCoupon(scope, scopeIds, type, threshold, amount, rate, cap) {
  const tplId = nextTpl++;
  db.state.couponTemplates.push({
    id: tplId, templateCode: 'UT_' + tplId, name: 'UT', type, threshold, amount: amount || null,
    discountRate: rate || null, discountCap: cap || null, scope, scopeIds: scopeIds == null ? null : String(scopeIds),
    perLimit: 1, totalCount: 9999, claimedCount: 0, validDays: 30, status: 1,
    startTime: '2020-01-01 00:00:00', endTime: '2099-01-01 00:00:00'
  });
  const ucId = nextUc++;
  db.state.userCoupons.push({
    id: ucId, userId: user.id, templateId: tplId, couponCode: 'UT' + ucId, status: 'UNUSED',
    claimedAt: '2026-01-01 00:00:00', expireAt: '2099-01-01 00:00:00', usedAt: null, orderNo: null
  });
  return ucId;
}

// ---- 用例1：回归 ALL 满99减15（镜像 seed 的 FULL99_15，templateId 应为 2）----
{
  const tpl = db.state.couponTemplates.find((t) => t.templateCode === 'FULL99_15');
  const uc = db.state.userCoupons.find((c) => c.templateId === tpl.id && c.userId === user.id && c.status === 'UNUSED');
  // 若用户没这张券则造一张
  let ucId = uc ? uc.id : (() => { const id = nextUc++; db.state.userCoupons.push({ id, userId: user.id, templateId: tpl.id, couponCode: 'UT', status: 'UNUSED', claimedAt: '2026-01-01 00:00:00', expireAt: '2099-01-01 00:00:00', usedAt: null, orderNo: null }); return id; })();
  const lines = [{ productId: 7, quantity: 3 }]; // 35.80*3 = 107.40
  const promo = D.computePromotion(user, lines, [ucId], false);
  check('ALL 满99减15 应抵15', promo.couponDiscount === 15, `couponDiscount=${promo.couponDiscount}`);
  check('ALL 可抵扣后 payable=92.40', Math.abs(promo.payable - 92.40) < 0.01, `payable=${promo.payable}`);
}

// ---- 用例2：CATEGORY 定向券，仅命中 prodA 分类（小计 107.40>=50 抵10）----
{
  const ucId = makeCoupon('CATEGORY', prodA.categoryId, 'FULL_REDUCTION', 50, 10, null, null);
  const lines = [{ productId: prodA.id, quantity: 3 }]; // 仅命中分类
  const promo = D.computePromotion(user, lines, [ucId], false);
  check('CATEGORY 全命中分类 应抵10', promo.couponDiscount === 10, `couponDiscount=${promo.couponDiscount}`);
}

// ---- 用例3：CATEGORY 定向券，购物车只有“非命中分类”商品（小计>=50 但不在范围）→ 不抵扣 ----
{
  const ucId = makeCoupon('CATEGORY', prodA.categoryId, 'FULL_REDUCTION', 50, 10, null, null);
  const lines = [{ productId: prodB.id, quantity: 5 }]; // 仅非命中分类
  const promo = D.computePromotion(user, lines, [ucId], false);
  check('CATEGORY 无命中商品 应不抵扣', promo.couponDiscount === 0 && promo.usedCoupons.length === 0, `couponDiscount=${promo.couponDiscount}`);
}

// ---- 用例4：CATEGORY 定向券，混合购物车（命中50 + 非命中200）→ 仅按命中50抵10 ----
{
  const ucId = makeCoupon('CATEGORY', prodA.categoryId, 'FULL_REDUCTION', 50, 10, null, null);
  const lines = [{ productId: prodA.id, quantity: 2 }, { productId: prodB.id, quantity: 5 }];
  const promo = D.computePromotion(user, lines, [ucId], false);
  check('CATEGORY 混合购物车 仅按命中小计抵10', promo.couponDiscount === 10, `couponDiscount=${promo.couponDiscount}`);
}

// ---- 用例5：PRODUCT 定向券，仅命中指定商品 ----
{
  const ucId = makeCoupon('PRODUCT', prodA.id, 'FULL_REDUCTION', 50, 10, null, null);
  const lines = [{ productId: prodA.id, quantity: 3 }];
  const promo = D.computePromotion(user, lines, [ucId], false);
  check('PRODUCT 命中 应抵10', promo.couponDiscount === 10, `couponDiscount=${promo.couponDiscount}`);
}
{
  const ucId = makeCoupon('PRODUCT', prodA.id, 'FULL_REDUCTION', 50, 10, null, null);
  const lines = [{ productId: prodB.id, quantity: 5 }];
  const promo = D.computePromotion(user, lines, [ucId], false);
  check('PRODUCT 未命中 应不抵扣', promo.couponDiscount === 0, `couponDiscount=${promo.couponDiscount}`);
}

// ---- 用例6：DISCOUNT 定向券，折扣基数=适用小计（非全单）----
{
  // prodA 单价 *3 = 假设 107.40，折扣率 0.9 → 折扣额 = 适用小计*0.1 封顶 cap
  const ucId = makeCoupon('CATEGORY', prodA.categoryId, 'DISCOUNT', 50, null, 0.9, 100);
  const lines = [{ productId: prodA.id, quantity: 3 }, { productId: prodB.id, quantity: 5 }];
  const promo = D.computePromotion(user, lines, [ucId], false);
  const expected = Math.min(100, prodA.price * 3 * 0.1);
  check('DISCOUNT 基数=适用小计', Math.abs(promo.couponDiscount - Number(expected.toFixed(2))) < 0.01, `couponDiscount=${promo.couponDiscount} expected~${expected.toFixed(2)}`);
}

console.log(`\n结果: PASS=${pass} FAIL=${fail}`);
process.exit(fail ? 1 : 0);
