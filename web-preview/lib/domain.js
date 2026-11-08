'use strict';
/** 领域共享逻辑：VO 构建、促销引擎、运费/温区、订单状态机文案 */
const db = require('./store');
const U = require('./util');
// 券不可用时与后端一致走业务错误（HTTP 200 + code 500），不能静默丢弃
const { biz } = require('./core');

const STATUS_TEXT = {
  CREATED: '待支付', PAID: '已支付', SHIPPED: '已发货', DELIVERED: '已收货',
  COMPLETED: '已完成', CANCELLED: '已取消'
};
/**
 * 管理端运营口径（履约阶段语义），逐字对齐后端 OrderStatusText.OPS：
 * 用户/商家侧看到「已支付 / 已发货 / 已收货」，运营看板看「待发货 / 配送中 / 已送达」。
 */
const OPS_STATUS_TEXT = {
  CREATED: '待支付', PAID: '待发货', SHIPPED: '配送中',
  DELIVERED: '已送达', COMPLETED: '已完成', CANCELLED: '已取消'
};
const ORDER_TYPE_TEXT = { NORMAL: '普通订单', SECKILL: '秒杀订单', PRESALE: '预售订单' };
const DELIVERY_TYPE_TEXT = { NORMAL: '普通配送', COLD_CHAIN: '冷链配送' };
const DELIVERY_MODE_TEXT = { STANDARD: '标准配送', HALF_HOUR: '半小时达' };
const REFUND_STATUS_TEXT = {
  NONE: '无退款', APPLIED: '退款审核中', APPROVED: '已同意退款', REJECTED: '已驳回退款',
  REFUNDED: '已退款', PARTIAL_REFUNDED: '部分退款'
};
const BIZ_TYPE_TEXT = {
  ORDER_RESERVE: '下单预占', ORDER_CANCEL: '取消回补', PURCHASE_IN: '采购入库',
  MANUAL: '后台调整', DAMAGE: '损耗出库', EXPIRE: '过期报废', REFUND_PARTIAL: '部分退款回补'
};
const NOTIFY_TYPE_TEXT = { ORDER: '订单通知', COUPON: '优惠券', SLA_ALERT: '履约告警', STOCK: '库存预警', SUPPLIER: '供应商资质', SYSTEM: '系统通知' };

const P = (id) => db.state.products.find((p) => p.id === Number(id));
const merchantName = (id) => db.state.merchants.find((m) => m.id === id)?.shopName || null;
const catNameOf = (id) => db.state.categories.find((c) => c.id === id)?.name || '';

/**
 * 新店扶持（冷启动）：商家入驻 ≤7 天的商品打 newMerchant 标（与 Java merchant.new-boost.days 对齐）。
 * createdAt 兼容数字时间戳（seed）与 'yyyy-MM-dd HH:mm:ss'（老状态持久化）两种形态。
 */
const NEW_BOOST_DAYS = 7;
function isNewMerchant(merchantId) {
  const m = db.state.merchants.find((x) => x.id === merchantId);
  if (!m || !m.createdAt) return false;
  const at = typeof m.createdAt === 'number'
    ? m.createdAt
    : new Date(String(m.createdAt).replace(' ', 'T') + '+08:00').getTime();
  return Number.isFinite(at) && at > Date.now() - NEW_BOOST_DAYS * 86400e3;
}

/** 折扣是否仍在生效窗口内（对齐 Java 折扣行的 status=1 AND start<now<end 语义） */
function inWindow(expireAt) {
  if (!expireAt) return true;
  return new Date(String(expireAt).replace(' ', 'T') + '+08:00').getTime() > Date.now();
}

/** 商品生效价：动态折扣 > 临期折扣 > 售价；两种折扣都要过生效窗口，越界即回落售价（T29-B） */
function effPrice(p) {
  if (p.dynamicPrice != null && p.dynamicExpireAt && inWindow(p.dynamicExpireAt)) {
    return p.dynamicPrice;
  }
  if (p.discountPrice != null && inWindow(p.discountExpireAt)) return p.discountPrice;
  return p.price;
}

/** 是否带生效中的临期折扣（Java 侧由 activeDiscounts 的时间窗查询给出） */
function hasDiscount(p) {
  return p.discountPrice != null && inWindow(p.discountExpireAt);
}

/** 对外披露的折扣价：与 Java toVO 一致，折扣不在生效窗口时不下发折扣字段 */
function effDiscount(p) {
  const active = hasDiscount(p);
  return { discountPrice: active ? p.discountPrice : null, discountRate: active ? (p.discountRate ?? null) : null };
}

/** 付费会员是否生效中（卡密激活；与 Java MemberLevelRule.paidActive 同判据） */
function paidActive(user) {
  if (!user || !user.paidLevelId || !user.memberExpireAt) return false;
  return new Date(String(user.memberExpireAt).replace(' ', 'T') + '+08:00').getTime() > Date.now();
}

/** 生效等级 id：付费会员优先，其次成长值等级 */
function effectiveLevelId(user) {
  if (!user) return null;
  if (paidActive(user)) return user.paidLevelId;
  return user.memberLevelId || (db.state.memberLevels[0] || {}).id;
}

