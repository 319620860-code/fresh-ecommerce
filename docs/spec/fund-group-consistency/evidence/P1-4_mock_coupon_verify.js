'use strict';
/**
 * P1-4 实测：Mock（web-preview）券不可用口径已与 Java PromotionServiceImpl 统一为「严格抛错」。
 * 运行：node docs/spec/fund-group-consistency/evidence/P1-4_mock_coupon_verify.js
 * 零副作用：PERSIST=0 + 临时 STATE_DIR。
 */
const path = require('path');
const os = require('os');
process.env.PERSIST = '0';
process.env.STATE_DIR = process.env.STATE_DIR || path.join(os.tmpdir(), 'rtc_p14_ut');

const ROOT = process.env.MOCK_ROOT || 'D:/biyesheji/fresh-ecommerce/web-preview-legacy';
const db = require(ROOT + '/lib/store');
const D = require(ROOT + '/lib/domain');
const U = require(ROOT + '/lib/util');

let pass = 0, fail = 0;
function check(name, cond, detail) {
  if (cond) { pass++; console.log(`  PASS  ${name}  ${detail || ''}`); }
  else { fail++; console.log(`  FAIL  ${name}  ${detail || ''}`); }
}

const user = db.state.users.find((u) => u.memberLevelId === 1) || db.state.users[0];
const prodA = db.state.products.find((p) => p.status === 1 && p.categoryId != null);
const prodB = db.state.products.find((p) => p.status === 1 && p.categoryId != null && p.categoryId !== prodA.categoryId);
console.log(`seed: user=${user.id} prodA=${prodA.id}(cat=${prodA.categoryId}) prodB=${prodB.id}(cat=${prodB.categoryId})`);

let nextTpl = 91001, nextUc = 910001;
function makeCoupon({ scope = 'ALL', scopeIds = null, type = 'FULL_REDUCTION', threshold = 0,
                      amount = 10, rate = null, cap = null, status = 1, ucStatus = 'UNUSED',
                      expireAt = '2099-01-01 00:00:00', tplStatus = 1 }) {
  const tplId = nextTpl++;
  db.state.couponTemplates.push({
    id: tplId, templateCode: 'P14_' + tplId, name: 'P14', type, threshold, amount,
    discountRate: rate, discountCap: cap, scope,
    scopeIds: scopeIds == null ? null : String(scopeIds),
    perLimit: 1, totalCount: 9999, claimedCount: 0, validDays: 30, status: tplStatus,
    startTime: '2020-01-01 00:00:00', endTime: '2099-01-01 00:00:00'
  });
  const ucId = nextUc++;
  db.state.userCoupons.push({
    id: ucId, userId: user.id, templateId: tplId, couponCode: 'P14' + ucId, status: ucStatus,
    claimedAt: '2026-01-01 00:00:00', expireAt, usedAt: null, orderNo: null
  });
  return ucId;
}

function expectBiz(name, lines, ucId, expectedMsg) {
  let msg = null;
  try {
    D.computePromotion(user, lines, [ucId], false);
  } catch (e) {
    msg = e.message;
  }
  check(name, msg === expectedMsg, `期望抛「${expectedMsg}」，实际=${msg === null ? '未抛错（静默忽略）' : '「' + msg + '」'}`);
}

// 修复前口径（不可用券被静默过滤）：同一输入照常下单且 couponDiscount=0
function oldSilentOutcome(lines) {
  const p = D.computePromotion(user, lines, [], false);
  return { couponDiscount: p.couponDiscount, payable: p.payable };
}

const linesA1 = [{ productId: prodA.id, quantity: 1 }];
const oldOut = oldSilentOutcome(linesA1);
console.log(`修复前（静默忽略）示例：couponDiscount=${oldOut.couponDiscount} payable=${oldOut.payable}`);

// 1) 券不存在（不属于当前用户 / id 不存在）
expectBiz('券不存在 → 抛「优惠券不存在」', linesA1, 99999999, '优惠券不存在');

// 2) 已使用
expectBiz('已使用 → 抛「优惠券已使用」', linesA1,
  makeCoupon({ ucStatus: 'USED' }), '优惠券已使用');

// 3) 已过期
expectBiz('已过期 → 抛「优惠券已过期」', linesA1,
  makeCoupon({ expireAt: '2020-01-01 00:00:00' }), '优惠券已过期');

// 4) 模板失效
expectBiz('模板失效 → 抛「优惠券已失效」', linesA1,
  makeCoupon({ tplStatus: 0 }), '优惠券已失效');

// 5) 不适用当前商品（CATEGORY 券指向 prodB 分类，购物车只有 prodA）
expectBiz('不适用商品 → 抛「此券不适用于当前商品」', linesA1,
  makeCoupon({ scope: 'CATEGORY', scopeIds: [prodB.categoryId] }), '此券不适用于当前商品');

// 6) 未满门槛
const threshold = Number(prodA.price) + 1;
expectBiz('未满门槛 → 抛「适用商品未满 ¥X，不可用此券」', linesA1,
  makeCoupon({ threshold }), `适用商品未满 ¥${threshold}，不可用此券`);

// 7) 正常券仍然可用（严格校验不能误伤可用券）
{
  const ucId = makeCoupon({ threshold: 0, amount: 10 });
  const promo = D.computePromotion(user, linesA1, [ucId], false);
  check('可用券仍正常抵扣 10', promo.couponDiscount === 10, `couponDiscount=${promo.couponDiscount}`);
  const p0 = D.computePromotion(user, linesA1, [], false);
  check('可用券使应付金额减少 10', Math.abs((p0.payable - promo.payable) - 10) < 0.01,
    `noCoupon=${p0.payable} withCoupon=${promo.payable}`);
}

console.log(`\nRESULT pass=${pass} fail=${fail}`);
process.exit(fail === 0 ? 0 : 1);