/** 会员生效等级实体（下单折扣、券定向、权益展示统一走这里，避免口径分裂） */
function memberLevel(user) {
  const id = effectiveLevelId(user);
  return db.state.memberLevels.find((l) => l.id === id) || db.state.memberLevels[0];
}

/**
 * 成长值变动后的等级复核：取 growthMin <= growth 的最高档。
 * 只升不降（成长值不扣回口径）；升级发站内信引导查看新权益。返回是否发生升级。
 */
function checkMemberUpgrade(user) {
  const levels = [...db.state.memberLevels].sort((a, b) => a.growthMin - b.growthMin);
  const target = [...levels].reverse().find((l) => (user.growth || 0) >= l.growthMin);
  if (!target || target.id <= (user.memberLevelId || levels[0].id)) return false;
  user.memberLevelId = target.id;
  pushNotification(
    user.id, 'MEMBER', '会员升级啦',
    `恭喜！您已升级为${target.name}，全场商品享 ${Math.round(target.discountRate * 100) / 10} 折会员价、积分 ${target.pointsRate} 倍，快去逛逛吧`,
    '/profile', `MEMBER_UP:${target.id}`
  );
  return true;
}

function userVO(u) {
  return {
    id: u.id, username: u.username, nickname: u.nickname,
    // 与 Spring 后端 toVO 契约一致：本人手机号不下发脱敏值（前端展示时统一本地 maskPhone），
    // 否则「个人中心-修改密码」会拿 183****9164 去发短信，被手机号格式校验拒绝
    phone: u.phone,
    email: u.email, avatar: u.avatar, role: u.role
  };
}

function productVO(p, extra = {}) {
  return {
    id: p.id, name: p.name, subtitle: p.subtitle, mainImage: p.mainImage,
    price: effPrice(p), originalPrice: p.originalPrice, ...effDiscount(p),
    stock: p.stock, unit: p.unit, originPlace: p.originPlace, expiryDate: p.expiryDate,
    specWeight: p.specWeight ?? null, weightTolerance: p.weightTolerance ?? null,
    servingTag: p.servingTag ?? null,
    qualityReportUrl: p.qualityReportUrl ?? null, qualityReportName: p.qualityReportName ?? null,
    freshnessLevel: p.freshnessLevel, coldChainRequired: p.coldChainRequired, sales: p.sales,
    categoryId: p.categoryId, categoryName: catNameOf(p.categoryId),
    merchantId: p.merchantId, merchantName: merchantName(p.merchantId),
    newMerchant: isNewMerchant(p.merchantId), ...extra
  };
}

function merchantProductVO(p) {
  return {
    ...productVO(p, { merchantName: null }),
    alertThreshold: p.alertThreshold, status: p.status, tempZone: p.tempZone,
    costPrice: p.costPrice ?? null,
    images: p.images, shelfLifeDays: p.shelfLifeDays, productionDate: p.productionDate,
    qualityReportUrl: p.qualityReportUrl ?? null, qualityReportName: p.qualityReportName ?? null,
    description: p.description, createdAt: U.fmt(p.createdAt),
    dynamicRate: p.dynamicRate ?? null, dynamicPrice: p.dynamicPrice ?? null,
    dynamicExpireAt: p.dynamicExpireAt ?? null
  };
}

function productDetailVO(p) {
  const images = (p.images || '').split(',').filter(Boolean);
  const merchant = db.state.merchants.find((m) => m.id === p.merchantId) || null;
  // 与 Java ProductServiceImpl.detail 同口径：上架 + 店铺过审即可购买；
  // 库存与配送区域在结算/下单时校验，Java 详情页同样不把库存并入 purchasable。
  const onShelf = p.status === 1;
  const merchantApproved = merchant == null || merchant.auditStatus === 'APPROVED';
  const purchasable = onShelf && merchantApproved;
  const related = db.state.products
    .filter((x) => x.id !== p.id && x.categoryId === p.categoryId && x.status === 1)
    .sort((a, b) => b.sales - a.sales)
    .slice(0, 4)
    .map((x) => productVO(x));
  return {
    ...productVO(p),
    status: p.status,
    merchantAuditStatus: merchant ? merchant.auditStatus : null,
    purchasable,
    unavailableReason: !onShelf
      ? '商品已下架，仅支持查看历史信息'
      : (merchantApproved ? null : '店铺未通过平台审核，商品暂不可购买'),
    // Mock 无规格表：返回空数组，保持与 Java 详情字段同名同义（前端 specs 计算属性按空数组处理）
    specs: [],
    images: images.length ? images : [p.mainImage],
    shelfLifeDays: p.shelfLifeDays, productionDate: p.productionDate,
    description: p.description, merchantLogo: null,
    merchantColdChainCertified: merchant?.coldChainCertified ?? 0,
    relatedProducts: related
  };
}

/** 购物车条目 VO（含失效判定） */
function cartItemVO(item) {
  const p = P(item.productId);
  if (!p || p.status !== 1) {
    return { ...item, name: '商品已下架', mainImage: p?.mainImage || '/products/placeholder.svg', price: 0, subtotal: 0, invalid: true, invalidReason: '商品已下架' };
  }
  const price = effPrice(p);
  let invalid = false;
  let invalidReason = null;
  if (p.stock <= 0) { invalid = true; invalidReason = '商品已售罄'; }
  else if (item.quantity > p.stock) { invalid = true; invalidReason = `库存不足，仅剩 ${p.stock} 件`; }
  else if (activePresaleOf(p.id)) { invalid = true; invalidReason = '商品预售中，请前往预售频道预约'; }
  return {
    id: item.id, productId: item.productId, name: p.name, subtitle: p.subtitle,
    mainImage: p.mainImage, price, originalPrice: p.originalPrice, discountPrice: effPrice(p),
    unit: p.unit, stock: p.stock, freshnessLevel: p.freshnessLevel, coldChainRequired: p.coldChainRequired,
    quantity: item.quantity, checked: invalid ? 0 : item.checked,
    subtotal: invalid ? 0 : U.round2(price * item.quantity), invalid, invalidReason
  };
}

function activePresaleOf(productId) {
  const now = Date.now();
  return db.state.presales.find((a) => {
    if (a.productId !== productId || a.status !== 1) return false;
    const s = new Date(a.startTime.replace(' ', 'T') + '+08:00').getTime();
    const e = new Date(a.endTime.replace(' ', 'T') + '+08:00').getTime();
    return now >= s && now < e;
  });
}

/** 我的券 VO */
function userCouponVO(uc) {
  const t = db.state.couponTemplates.find((x) => x.id === uc.templateId) || {};
  return {
    id: uc.id, templateId: uc.templateId, name: t.name, type: t.type, threshold: t.threshold,
    amount: t.amount, discountRate: t.discountRate, discountCap: t.discountCap,
    // 与 Java UserCouponVO 同字段：下单页要按范围提示「限指定商品」，缺了就一律显示成全场通用
    scope: t.scope || 'ALL', scopeIds: t.scopeIds || null,
    status: uc.status, couponCode: uc.couponCode,
    claimedAt: uc.claimedAt, expireAt: uc.expireAt
  };
}

/**
 * 优惠券适用范围小计（对齐后端 PromotionServiceImpl.scopeSubtotal / R-05）：
 * 定向券（CATEGORY / PRODUCT）的门槛与折扣基数一律按「适用商品小计（会员价后）」计算，
 * 严禁按全单商品总额计算——否则一件定向商品即可带全单打折，造成超付与资损。
 * scope=ALL 或 scopeIds 为空 → 返回全单小计。
 */
function scopeSubtotal(tpl, lines, perItemPrice) {
  const ids = (tpl.scopeIds == null || String(tpl.scopeIds).trim() === '')
    ? []
    : String(tpl.scopeIds).split(',').map((s) => s.trim()).filter((s) => s !== '').map(Number);
  const allScope = !tpl.scope || tpl.scope === 'ALL' || ids.length === 0;
  let total = 0;
  for (const line of lines) {
    if (!allScope) {
      const p = P(line.productId);
      if (!p) continue;
      if (tpl.scope === 'CATEGORY') {
        if (p.categoryId == null || !ids.includes(Number(p.categoryId))) continue;
      } else if (tpl.scope === 'PRODUCT') {
        if (!ids.includes(Number(line.productId))) continue;
      }
    }
    const price = perItemPrice[line.productId];
    if (price == null) continue;
    const qty = Math.max(1, parseInt(line.quantity, 10) || 1);
    total = U.round2(total + price * qty);
  }
  return total;
}

/**
 * 可用券（UNUSED 未过期 模板启用 且适用商品达到门槛）。
 * R-05 对齐后端：门槛与适用性按「适用商品小计（会员价后）」判断，
 * 定向券（CATEGORY/PRODUCT）不会因全单金额够而被误列可用。
 */
function availableCoupons(user, lines, perItemPrice) {
  const now = Date.now();
  return db.state.userCoupons
    .filter((uc) => uc.userId === user.id && uc.status === 'UNUSED')
    .filter((uc) => new Date(uc.expireAt.replace(' ', 'T') + '+08:00').getTime() > now)
    .map((uc) => ({ uc, t: db.state.couponTemplates.find((x) => x.id === uc.templateId) }))
    .filter(({ t }) => t && t.status === 1)
    .map(({ uc, t }) => ({ uc, t, vo: userCouponVO(uc) }))
    .filter(({ t, vo }) => {
      const scopeTotal = scopeSubtotal(t, lines, perItemPrice);
      if (scopeTotal <= 0) return false;
      if (t.threshold != null && t.threshold > scopeTotal) return false;
      return true;
    })
    .map(({ vo }) => vo);
}

/** 促销试算引擎（与下单同一口径：会员价 → 券 → 积分） */
function computePromotion(user, lines, couponIds, usePoints) {
  const rate = memberLevel(user).discountRate;
  const perItemPrice = {};
  let rawTotal = 0;
  let productTotal = 0;
  for (const line of lines) {
    const p = P(line.productId);
    if (!p) throw new Error('商品不存在');
    const qty = Math.max(1, parseInt(line.quantity, 10) || 1);
    const base = line.price != null ? Number(line.price) : effPrice(p);
    const unit = line.price != null ? base : U.round2(base * rate);
    perItemPrice[line.productId] = unit;
    rawTotal += base * qty;
    productTotal += unit * qty;
  }
  productTotal = U.round2(productTotal);
  const memberDiscount = U.round2(rawTotal - productTotal);

  // 优惠券：满减与折扣各取同类最优，可叠加，封顶商品总额。
  // P1-4 口径统一：用户勾选的券一律严格校验，不可用就拒绝下单并说明原因。
  // 旧实现 filter 掉不可用券后照常下单，前端显示抵扣、实付却没减，用户以为享受了优惠（资金口径失真）。
  let couponDiscount = 0;
  const usedCoupons = [];
  if (couponIds && couponIds.length) {
    const now = Date.now();
    const requested = [...new Set(couponIds.map(Number))];
    let bestFull = null;
    let bestDisc = null;
    for (const cid of requested) {
      const uc = db.state.userCoupons.find((x) => x.id === cid && x.userId === user.id);
      if (!uc) throw biz('优惠券不存在');
      if (uc.status !== 'UNUSED') throw biz('优惠券已使用');
      if (uc.expireAt && new Date(uc.expireAt.replace(' ', 'T') + '+08:00').getTime() <= now) {
        throw biz('优惠券已过期');
      }
      const t = db.state.couponTemplates.find((x) => x.id === uc.templateId);
      if (!t || t.status !== 1) throw biz('优惠券已失效');
      // R-05 对齐后端：门槛按适用商品小计判断（ALL 券二者相等，行为不变）
      const scopeTotal = scopeSubtotal(t, lines, perItemPrice);
      if (scopeTotal <= 0) throw biz('此券不适用于当前商品');
      if (t.threshold > scopeTotal) {
        throw biz(`适用商品未满 ¥${t.threshold}，不可用此券`);
      }
      if (t.type === 'FULL_REDUCTION') {
        if (!bestFull || t.amount > bestFull.t.amount) bestFull = { uc, t };
      } else if (t.type === 'DISCOUNT') {
        const value = U.round2(Math.min(t.discountCap || Infinity, scopeTotal * (1 - t.discountRate)));
        if (!bestDisc || value > bestDisc.value) bestDisc = { uc, t, value };
      }
    }
    if (bestFull) { couponDiscount += bestFull.t.amount; usedCoupons.push(userCouponVO(bestFull.uc)); }
    if (bestDisc) { couponDiscount = U.round2(couponDiscount + bestDisc.value); usedCoupons.push(userCouponVO(bestDisc.uc)); }
    couponDiscount = U.round2(Math.min(couponDiscount, productTotal));
  }

  // 积分：100 积分 = 1 元，上限为券后金额的 50%
  let pointsUsed = 0;
  let pointsDiscount = 0;
  if (usePoints) {
    const afterCoupon = U.round2(productTotal - couponDiscount);
    pointsUsed = Math.min(user.points, Math.floor(afterCoupon * 0.5 * 100));
    pointsDiscount = U.round2(pointsUsed / 100);
  }
  const payable = U.round2(productTotal - couponDiscount - pointsDiscount);
  return {
    productTotal, memberDiscount, couponDiscount, pointsUsed, pointsDiscount, payable,
    memberRate: rate, perItemPrice,
    usedCoupon: usedCoupons[0] || null, usedCoupons,
    availableCoupons: availableCoupons(user, lines, perItemPrice)
  };
}

/** 按地址城市匹配配送区域（双向包含），校验起送价；allowBelowMin 只豁免起送价，不豁免区域覆盖 */
function zoneFor(city, productTotal, allowBelowMin = false) {
  const zones = db.state.deliveryZones;
  const matched = zones.filter((z) => z.city === city || (city || '').includes(z.city) || z.city.includes(city || ''));
  // 区域不命中一律返回 null，由调用方拒绝（第十一轮红队：null 当免运费放行是资损入口）。
  // 活动单曾经的写法是 allowBelowMin 时直接 return matched[0] || null —— 豁免起送价顺带豁免了区域校验。
  if (!matched.length) return null;
  if (allowBelowMin) return matched[0];
  for (const z of matched) {
    if (productTotal >= z.minOrderAmount) return z;
  }
  if (matched.length) {
    const z = matched[0];
    // 文案与 Java OrderServiceImpl 起送价校验同句式（含"还差多少"）：stripTrailingZeros().toPlainString()
    // 在 JS 侧等价写法是 Number(toFixed(2)) 去尾零，29.00→29、19.10→19.1
    const plain = (v) => String(Number(Number(v).toFixed(2)));
    throw Object.assign(new Error(`订单金额未达到该区域起送价 ¥${plain(z.minOrderAmount)}，还差 ¥${plain(z.minOrderAmount - productTotal)}`), { biz: true });
  }
  return null;
}

const FREE_FREIGHT_THRESHOLD = 49.0;

function freightFor(zone, productTotal) {
  if (!zone) return 0;
  return productTotal >= FREE_FREIGHT_THRESHOLD ? 0 : zone.deliveryFee;
}

/** 发货/拣货前冷链校验：最近 3 条采样任一超温即拦截 */
const COLD_ZONE_BOUNDS = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] };

/** 冷链温控异常详情：最近 3 条采样任一超温/告警即返回首个异常，否则 null */
function coldChainIssue(productIds) {
  const cold = db.state.products.filter((p) => productIds.includes(p.id) && p.coldChainRequired === 1);
  for (const p of cold) {
    const bounds = COLD_ZONE_BOUNDS[p.tempZone];
    if (!bounds) continue;
    const recs = db.state.temperatureRecords
      .filter((r) => r.productId === p.id)
      .sort((a, b) => (a.recordedAt < b.recordedAt ? 1 : -1))
      .slice(0, 3);
    for (const r of recs) {
      const out = r.temp < bounds[0] || r.temp > bounds[1];
      if (r.status === 'WARN' || out) {
        // 字段名与 Java ColdChainIssueVO 对齐（zoneMin/zoneMax）：前端横幅直接读这两个键
        return {
          productId: p.id, productName: p.name, productImage: p.mainImage, zone: p.tempZone,
          temp: r.temp, zoneMin: bounds[0], zoneMax: bounds[1], recordedAt: r.recordedAt
        };
      }
    }
  }
  return null;
}

function coldChainBreach(productIds) {
  const issue = coldChainIssue(productIds);
  return issue ? P(issue.productId) : null;
}

/** 入库前冷链校验（与发货拦截同口径）：温区近 3 条采样任一超温/告警即抛错，防止「带病入库」 */
function assertStorable(productId) {
  const issue = coldChainIssue([productId]);
  if (issue) {
    // 必须抛 HttpError（biz）而非普通 Error：server.js 的异常分支只透传 HttpError 的
    // message，普通 Error 会被兜成「系统繁忙」，前端看不到具体超温原因
    const { biz } = require('./core');
    throw biz(
      `冷链超温拦截：商品「${issue.productName}」温区 ${issue.zone} 合规区间 ${issue.zoneMin}~${issue.zoneMax}℃，实测 ${issue.temp}℃（记录时间 ${issue.recordedAt}），已禁止入库，请先处理温控告警。`
    );
  }
}

/* ================= 供应商资质口径（与后端 com.fresh.common.SupplierQualification 同规则） ================= */
const QUAL_UNVERIFIED = 'UNVERIFIED';
const QUAL_VERIFIED = 'VERIFIED';
const QUAL_EXPIRED = 'EXPIRED';

const hasText = (v) => !!v && String(v).trim() !== '';
/** 到期日（YYYY-MM-DD 字符串）早于今天才算过期，到期当天仍有效 */
const qualExpiredOn = (expiry, today) => !!expiry && String(expiry) < today;

/** 资质状态：无资质信息→UNVERIFIED；任证件过期→EXPIRED；三证齐全且未过期→VERIFIED；否则 UNVERIFIED */
function qualificationStatus(s, today) {
  if (!s) return QUAL_UNVERIFIED;
  const anyInfo = hasText(s.creditCode) || hasText(s.licenseNo) || hasText(s.foodLicenseNo)
    || hasText(s.licenseExpiry) || hasText(s.foodLicenseExpiry);
  if (!anyInfo) return QUAL_UNVERIFIED;
  if (qualExpiredOn(s.licenseExpiry, today) || qualExpiredOn(s.foodLicenseExpiry, today)) return QUAL_EXPIRED;
  const complete = hasText(s.creditCode) && hasText(s.licenseNo) && hasText(s.foodLicenseNo);
  return complete ? QUAL_VERIFIED : QUAL_UNVERIFIED;
}

/** 是否有已过期证件（采购入库准入用） */
function hasExpiredQualification(s, today) {
  return !!s && (qualExpiredOn(s.licenseExpiry, today) || qualExpiredOn(s.foodLicenseExpiry, today));
}

/** 最早到期日，均未填返回 null */
function earliestQualExpiry(s) {
  if (!s) return null;
  const a = hasText(s.licenseExpiry) ? s.licenseExpiry : null;
  const b = hasText(s.foodLicenseExpiry) ? s.foodLicenseExpiry : null;
  if (!a) return b;
  if (!b) return a;
  return a < b ? a : b;
}

/** 供应商 VO：列表/分页统一带出资质状态，前端档案页直接展示 */
function supplierVO(s, today) {
  return { ...s, qualificationStatus: qualificationStatus(s, today || U.fmtDate(new Date())) };
}

/** 订单 VO（列表/详情/商家端共用） */
/**
 * 平台运力骑手的隐私保护号（对齐 Java PlatformDeliveryServiceImpl）：
 * "139" + 8 位按订单 id 稳定派生的数字，订单存续期间不换号，可直接拨打。
 * Java 侧用随机数，镜像改用确定性派生，便于复现排查且不回写 state.json。
 */
function platformRiderPhone(orderId) {
  const n = 10000000 + (Math.abs(Number(orderId) || 0) * 7) % 89999999;
  return '139' + String(n).padStart(8, '0');
}

/**
 * 骑手联系方式：用户下单后要能联系到在途骑手，不能只给一串掩码。
 * - 平台单：riderName 按 Java 口径是「姓名 + 号码」，拆成独立字段；
 *   历史镜像把号码写成 138****0012 掩码，这里按订单 id 还原成完整虚拟号，不改 state.json。
 * - 自有运力单：从骑手档案取完整号码。
 * 只在订单 VO 里下发；未派单（riderName/riderId 都为空）时不给号码。
 */
function riderContact(o) {
  const raw = String(o.riderName || '').trim();
  const m = raw.match(/^(.*?)\s+(1[3-9]\d[\d*]{4,8})$/);
  if (m) {
    const phone = /\*/.test(m[2]) ? platformRiderPhone(o.id) : m[2];
    return { riderName: m[1], riderPhone: phone };
  }
  if (o.riderId) {
    const r = db.state.riders.find((x) => x.id === o.riderId);
    if (r && r.phone) return { riderName: raw || r.name, riderPhone: r.phone };
  }
  return { riderName: raw, riderPhone: null };
}

function orderVO(o) {
  const items = db.state.orderItems
    .filter((i) => i.orderId === o.id)
    .map((i) => ({
      id: i.id, productId: i.productId, productName: i.productName, productImage: i.productImage,
      price: i.price, quantity: i.quantity, subtotal: i.subtotal, freshnessLevel: i.freshnessLevel
    }));
  const vo = {
    ...o, ...riderContact(o), items,
    // 拣货阶段：前端据此只显示「下一步」按钮（开始拣货 → 拣货完成 → 发货）
    packed: (o.packed === 1 || (db.state.traces || []).some(
      (t) => t.orderId === o.id && String(t.node || '').includes('打包')
    )) ? 1 : 0,
    statusText: STATUS_TEXT[o.status],
    orderTypeText: ORDER_TYPE_TEXT[o.orderType],
    deliveryTypeText: DELIVERY_TYPE_TEXT[o.deliveryType],
    deliveryModeText: DELIVERY_MODE_TEXT[o.deliveryMode],
    refundStatusText: REFUND_STATUS_TEXT[o.refundStatus] || '无退款',
    coldAbnormal: o.coldAbnormal ? 1 : 0
  };
  if (o.status === 'CREATED') {
    const created = new Date(o.createdAt.replace(' ', 'T') + '+08:00').getTime();
    vo.remainSeconds = Math.max(0, 30 * 60 - Math.floor((Date.now() - created) / 1000));
  }
  // 已支付未发货的冷链单：温控异常时给两端同一份「暂缓发货」依据
  if (o.status === 'PAID' && o.deliveryType === 'COLD_CHAIN') {
    const issue = coldChainIssue(items.map((i) => i.productId));
    if (issue) {
      vo.coldBlocked = 1;
      vo.coldHold = issue;
    }
  }
  return vo;
}

function notifyVO(n) {
  return {
    id: n.id, type: n.type, title: n.title, content: n.content, readFlag: n.readFlag,
    link: n.link, bizNo: n.bizNo, createdAt: n.createdAt
  };
}

/** 站内信（bizNo 幂等） */
function pushNotification(userId, type, title, content, link, bizNo) {
  if (bizNo) {
    const dup = db.state.notifications.find((n) => n.bizNo === bizNo && n.userId === userId);
    if (dup) return dup;
  }
  const n = {
    id: db.nextId('notifications'), userId, type, title, content, readFlag: 0,
    link: link || null, bizNo: bizNo || null, createdAt: U.fmt(Date.now())
  };
  db.state.notifications.push(n);
  db.save();
  return n;
}

/**
 * 站内信（bizNo 覆盖语义，对齐后端 replaceByBizNo）：
 * 同 bizNo 只保留最新一条，内容/链接刷新并重置未读。
 * 用于「同一订单多次驳回」——pushNotification 是首条胜出，会让用户永远看到首次理由。
 */
function replaceNotification(userId, type, title, content, link, bizNo) {
  if (!bizNo) return pushNotification(userId, type, title, content, link, bizNo);
  const dup = db.state.notifications.find((n) => n.bizNo === bizNo && n.userId === userId);
  if (!dup) return pushNotification(userId, type, title, content, link, bizNo);
  dup.type = type;
  dup.title = title;
  dup.content = content;
  dup.link = link || null;
  dup.readFlag = 0;
  dup.createdAt = U.fmt(Date.now());
  db.save();
  return dup;
}

/** 库存流水 */
function pushStockLog(product, changeQty, bizType, bizNo, remark, operatorId, reasonCode) {
  const before = product.stock;
  const after = before + changeQty;
  product.stock = after;
  db.state.stockLogs.push({
    id: db.nextId('stockLogs'), merchantId: product.merchantId, productId: product.id,
    changeQty, beforeStock: before, afterStock: after, bizType, bizNo: bizNo || null,
    remark: remark || null, operatorId: operatorId || null,
    reasonCode: reasonCode || null, createdAt: U.fmt(Date.now())
  });
  notifyArrivalReminders(product, before, after);
  db.save();
}

/**
 * 到货提醒触发器：断货→有货的那一刻，通知所有登记过的用户并注销订阅。
 *
 * 登记侧（routes/catalog.js 的 POST /api/products/:id/arrival-reminder）只写了一条
 * bizNo=ARRIVAL:{userId}:{productId} 的「已登记」站内信，此前全仓没有任何地方读它——
 * 用户点了提醒、商家补了货，谁也不会收到通知。这里补上那个消费方。
 * 订阅是一次性的：触发即删除登记记录，避免同一商品反复打扰。
 */
function notifyArrivalReminders(product, before, after) {
  if (!(Number(before) <= 0 && Number(after) > 0)) return 0;
  const suffix = `:${product.id}`;
  const subs = (db.state.notifications || []).filter(
    (n) => String(n.bizNo || '').startsWith('ARRIVAL:') && String(n.bizNo || '').endsWith(suffix)
  );
  if (!subs.length) return 0;
  for (const s of subs) {
    const uid = Number(String(s.bizNo).split(':')[1]);
    if (!uid) continue;
    // bizNo 必须每次触发都不同：订阅本身已按「触发即注销」保证不重复，
    // 若沿用固定 bizNo，第二次到货会被 pushNotification 判重丢弃，用户再也收不到提醒。
    pushNotification(uid, 'STOCK', '你关注的商品已到货',
      `「${product.name}」已恢复供应（当前库存 ${product.stock}${product.unit || '件'}），可以下单了。`,
      `/product/${product.id}`, `ARRIVAL_FIRED:${uid}:${product.id}:${Date.now()}`);
    const i = db.state.notifications.indexOf(s);
    if (i >= 0) db.state.notifications.splice(i, 1);
  }
  return subs.length;
}

/**
 * 报损原因枚举：目录与判存函数已抽到 lib/loss-reasons.js（无依赖模块），
 * 这里只做再导出，保持 `D.LOSS_REASONS` / `D.normalizeLossReason` 的既有用法不变。
 * 抽出去是为了打断 store.js → demo-extras → domain → store 的循环 require。
 */
const LossReasons = require('./loss-reasons');
const LOSS_REASONS = LossReasons.LOSS_REASONS;
const normalizeLossReason = LossReasons.normalizeLossReason;

/**
 * 损耗结构聚合（纯函数）：把库存流水里的 DAMAGE/EXPIRE 按原因归类。
 * 未标注原因的归入 UNRECORDED（历史数据/系统自动报废），单列而不混进五类，
 * 否则"改哪一环"的结论会被脏数据带偏。
 *
 * @param {Array} logs 库存流水（含 bizType、changeQty、reasonCode、productId）
 * @param {Array} products 商品（用于按成本价折算货值）
 */
/**
 * 流水时间归一：运行态（pushStockLog）写的是 'YYYY-MM-DD HH:mm:ss'，
 * 而老种子把 createdAt 直接落成了毫秒数（data/seed.js 里 U.daysAgo(n) 有 26 处）。
 * 窗口比较是字符串比较，"1793362674008" < "2026-10-30 20:00:00" 恒成立，
 * 于是数字时间戳的流水会被当成「太旧」整条丢弃——线上损耗结构实测 totalQty=0 就是这个原因。
 */
function lossTime(v) {
  if (v === null || v === undefined || v === '') return '';
  const s = String(v);
  return /^\d{10,13}$/.test(s) ? U.fmt(Number(s)) : s;
}

function lossStructure(logs, products, days) {
  const costOf = new Map((products || []).map((p) => [p.id, Number(p.costPrice ?? p.price ?? 0)]));
  const buckets = {};
  for (const key of Object.keys(LOSS_REASONS)) {
    buckets[key] = { code: key, label: LOSS_REASONS[key].label, action: LOSS_REASONS[key].action, qty: 0, value: 0 };
  }
  buckets.UNRECORDED = { code: 'UNRECORDED', label: '未标注原因', action: '补录原因后才能定位该改哪一环', qty: 0, value: 0 };
  const byProduct = new Map();
  let totalQty = 0;
  let totalValue = 0;
  const window = days && days > 0 ? days : 30;
  const since = new Date(Date.now() - window * 86400e3);
  const sinceStr = U.fmt(since);
  for (const l of logs || []) {
    if (!['DAMAGE', 'EXPIRE'].includes(l.bizType)) continue;
    const at = lossTime(l.createdAt);
    if (at && at < sinceStr) continue;
    const qty = Math.abs(Number(l.changeQty) || 0);
    if (!qty) continue;
    const code = normalizeLossReason(l.reasonCode) ? normalizeLossReason(l.reasonCode) : 'UNRECORDED';
    const value = Math.round(qty * (costOf.get(l.productId) || 0) * 100) / 100;
    buckets[code].qty += qty;
    buckets[code].value = Math.round((buckets[code].value + value) * 100) / 100;
    totalQty += qty;
    totalValue = Math.round((totalValue + value) * 100) / 100;
    const row = byProduct.get(l.productId) || { productId: l.productId, qty: 0, value: 0 };
    row.qty += qty;
    row.value = Math.round((row.value + value) * 100) / 100;
    byProduct.set(l.productId, row);
  }
  const rows = Object.values(buckets)
    .filter((b) => b.qty > 0)
    .map((b) => ({ ...b, share: totalQty > 0 ? Math.round((b.qty / totalQty) * 1000) / 10 : 0 }));
  rows.sort((a, b) => b.qty - a.qty);
  const top = [...byProduct.values()].sort((a, b) => b.qty - a.qty).slice(0, 5)
    .map((r) => ({ ...r, productName: (products.find((p) => p.id === r.productId) || {}).name || `#${r.productId}` }));
  const dominant = rows[0] || null;
  return {
    windowDays: window,
    totalQty,
    totalValue,
    rows,
    topProducts: top,
    dominantCode: dominant ? dominant.code : null,
    dominantShare: dominant ? dominant.share : 0,
    action: dominant ? dominant.action : '窗口内没有报损记录'
  };
}

/** 近 N 天日均销量（基于 salesDaily） */
function avgDaily(productId, days = 14) {
  const from = U.fmtDate(U.daysAgo(days - 1));
  const rows = db.state.salesDaily.filter((r) => r.productId === productId && r.statDate >= from);
  if (!rows.length) return 0;
  return U.round2(rows.reduce((s, r) => s + r.qty, 0) / rows.length);
}

function daysToExpiry(p) {
  if (!p.expiryDate) return 999;
  const d = Math.ceil((new Date(p.expiryDate + 'T00:00:00+08:00').getTime() - U.startOfDayOffset()) / U.DAY);
  return Math.max(0, d);
}

/**
 * 商家资金账户（T26）：种子商家自带 fund，但「自助入驻」新建的 merchant 记录没有该字段，
 * 结算/提现/退款回扣直接读 m.fund.balance 会 TypeError，导致消费者确认收货到 500。
 * 统一经此取用：缺失即按零账户挂载回写，历史脏数据也自愈。
 */
function fundOf(m) {
  if (!m.fund) {
    m.fund = { balance: 0, frozenBalance: 0, totalSettled: 0, totalCommission: 0, totalWithdrawn: 0 };
  }
  return m.fund;
}

/* ---------------- 批次台账（数据源：state.purchases 的已入库单，FIFO 按到期日） ---------------- */

/** 单批次剩余量：入库量 − 已退货 − 已报损 */
function batchLeftOf(x) {
  return Math.max(0, U.toInt(x.quantity, 0) - U.toInt(x.returnedQty, 0) - U.toInt(x.writtenOffQty, 0));
}

/** 某商品全部在库批次剩余量合计 */
function batchRemainingOf(productId) {
  const pid = Number(productId);
  return (db.state.purchases || [])
    .filter((x) => x.productId === pid && x.status === 'STOCKED')
    .reduce((s, x) => s + batchLeftOf(x), 0);
}

/**
 * 可售量：无在库批次时回落到商品库存（老数据没有采购批次，不能因此判成不可售）；
 * 有批次时取「商品库存」与「批次合计」的较小值，避免批次已核销而商品库存还没扣。
 */
function sellableQtyOf(product) {
  if (!product) return 0;
  const stock = Math.max(0, U.toInt(product.stock, 0));
  const rows = (db.state.purchases || []).filter((x) => x.productId === product.id && x.status === 'STOCKED');
  if (!rows.length) return stock;
  return Math.min(stock, batchRemainingOf(product.id));
}

/**
 * 按到期日升序（FIFO / 临期优先，空到期日排最后）规划扣减。
 * 只做分配规划、不写库：调用方确认后续动作（下单/报损）再落账，避免 plan 与 commit 混在一起。
 * @returns {Array<{purchaseId:number,batchNo:string|null,qty:number,expiresAt:string|null}>|null} 不足返回 null
 */
function allocateSaleBatches(productId, qty) {
  let need = U.toInt(qty, 0);
  if (!(need > 0)) return [];
  const rows = (db.state.purchases || [])
    .filter((x) => x.productId === Number(productId) && x.status === 'STOCKED')
    .map((x) => ({ row: x, left: batchLeftOf(x), exp: x.expiresAt ? String(x.expiresAt).slice(0, 10) : null }))
    .filter((x) => x.left > 0)
    .sort((a, b) => {
      if (a.exp !== b.exp) {
        if (!a.exp) return 1;
        if (!b.exp) return -1;
        return a.exp < b.exp ? -1 : 1;
      }
      return a.row.id - b.row.id;
    });
  const out = [];
  for (const b of rows) {
    if (!(need > 0)) break;
    const take = Math.min(need, b.left);
    out.push({
      purchaseId: b.row.id, batchNo: b.row.batchNo || b.row.purchaseNo || null,
      qty: take, expiresAt: b.row.expiresAt || null
    });
    need -= take;
  }
  return need > 0 ? null : out;
}

module.exports = {
  STATUS_TEXT, OPS_STATUS_TEXT, ORDER_TYPE_TEXT, DELIVERY_TYPE_TEXT, DELIVERY_MODE_TEXT, REFUND_STATUS_TEXT,
  BIZ_TYPE_TEXT, NOTIFY_TYPE_TEXT,
  P, merchantName, catNameOf, effPrice, hasDiscount, memberLevel, paidActive, effectiveLevelId, checkMemberUpgrade, userVO, productVO, merchantProductVO, isNewMerchant,
  productDetailVO, cartItemVO, activePresaleOf, userCouponVO, availableCoupons, computePromotion,
  zoneFor, freightFor, coldChainBreach, coldChainIssue, assertStorable, COLD_ZONE_BOUNDS, orderVO, riderContact, platformRiderPhone, notifyVO, pushNotification, replaceNotification, pushStockLog,
  qualificationStatus, hasExpiredQualification, earliestQualExpiry, supplierVO,
  LOSS_REASONS, normalizeLossReason, lossStructure, lossTime,
  notifyArrivalReminders,
  avgDaily, daysToExpiry, fundOf, FREE_FREIGHT_THRESHOLD,
  batchLeftOf, batchRemainingOf, sellableQtyOf, allocateSaleBatches
};
