'use strict';
/**
 * 运营洞察类管理端接口（Mock 镜像）
 *
 * 覆盖新版前端新增、旧版 Mock（web-preview-legacy）没有实现的六个模块：
 *   1. 竞品快照       /api/admin/competitor/**
 *   2. 风控事件       /api/admin/risk-events[/stats]
 *   3. 价格变更记录   /api/admin/products[/:id/price-logs]
 *   4. 数据质量事件   /api/admin/data-quality/**
 *   5. 秒杀对账日报   /api/admin/seckill-reconcile/**
 *   6. 运力风险       /api/admin/delivery-capacity/**
 *
 * 数据口径：全部由当前内存状态（订单/商品/商家/骑手/秒杀）确定性推导，
 * 同一时刻重复请求结果一致；不新增持久化表，避免种子版本迁移。
 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const { biz } = require('../lib/core');

/*
 * 复核 / 明文审计 / 风险处置的进程内留痕。
 * 不新增持久化表（避免种子版本迁移），Mock 重启后回到初始态，
 * 与 Java 侧写入数据库的行为在「单次演示会话内」等价。
 */
const riskReviewOverrides = new Map(); // riskEventId -> {reviewed,reviewedBy,reviewedByName,reviewedAt,reviewConclusion}
const dataQualityHandled = new Map(); // eventId -> {status,handledByName,handledAt,handleRemark}
const privacyAuditLogs = []; // {id,scene,target,reason,operatorId,operatorName,createdAt}
const capacityDispositions = new Map(); // orderNo -> {action,at,remark,riderId,riderName}
const statusTextOf = {
  CREATED: '待支付', PAID: '待发货', SHIPPING: '配送中', DELIVERING: '配送中',
  RECEIVED: '已收货', CANCELLED: '已取消', REFUNDING: '退款中', REFUNDED: '已退款', CLOSED: '已关闭'
};

/* ---------------- 通用 ---------------- */

function hashOf(s) {
  let h = 2166136261;
  const str = String(s);
  for (let i = 0; i < str.length; i++) {
    h ^= str.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}

function rngOf(key) {
  return U.mulberry32(hashOf(key));
}

const dayKey = (ms) => U.fmtDate(ms).replace(/-/g, '');
const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();

/* 城内坐标抖动，保证门店坐标像真实采集而非同一个点 */
function jitter(base, rng, span) {
  return U.round2(base + (rng() - 0.5) * span);
}

/* ---------------- 1. 竞品快照 ---------------- */

const COMPETITORS = [
  { code: 'QIFRESH', name: '七鲜' },
  { code: 'DINGDONG', name: '叮咚买菜' },
  { code: 'PUPU', name: '朴朴超市' },
  { code: 'HEMA', name: '盒马' },
  { code: 'SAMS', name: '山姆' }
];

const CITIES = [
  { city: '成都', lat: 30.6000, lng: 104.0600, districts: ['武侯区', '锦江区', '高新区', '成华区'] },
  { city: '北京', lat: 39.9042, lng: 116.4074, districts: ['朝阳区', '海淀区', '丰台区'] },
  { city: '上海', lat: 31.2304, lng: 121.4737, districts: ['浦东新区', '徐汇区', '静安区'] }
];

const FORMATS = ['SUPERMARKET', 'LIFE'];

function buildBatches() {
  const day0 = U.startOfDayOffset(Date.now());
  const out = [];
  let id = 1;
  for (let d = 0; d <= 2; d++) {
    COMPETITORS.forEach((c, i) => {
      if (d === 2 && i > 1) return; // 更早的批次只留两家，够翻列表即可
      const batchKey = `${dayKey(day0 - d * U.DAY)}-${c.code}-01`;
      const rng = rngOf(batchKey);
      const capturedMs = day0 - d * U.DAY + (9 * 3600 + i * 47 * 60) * 1000;
      const storeCount = 12 + Math.floor(rng() * 10);
      const actualCount = storeCount * (9 + Math.floor(rng() * 5));
      const degraded = d === 0 && i === 1;
      const emptySuccessCount = degraded ? 3 : (rng() < 0.25 ? 1 : 0);
      const reportedTotal = actualCount + (degraded ? 7 : 0);
      const diff = reportedTotal - actualCount;
      out.push({
        id,
        batchKey,
        competitor: c.code,
        competitorName: c.name,
        source: 'API_PROBE',
        evidenceLevel: degraded ? 'L1' : 'L2',
        endpointCount: 6 + Math.floor(rng() * 10),
        capturedAt: U.fmt(capturedMs),
        capturedAtMs: capturedMs,
        storeCount,
        skuCount: actualCount,
        reportedTotal,
        actualCount,
        diff,
        successCount: actualCount,
        emptySuccessCount,
        status: degraded || diff !== 0 || emptySuccessCount > 0 ? 'DEGRADED' : 'OK',
        statusReason: degraded
          ? `城市×业态对账差额 ${diff}，空成功 ${emptySuccessCount} 次，不可作为对照基线`
          : (emptySuccessCount > 0 ? `空成功 ${emptySuccessCount} 次（已单独计数，未并入成功）` : '上报与实采一致'),
        note: d === 0 ? '首批实测数据（覆盖城市补齐）' : null
      });
      id += 1;
    });
  }
  return out.sort((a, b) => b.capturedAtMs - a.capturedAtMs);
}

function cityReconcileOf(batch) {
  const rows = [];
  CITIES.forEach((c, ci) => {
    let sumReported = 0;
    let sumActual = 0;
    FORMATS.forEach((f) => {
      const rng = rngOf(`${batch.batchKey}:${c.city}:${f}`);
      const actual = 3 + Math.floor(rng() * 6);
      const reported = actual + (batch.status === 'DEGRADED' && ci === 0 ? 7 : 0);
      sumReported += reported;
      sumActual += actual;
      rows.push({
        city: c.city,
        storeFormat: f,
        reportedTotal: reported,
        actualCount: actual
      });
    });
    rows.push({ city: c.city, storeFormat: 'ALL', reportedTotal: sumReported, actualCount: sumActual });
  });
  return rows;
}

const STORE_SUFFIX = ['生鲜店', '生活超市', '会员店', '前置仓'];

function storesOf(batch) {
  const rng = rngOf(`${batch.batchKey}:stores`);
  const list = [];
  const competitor = COMPETITORS.find((c) => c.code === batch.competitor);
  for (let i = 0; i < batch.storeCount; i++) {
    const c = CITIES[i % CITIES.length];
    const district = c.districts[i % c.districts.length];
    const format = FORMATS[i % FORMATS.length];
    const suffix = STORE_SUFFIX[Math.floor(rng() * STORE_SUFFIX.length)];
    list.push({
      id: batch.id * 10000 + i + 1,
      batchId: batch.id,
      competitor: batch.competitor,
      city: c.city,
      storeFormat: format,
      storeName: `${c.city}${district}${competitor ? competitor.name : ''}${suffix}`,
      address: `${c.city}${district}${['人民路', '科华北路', '天府大道', '中山路', '建国路'][i % 5]} ${100 + Math.floor(rng() * 800)} 号`,
      latitude: jitter(c.lat, rng, 0.16),
      longitude: jitter(c.lng, rng, 0.16),
      onlineStart: `${String(7 + (i % 3)).padStart(2, '0')}:00`,
      onlineEnd: `${String(20 + (i % 3)).padStart(2, '0')}:00`,
      capturedAt: batch.capturedAt
    });
  }
  return list;
}

const SKU_SAMPLES = [
  { name: '有机菠菜 300g', category: '蔬菜豆制品', spec: '300g/份' },
  { name: '丹东99草莓 2盒装', category: '时令水果', spec: '2盒/组' },
  { name: '散养土鸡蛋 30枚', category: '禽蛋', spec: '30枚/盒' },
  { name: '金枕榴莲 1个', category: '热带水果', spec: '约3-4斤' },
  { name: '厄瓜多尔冻白虾 2kg', category: '虾蟹贝类', spec: '40/50规格' },
  { name: '低温鲜牛奶 2提', category: '乳品烘焙', spec: '12盒×2' },
  { name: '内蒙古羔羊腿 2kg', category: '牛排羊肉', spec: '2kg/件' },
  { name: '烟台红富士苹果 5kg', category: '苹果梨', spec: '5kg/箱' },
  { name: '云南蓝莓 12盒', category: '浆果类', spec: '中大果' },
  { name: '清远鸡 1只', category: '禽类', spec: '约2.2斤' }
];

function skusOf(batch, stores) {
  const rng = rngOf(`${batch.batchKey}:skus`);
  const list = [];
  for (let i = 0; i < batch.skuCount; i++) {
    const s = SKU_SAMPLES[i % SKU_SAMPLES.length];
    const store = stores[i % stores.length] || null;
    const base = U.round2(6 + rng() * 120);
    list.push({
      id: batch.id * 100000 + i + 1,
      batchId: batch.id,
      competitor: batch.competitor,
      storeName: store ? store.storeName : null,
      city: store ? store.city : null,
      categoryName: s.category,
      skuName: s.name,
      specText: s.spec,
      price: base,
      originalPrice: U.round2(base * (1.05 + rng() * 0.35)),
      capturedAt: batch.capturedAt
    });
  }
  return list;
}

/* ---------------- 2. 风控事件 ---------------- */

const RISK_RULES = [
  { scene: 'SECKILL', ruleCode: 'SECKILL_RATE_LIMIT', decision: 'REJECT', evidence: '同设备 10 秒内 18 次下单请求' },
  { scene: 'SECKILL', ruleCode: 'SECKILL_STOCK_RACE', decision: 'PASS', evidence: '库存预占成功，请求落在正常并发区间' },
  { scene: 'SECKILL', ruleCode: 'SECKILL_MULTI_ACCOUNT', decision: 'REVIEW', evidence: '同一收货地址关联 3 个账号抢同场次' },
  { scene: 'COUPON_CLAIM', ruleCode: 'COUPON_MULTI_ACCOUNT', decision: 'REVIEW', evidence: '同 IP 段 5 个账号连领同模板券' },
  { scene: 'COUPON_CLAIM', ruleCode: 'COUPON_CLAIM_OK', decision: 'PASS', evidence: '单账号单模板首领，未触发频控' },
  { scene: 'LOGIN', ruleCode: 'LOGIN_FAILED_BURST', decision: 'REJECT', evidence: '10 分钟内连续 9 次密码错误' },
  { scene: 'LOGIN', ruleCode: 'LOGIN_DEVICE_CHANGE', decision: 'REVIEW', evidence: '新设备首次登录，需短信二次校验' },
  { scene: 'REGISTER', ruleCode: 'REGISTER_IP_CLUSTER', decision: 'PASS', evidence: '同 IP 注册 2 个账号，低于阈值' },
  { scene: 'REGISTER', ruleCode: 'REGISTER_SMS_ABUSE', decision: 'REJECT', evidence: '同一手机号 1 小时内请求验证码 12 次' }
];

function riskEvents() {
  const users = db.state.users.filter((u) => u.role === 'USER');
  const orders = db.state.orders;
  const now = Date.now();
  const out = [];
  for (let i = 0; i < 56; i++) {
    const r = RISK_RULES[i % RISK_RULES.length];
    const user = users.length ? users[i % users.length] : null;
    const order = orders.length ? orders[i % orders.length] : null;
    const subjectType = i % 5 === 0 ? 'DEVICE' : (i % 7 === 0 ? 'IP' : 'USER');
    const subjectId = subjectType === 'USER'
      ? (user ? `user#${user.id}` : 'user#--')
      : (subjectType === 'DEVICE'
        ? `dev-${String(hashOf('dev' + i) % 100000).padStart(5, '0')}`
        : `10.20.${i % 12}.${20 + (i % 200)}`);
    out.push({
      id: 9000 + i,
      createdAt: U.fmt(now - (i * 11.7 + 2) * 3600e3),
      scene: r.scene,
      subjectType,
      subjectId,
      ruleCode: r.ruleCode,
      decision: r.decision,
      evidence: order && subjectType === 'USER' ? `${r.evidence}（关联单 ${order.orderNo}）` : r.evidence,
      score: 40 + (hashOf(r.ruleCode + i) % 60)
    });
  }
  return out;
}

function filterRiskByDays(list, days) {
  const d = Math.max(1, Math.min(90, Number(days) || 7));
  const from = Date.now() - d * U.DAY;
  return list.filter((e) => parseTime(e.createdAt) >= from);
}

function groupCount(list, key) {
  const map = new Map();
  for (const it of list) map.set(it[key], (map.get(it[key]) || 0) + 1);
  return [...map.entries()].map(([k, count]) => ({ key: k, count })).sort((a, b) => b.count - a.count);
}

/* 事件行叠加人工复核结果（未复核时显式补 null/false，前端无需兜底判断） */
function withRiskReview(e) {
  return Object.assign({
    reviewed: false,
    reviewedBy: null,
    reviewedByName: null,
    reviewedAt: null,
    reviewConclusion: null
  }, e, riskReviewOverrides.get(e.id) || {});
}

/* 数据质量事件叠加处置结果 */
function withDataQualityHandled(e) {
  return Object.assign({}, e, dataQualityHandled.get(e.id) || {});
}

/* ---------------- 3. 价格变更记录 ---------------- */

function priceLogsOf(product, limit) {
  const n = Math.max(1, Math.min(200, Number(limit) || 50));
  const rng = rngOf(`price:${product.id}`);
  const rows = [];
  let cur = U.round2(product.price);
  let curOrig = U.round2(product.originalPrice || product.price);
  const now = Date.now();
  for (let i = 0; i < n; i++) {
    const prev = U.round2(cur * (1 + (0.02 + rng() * 0.12)));
    const prevOrig = U.round2(curOrig * (1 + (i % 4 === 0 ? 0.04 : 0)));
    const source = i % 3 === 0 ? 'ADMIN_PRICE_ADJUST' : (i % 3 === 1 ? 'MERCHANT_PRODUCT_EDIT' : 'PROMOTION_AUTO');
    const warning = i === 2
      ? { code: 'MARGIN_LOW', message: '改后毛利率低于 8%，需运营复核' }
      : (i === 5 ? { code: 'DISCOUNT_GT_50', message: '折扣力度超过 50%，已触发价格保护' } : null);
    rows.push({
      id: product.id * 1000 + i,
      productId: product.id,
      productName: product.name,
      createdAt: U.fmt(now - (i * 2.5 + 1) * U.DAY - (i % 6) * 3600e3),
      operatorId: i % 2 === 0 ? 2 : 3,
      operatorName: source === 'ADMIN_PRICE_ADJUST' ? '平台运营-小鲜' : (source === 'MERCHANT_PRODUCT_EDIT' ? '商家运营-王店长' : '系统'),
      oldPrice: prev,
      newPrice: cur,
      oldOriginalPrice: prevOrig,
      newOriginalPrice: curOrig,
      source,
      sourceLabel: source === 'ADMIN_PRICE_ADJUST' ? '平台改价' : (source === 'MERCHANT_PRODUCT_EDIT' ? '商家改价' : '活动自动调价'),
      refId: i % 3 === 0 ? String(20260000 + i) : null,
      warningCode: warning ? warning.code : null,
      warningMessage: warning ? warning.message : null
    });
    cur = prev;
    curOrig = prevOrig;
  }
  return rows;
}

/* ---------------- 4. 数据质量事件 ---------------- */

function dataQualityEvents() {
  const now = Date.now();
  const rows = [];
  let id = 7000;
  const push = (o) => rows.push(Object.assign({ id: id++ }, o));
  const today = U.fmtDate(now);

  for (const p of db.state.products) {
    if (!p.mainImage) {
      push({
        createdAt: U.fmt(now - 2 * 3600e3), eventDay: today,
        domain: 'PRODUCT', ruleCode: 'PRODUCT_IMAGE_MISSING', bizKey: `product#${p.id}`,
        detail: `商品「${p.name}」缺少主图，商详页会展示占位图`,
        severity: 'WARN', status: 'OPEN', handledByName: null, handledAt: null
      });
    }
    if (Number(p.price) <= 0) {
      push({
        createdAt: U.fmt(now - 5 * 3600e3), eventDay: today,
        domain: 'PRICE', ruleCode: 'PRODUCT_PRICE_INVALID', bizKey: `product#${p.id}`,
        detail: `商品「${p.name}」售价为 ${p.price}，低于 0 或为 0`,
        severity: 'BLOCK', status: 'OPEN', handledByName: null, handledAt: null
      });
    }
    if (p.status === 1 && Number(p.stock) <= 0) {
      push({
        createdAt: U.fmt(now - 7 * 3600e3), eventDay: today,
        domain: 'STOCK', ruleCode: 'PRODUCT_STOCK_EMPTY', bizKey: `product#${p.id}`,
        detail: `在售商品「${p.name}」库存为 0，用户可下单但无法履约`,
        severity: 'BLOCK', status: 'OPEN', handledByName: null, handledAt: null
      });
    }
  }
  for (const m of db.state.merchants) {
    if (m.latitude == null || m.longitude == null) {
      push({
        createdAt: U.fmt(now - 9 * 3600e3), eventDay: today,
        domain: 'STORE', ruleCode: 'STORE_GEO_MISSING', bizKey: `merchant#${m.id}`,
        detail: `门店「${m.shopName}」缺少经纬度，无法参与配送范围判定`,
        severity: 'BLOCK', status: 'OPEN', handledByName: null, handledAt: null
      });
    }
  }
  for (const b of buildBatches().filter((x) => x.status === 'DEGRADED')) {
    push({
      createdAt: U.fmt(now - 3 * 3600e3), eventDay: today,
      domain: 'COMPETITOR', ruleCode: 'COMPETITOR_BATCH_DEGRADED', bizKey: `batch#${b.batchKey}`,
      detail: `竞品批次 ${b.batchKey} 判定 DEGRADED：${b.statusReason}`,
      severity: 'WARN', status: 'OPEN', handledByName: null, handledAt: null
    });
  }

  const history = [
    ['STORE', 'STORE_ADDRESS_INCOMPLETE', 'WARN', 'HANDLED', 1, '门店地址缺少门牌号，已由商家补齐'],
    ['PRODUCT', 'PRODUCT_SPEC_PARSED', 'INFO', 'HANDLED', 2, '规格字段自动解析成功（5kg/箱）'],
    ['ORDER', 'ORDER_ADDRESS_ABNORMAL', 'BLOCK', 'HANDLED', 3, '收货地址含非法字符，已人工修正'],
    ['PRICE', 'PRICE_ROLLBACK_DETECTED', 'WARN', 'HANDLED', 4, '检测到改价被回滚，已确认属于正常撤回'],
    ['STOCK', 'STOCK_INVENTORY_MISMATCH', 'WARN', 'IGNORED', 5, '盘点差异 2 件，低于容差阈值，忽略'],
    ['DELIVERY', 'DELIVERY_ZONE_OVERLAP', 'INFO', 'HANDLED', 6, '两条配送区域重叠，已合并'],
    ['COMPETITOR', 'COMPETITOR_EMPTY_SUCCESS', 'WARN', 'OPEN', 1, '竞品接口空成功 3 次，需重采'],
    ['PRODUCT', 'PRODUCT_TITLE_TOO_LONG', 'INFO', 'HANDLED', 7, '标题超过 40 字，已截断'],
    ['ORDER', 'ORDER_PAY_AMOUNT_MISMATCH', 'BLOCK', 'HANDLED', 8, '实付与应付差额 0.01 元，已冲正'],
    ['STORE', 'STORE_BUSINESS_HOURS_INVALID', 'WARN', 'OPEN', 2, '营业时间 22:00-08:00 跨天未标注']
  ];
  history.forEach(([domain, ruleCode, severity, status, daysAgo, detail], i) => {
    push({
      createdAt: U.fmt(U.daysAgo(daysAgo) - i * 36 * 60e3),
      eventDay: U.fmtDate(U.daysAgo(daysAgo)),
      domain, ruleCode, bizKey: `${domain.toLowerCase()}#${100 + i}`, detail, severity, status,
      handledByName: status === 'OPEN' ? null : (status === 'IGNORED' ? '平台运营-小鲜' : '数据治理-阿数'),
      handledAt: status === 'OPEN' ? null : U.fmt(U.daysAgo(daysAgo) + 4 * 3600e3)
    });
  });
  // 竞品采集相关事件不进入管理端可见列表：前端 DOMAINS 已把 COMPETITOR 域从场景筛选/导航摘除，
  // 这里在数据源头一并过滤，避免「竞品接口空成功」「竞品批次 DEGRADED」等采集实现细节
  // 从「全部场景」默认列表与场景分布里泄漏到演示页面（采集代码与 comp_* 表本身保留）。
  return rows
    .filter((e) => e.domain !== 'COMPETITOR')
    .sort((a, b) => parseTime(b.createdAt) - parseTime(a.createdAt));
}

/* ---------------- 5. 秒杀对账 ---------------- */

function seckillRow(activity, dayOffset) {
  const dayStart = U.startOfDayOffset(Date.now() - dayOffset * U.DAY);
  const sold = db.state.seckillOrders.filter((o) => o.activityId === activity.id).length;
  const baseSold = Math.min(activity.seckillStock, (activity.soldCount || 0) + sold);
  const rng = rngOf(`reconcile:${activity.id}:${dayKey(dayStart)}`);
  const stockOutQty = dayOffset === 0 ? Math.floor(rng() * 3) : Math.floor(rng() * 2);
  const soldCount = dayOffset === 0
    ? baseSold
    : Math.min(activity.seckillStock, Math.floor(rng() * activity.seckillStock));
  const remainingStock = Math.max(activity.seckillStock - soldCount, 0);
  const quotaDiff = dayOffset === 0 ? 0 : ((activity.id + dayOffset) % 4 === 0 ? 1 : 0);
  const ledgerDiff = dayOffset === 0 ? 0 : ((activity.id + dayOffset) % 5 === 0 ? -1 : 0);
  const abs = Math.abs(quotaDiff) + Math.abs(ledgerDiff);
  const grade = abs === 0 ? 'OK' : (abs >= 2 ? 'BLOCK' : 'WARN');
  return {
    id: activity.id * 100 + dayOffset,
    eventDay: U.fmtDate(dayStart),
    createdAt: U.fmt(dayStart + 2 * 3600e3 + 10 * 60e3),
    activityId: activity.id,
    title: activity.title,
    status: parseTime(activity.endTime) < Date.now() ? 'ENDED' : 'ONGOING',
    initialStock: activity.seckillStock,
    soldCount,
    remainingStock,
    stockOutQty,
    quotaDiff,
    ledgerDiff,
    grade,
    detail: grade === 'OK'
      ? '额度账与流水账一致，无需处理'
      : `活动「${activity.title}」额度账差 ${quotaDiff}、流水账差 ${ledgerDiff}，需复核超卖与补账`
  };
}

function reconcileRows(days) {
  const rows = [];
  for (let d = 0; d < days; d++) {
    for (const a of db.state.seckills) rows.push(seckillRow(a, d));
  }
  return rows;
}

/* ---------------- 6. 运力风险 ---------------- */

const IN_FLIGHT = ['CREATED', 'PAID', 'SHIPPED'];

/**
 * 风险判定口径：
 *  - 只有承诺了半小时达且仍在途的订单才进入检查范围；
 *  - 商家主通道为平台运力（deliveryChannel=PLATFORM）时，镜像未接入第三方运力平台，
 *    可派运力按 0 计 → 该商家的半小时达在途单全部列为风险（这是镜像的真实状态，不是伪造数据）；
 *  - 订单未派骑手，且该商家可用骑手（负载 < maxLoad）为 0 → 无可派运力；
 *  - 已派骑手但该骑手负载超过 maxLoad → 运力超载；
 *  - 预计送达时间已过 → 承诺已破，同样列入风险。
 */
function capacityRiskRows(merchantId) {
  const now = Date.now();
  const load = new Map();
  for (const o of db.state.orders) {
    if (!IN_FLIGHT.includes(o.status) || o.riderId == null) continue;
    load.set(o.riderId, (load.get(o.riderId) || 0) + 1);
  }
  const rows = [];
  for (const o of db.state.orders) {
    if (!IN_FLIGHT.includes(o.status) || o.deliveryMode !== 'HALF_HOUR') continue;
    if (merchantId && o.merchantId !== Number(merchantId)) continue;
    const merchant = db.state.merchants.find((m) => m.id === o.merchantId) || null;
    const riders = db.state.riders.filter((r) => r.merchantId === o.merchantId);
    const platformChannel = !!merchant && merchant.deliveryChannel === 'PLATFORM';
    const free = platformChannel
      ? 0
      : riders.filter((r) => (load.get(r.id) || 0) < (r.maxLoad || 3)).length;
    const riderLoad = o.riderId == null ? 0 : (load.get(o.riderId) || 0);
    const rider = o.riderId == null ? null : riders.find((r) => r.id === o.riderId);
    const overdue = o.expectedArrivalTime ? parseTime(o.expectedArrivalTime) < now : false;
    let reason = null;
    if (platformChannel) reason = '平台运力未接入';
    else if (o.riderId == null && free === 0) reason = '无可派运力';
    else if (rider && riderLoad > (rider.maxLoad || 3)) reason = '运力超载';
    else if (overdue) reason = '承诺已超时';
    if (!reason) continue;
    // 已补派 / 已标记处理的单不再进入风险清单（与 Java 侧处置后移出清单一致）
    const disp = capacityDispositions.get(o.orderNo);
    if (disp && (disp.action === 'ASSIGNED' || disp.action === 'HANDLED')) continue;
    rows.push({
      id: o.id,
      orderId: o.id,
      orderNo: o.orderNo,
      merchantId: o.merchantId,
      merchantName: merchant ? merchant.shopName : null,
      merchantContactName: merchant ? merchant.contactName : null,
      merchantContactPhone: merchant ? merchant.contactPhone : null,
      merchantAuditStatus: merchant ? merchant.auditStatus : null,
      merchantStatusText: merchant && merchant.auditStatus === 'APPROVED' ? '已通过' : '待审核',
      merchantBusinessHours: merchant ? `${merchant.businessStart}-${merchant.businessEnd}` : null,
      status: o.status,
      statusText: statusTextOf[o.status] || o.status,
      deliveryMode: o.deliveryMode,
      deliveryModeText: o.deliveryMode === 'HALF_HOUR' ? '半小时达' : '标准达',
      expectedArrivalTime: o.expectedArrivalTime,
      promiseUnchanged: true,
      riderId: o.riderId,
      riderName: o.riderName,
      riderLoad,
      riderMaxLoad: rider ? (rider.maxLoad || 3) : null,
      onlineRiderCount: platformChannel ? 0 : riders.filter((r) => r.status !== 'OFFLINE').length,
      freeRiderCount: free,
      capacityRiskReason: reason,
      capacityRiskReasonLabel: reason,
      capacityRiskText: reason,
      capacityRiskAt: U.fmt(now - 12 * 60e3),
      capacityRiskContactedAt: disp && disp.action === 'CONTACTED' ? disp.at : null,
      capacityRiskContactedAction: disp && disp.action === 'CONTACTED' ? (disp.remark || '已联系商家') : null,
      disposition: disp ? disp.action : null,
      dispositionAt: disp ? disp.at : null,
      dispositionRemark: disp ? (disp.remark || null) : null,
      receiverName: U.maskName(o.receiverName),
      receiverPhone: U.maskPhone(o.receiverPhone),
      receiverAddress: U.maskAddress(o.receiverAddress),
      createdAt: o.createdAt
    });
  }
  return rows;
}

/* ---------------- 库存总览共享口径（管理端总览也复用） ---------------- */

/** 临期统一口径 D-3：到期日落在 [今天, 今天+3 天]；与 Java ExpiryWindow 一致 */
const NEAR_EXPIRY_DAYS = 3;
function dayStart(v) {
  if (!v) return null;
  const d = new Date(`${String(v).slice(0, 10)}T00:00:00`);
  return Number.isNaN(d.getTime()) ? null : d;
}
function isNearExpiry(expiresAt, today) {
  const d = dayStart(expiresAt);
  if (!d) return false;
  const limit = new Date(today.getTime() + NEAR_EXPIRY_DAYS * 86400000);
  return d >= today && d <= limit;
}

/** 把 mock 采购单还原成批次，并按商品库存做「先到期先占」分配，保证批次合计 = 商品库存 */
function mockBatchesOf(product, today) {
  const purchases = (db.state.purchases || [])
    .filter((x) => x.productId === product.id && x.status === 'STOCKED')
    .sort((a, b) => {
      const da = dayStart(a.expiresAt)
      const dbb = dayStart(b.expiresAt)
      return (da ? da.getTime() : 9e15) - (dbb ? dbb.getTime() : 9e15)
    })
  let left = Math.max(0, U.toInt(product.stock, 0))
  const rows = []
  purchases.forEach((x) => {
    const capacity = Math.max(0, U.toInt(x.quantity, 0) - U.toInt(x.returnedQty, 0) - U.toInt(x.writtenOffQty, 0))
    const available = Math.min(capacity, left)
    left -= available
    rows.push({
      id: x.id, batchNo: x.batchNo || x.purchaseNo, unitCost: x.unitPrice ?? null,
      stockedAt: x.stockedAt ?? x.createdAt, expiresAt: x.expiresAt ?? null,
      quantity: U.toInt(x.quantity, 0), availableQty: available,
      soldQty: Math.max(0, U.toInt(x.quantity, 0) - available),
      status: 1
    })
  })
  if (left > 0) {
    rows.push({
      id: `init-${product.id}`, batchNo: `期初批次-${product.id}`, unitCost: null,
      stockedAt: U.daysAgo(60), expiresAt: product.expiryDate ?? null,
      quantity: left, availableQty: left, soldQty: 0, status: 1
    })
  }
  return rows.map((b) => {
    const expired = b.expiresAt && dayStart(b.expiresAt) < today
    // 与 Java AdminInventoryServiceImpl#batchStatusText 同口径：日期先判，过期优先于报废
    const statusText = expired ? '已过期' : (b.status === 0 ? '已报废' : '可售')
    const d = dayStart(b.expiresAt)
    return Object.assign({}, b, {
      statusText,
      daysLeft: d ? Math.ceil((d.getTime() - today.getTime()) / 86400000) : null
    })
  })
}

/* ---------------- 注册路由 ---------------- */

module.exports = function register(app) {
  /* ===== 1. 竞品快照 ===== */
  app.get('/api/admin/competitor/batches', (ctx) => {
    ctx.requireRole('ADMIN');
    const competitor = String(ctx.q('competitor') || '').trim();
    let list = buildBatches();
    if (competitor) list = list.filter((b) => b.competitor === competitor);
    ctx.ok(list);
  });

  app.get('/api/admin/competitor/batches/:id', (ctx) => {
    ctx.requireRole('ADMIN');
    const batch = buildBatches().find((b) => b.id === Number(ctx.params.id));
    if (!batch) throw biz('竞品批次不存在');
    ctx.ok({ batch, cityReconcile: cityReconcileOf(batch) });
  });

  /* 幂等导入：数据由确定性生成器产出，重复调用返回同一批行，不重复写入 */
  app.post('/api/admin/competitor/batches/seed', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(buildBatches());
  });

  app.get('/api/admin/competitor/stores', (ctx) => {
    ctx.requireRole('ADMIN');
    const batches = buildBatches();
    const batchId = Number(ctx.q('batchId')) || (batches[0] ? batches[0].id : 0);
    const batch = batches.find((b) => b.id === batchId);
    if (!batch) return ctx.ok(U.page([], ctx.q('page', 1), ctx.q('size', 10)));
    let list = storesOf(batch);
    const keyword = String(ctx.q('keyword') || '').trim();
    const city = String(ctx.q('city') || '').trim();
    if (keyword) list = list.filter((s) => s.storeName.includes(keyword));
    if (city) list = list.filter((s) => s.city === city);
    ctx.ok(U.page(list, ctx.q('page', 1), ctx.q('size', 10)));
  });

  app.get('/api/admin/competitor/skus', (ctx) => {
    ctx.requireRole('ADMIN');
    const batches = buildBatches();
    const batchId = Number(ctx.q('batchId')) || (batches[0] ? batches[0].id : 0);
    const batch = batches.find((b) => b.id === batchId);
    if (!batch) return ctx.ok(U.page([], ctx.q('page', 1), ctx.q('size', 10)));
    let list = skusOf(batch, storesOf(batch));
    const keyword = String(ctx.q('keyword') || '').trim();
    const storeName = String(ctx.q('storeName') || '').trim();
    if (keyword) list = list.filter((s) => s.skuName.includes(keyword));
    if (storeName) list = list.filter((s) => (s.storeName || '').includes(storeName));
    ctx.ok(U.page(list, ctx.q('page', 1), ctx.q('size', 10)));
  });

  /* ===== 2. 风控事件 ===== */
  app.get('/api/admin/risk-events', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = filterRiskByDays(riskEvents(), ctx.q('days', 30)).map(withRiskReview);
    const scene = String(ctx.q('scene') || '').trim();
    const subjectType = String(ctx.q('subjectType') || '').trim();
    const subjectId = String(ctx.q('subjectId') || '').trim();
    const ruleCode = String(ctx.q('ruleCode') || '').trim();
    const decision = String(ctx.q('decision') || '').trim();
    if (scene) list = list.filter((e) => e.scene === scene);
    if (subjectType) list = list.filter((e) => e.subjectType === subjectType);
    if (subjectId) list = list.filter((e) => String(e.subjectId).includes(subjectId));
    if (ruleCode) list = list.filter((e) => e.ruleCode.includes(ruleCode));
    if (decision) list = list.filter((e) => e.decision === decision);
    list.sort((a, b) => parseTime(b.createdAt) - parseTime(a.createdAt));
    ctx.ok(U.page(list, ctx.q('page', 1), ctx.q('size', 20)));
  });

  app.get('/api/admin/risk-events/stats', (ctx) => {
    ctx.requireRole('ADMIN');
    const scene = String(ctx.q('scene') || '').trim();
    let list = filterRiskByDays(riskEvents(), ctx.q('days', 7)).map(withRiskReview);
    if (scene) list = list.filter((e) => e.scene === scene);
    const reviewEvents = list.filter((e) => e.decision === 'REVIEW');
    ctx.ok({
      total: list.length,
      passCount: list.filter((e) => e.decision === 'PASS').length,
      rejectCount: list.filter((e) => e.decision === 'REJECT').length,
      reviewCount: reviewEvents.length,
      pendingReviewCount: reviewEvents.filter((e) => !e.reviewed).length,
      reviewedCount: reviewEvents.filter((e) => e.reviewed).length,
      byScene: groupCount(list, 'scene'),
      byRule: groupCount(list, 'ruleCode'),
      byDecision: groupCount(list, 'decision')
    });
  });

  /* ===== 3. 价格变更记录 ===== */
  app.get('/api/admin/products', (ctx) => {
    ctx.requireRole('ADMIN');
    const keyword = String(ctx.q('keyword') || '').trim();
    const limit = Math.max(1, Math.min(100, Number(ctx.q('limit', 20)) || 20));
    let list = db.state.products.slice();
    if (keyword) list = list.filter((p) => p.name.includes(keyword));
    list.sort((a, b) => b.sales - a.sales || b.id - a.id);
    ctx.ok(list.slice(0, limit).map((p) => ({
      id: p.id, name: p.name, price: p.price, originalPrice: p.originalPrice,
      status: p.status, merchantId: p.merchantId, unit: p.unit, stock: p.stock
    })));
  });

  app.get('/api/admin/products/:id/price-logs', (ctx) => {
    ctx.requireRole('ADMIN');
    const product = db.state.products.find((p) => p.id === Number(ctx.params.id));
    if (!product) throw biz('商品不存在');
    ctx.ok(priceLogsOf(product, ctx.q('limit', 50)));
  });

  /* ===== 3.1 平台商品分页 / 上下架（管理端商品管理） ===== */

  function adminCategoryName(categoryId) {
    const c = db.state.categories.find((x) => x.id === categoryId);
    if (!c) return '';
    const parent = c.parentId ? db.state.categories.find((x) => x.id === c.parentId) : null;
    return parent ? `${parent.name} / ${c.name}` : c.name;
  }

  /** 与 Java 端一致：选父分类时包含其全部子分类 */
  function adminCategoryIds(categoryId) {
    return [categoryId, ...db.state.categories.filter((c) => c.parentId === categoryId).map((c) => c.id)];
  }

  /** 列表行：只给列表需要的字段，详情字段不在这里补 */
  function adminProductRow(p) {
    const merchant = db.state.merchants.find((m) => m.id === p.merchantId);
    return {
      id: p.id,
      name: p.name,
      subtitle: p.subtitle,
      mainImage: p.mainImage,
      price: p.price,
      originalPrice: p.originalPrice,
      stock: p.stock,
      unit: p.unit,
      sales: p.sales,
      categoryId: p.categoryId,
      categoryName: adminCategoryName(p.categoryId),
      merchantId: p.merchantId,
      merchantName: merchant ? merchant.shopName : '—',
      freshnessLevel: p.freshnessLevel,
      status: p.status,
      discountPrice: p.discountPrice || null
    };
  }

  app.get('/api/admin/products/page', (ctx) => {
    ctx.requireRole('ADMIN');
    const keyword = String(ctx.q('keyword') || '').trim();
    const merchantId = Number(ctx.q('merchantId') || 0);
    const categoryId = Number(ctx.q('categoryId') || 0);
    const statusRaw = String(ctx.q('status') === undefined ? '' : ctx.q('status')).trim();
    const sort = String(ctx.q('sort') || '').trim();
    let list = db.state.products.slice();
    if (keyword) {
      list = list.filter((p) => p.name.includes(keyword) || String(p.subtitle || '').includes(keyword));
    }
    if (merchantId) list = list.filter((p) => p.merchantId === merchantId);
    if (categoryId) {
      const ids = adminCategoryIds(categoryId);
      list = list.filter((p) => ids.includes(p.categoryId));
    }
    if (statusRaw !== '') list = list.filter((p) => Number(p.status) === Number(statusRaw));
    if (sort === 'sales') list.sort((a, b) => (b.sales || 0) - (a.sales || 0) || b.id - a.id);
    else if (sort === 'price_asc') list.sort((a, b) => (a.price || 0) - (b.price || 0) || a.id - b.id);
    else if (sort === 'price_desc') list.sort((a, b) => (b.price || 0) - (a.price || 0) || b.id - a.id);
    else if (sort === 'new') list.sort((a, b) => parseTime(b.createdAt) - parseTime(a.createdAt) || b.id - a.id);
    else list.sort((a, b) => b.id - a.id);
    ctx.ok(U.page(list.map(adminProductRow), ctx.q('page', 1), ctx.q('size', 20)));
  });

  app.put('/api/admin/products/:id/status', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const id = Number(ctx.params.id);
    const product = db.state.products.find((p) => p.id === id);
    if (!product) throw biz('商品不存在');
    const status = Number(ctx.body && ctx.body.status);
    if (status !== 0 && status !== 1) throw biz('status 仅支持 1（上架）/ 0（下架）');
    const beforeStatus = product.status;
    product.status = status;
    // 在途订单照常履约，不因下架拒单，只回传数量供前端提示
    const inTransitStatus = ['PAID', 'SHIPPING', 'DELIVERING'];
    const orderIds = new Set(db.state.orderItems.filter((i) => i.productId === id).map((i) => i.orderId));
    const inTransitOrders = db.state.orders.filter(
      (o) => orderIds.has(o.id) && inTransitStatus.includes(o.status)
    ).length;

    const st = db.state;
    st.opsAuditLogs = st.opsAuditLogs || [];
    st.opsAuditLogs.push({
      id: st.opsAuditLogs.length ? Math.max(...st.opsAuditLogs.map((l) => l.id)) + 1 : 1,
      scene: 'PRODUCT_STATUS_CHANGE',
      target: `product#${id}`,
      beforeValue: JSON.stringify({ status: beforeStatus }),
      afterValue: JSON.stringify({ status }),
      detail: product.name,
      payload: null,
      reason: status === 1 ? '平台上架商品' : '平台下架商品',
      operatorId: admin.id,
      operatorName: admin.nickname || admin.username || '平台管理员',
      createdAt: U.fmt(new Date())
    });
    db.save();
    ctx.ok({ id, status, inTransitOrders });
  });

  app.get('/api/admin/ops-audit-logs', (ctx) => {
    ctx.requireRole('ADMIN');
    const scene = String(ctx.q('scene') || '').trim();
    let list = (db.state.opsAuditLogs || []).slice().reverse();
    if (scene) list = list.filter((l) => l.scene === scene);
    ctx.ok(U.page(list, ctx.q('page', 1), ctx.q('size', 20)));
  });

  /* ===== 3.2 平台订单管理（管理端订单页） ===== */

  /** 与 Java 端同口径：管理端出口一律脱敏（姓名留首字 / 手机前三后四 / 地址到区县） */
  function maskOrderVO(vo) {
    return Object.assign({}, vo, {
      receiverName: U.maskName(vo.receiverName),
      receiverPhone: U.maskPhone(vo.receiverPhone),
      receiverAddress: U.maskAddress(vo.receiverAddress)
    });
  }

  /** 订单筛选：列表与导出共用同一套条件（status/orderNo/merchantId/时间范围） */
  function adminOrderFiltered(q) {
    const status = String(q('status') || '').trim();
    const orderNo = String(q('orderNo') || '').trim();
    const merchantId = Number(q('merchantId') || 0);
    const startTime = String(q('startTime') || '').trim();
    const endTime = String(q('endTime') || '').trim();
    let list = db.state.orders.slice();
    if (status) list = list.filter((o) => o.status === status);
    if (orderNo) list = list.filter((o) => o.orderNo === orderNo);
    if (merchantId) list = list.filter((o) => o.merchantId === merchantId);
    if (startTime) {
      const t = parseTime(startTime.length === 10 ? `${startTime} 00:00:00` : startTime);
      list = list.filter((o) => parseTime(o.createdAt) >= t);
    }
    if (endTime) {
      const t = parseTime(endTime.length === 10 ? `${endTime} 23:59:59` : endTime);
      list = list.filter((o) => parseTime(o.createdAt) <= t);
    }
    return list.sort((a, b) => parseTime(b.createdAt) - parseTime(a.createdAt) || b.id - a.id);
  }

  /** 列表/详情共用的行装配：脱敏 + 商品行优惠分摊（Mock 无逐行快照时按金额占比演示分摊） */
  function adminOrderVO(o) {
    const vo = D.orderVO(o);
    if (Array.isArray(vo.items) && vo.items.length) {
      const orderDiscount = Number(o.discountAmount || 0);
      const base = vo.items.reduce((s, it) => s + Number(it.subtotal || 0), 0);
      vo.items = vo.items.map((it) => Object.assign({}, it, {
        discountAmount: it.discountAmount != null
          ? it.discountAmount
          : (orderDiscount > 0 && base > 0
            ? U.round2(orderDiscount * Number(it.subtotal || 0) / base)
            : 0)
      }));
    }
    return maskOrderVO(vo);
  }

  app.get('/api/admin/orders', (ctx) => {
    ctx.requireRole('ADMIN');
    const list = adminOrderFiltered((k, d) => ctx.q(k, d));
    ctx.ok(U.page(list.map(adminOrderVO), ctx.q('page', 1), ctx.q('size', 10)));
  });

  app.get('/api/admin/orders/:orderNo', (ctx) => {
    ctx.requireRole('ADMIN');
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    const vo = adminOrderVO(o);
    vo.aftersaleTickets = db.state.aftersaleTickets
      .filter((t) => t.orderId === o.id)
      .sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1))
      .map((t) => ({
        id: t.id, ticketNo: t.ticketNo, type: t.type,
        typeText: { QUALITY: '商品变质', WEIGHT: '缺重少称', DAMAGE: '包装破损', WRONG: '发错商品', OTHER: '其他问题' }[t.type] || t.type,
        status: t.status,
        statusText: { PENDING: '待商家处理', REFUNDED: '已退款', CLOSED: '已关闭', REJECTED: '商家已拒绝' }[t.status] || t.status,
        quantity: t.quantity, productName: t.productName, applyAmount: t.applyAmount,
        refundDiff: t.refundDiff, specWeight: t.specWeight, actualWeight: t.actualWeight,
        reason: t.reason, handleRemark: t.handleRemark, createdAt: t.createdAt
      }));
    vo.aftersalePending = vo.aftersaleTickets.some((t) => t.status === 'PENDING');
    ctx.ok(vo);
  });

  app.post('/api/admin/orders/:orderNo/reveal-receiver', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const reason = String((ctx.body && ctx.body.reason) || '').trim();
    if (reason.length < 2) throw biz('请填写查看明文的业务原因（至少 2 个字）');
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    const st = db.state;
    st.opsAuditLogs = st.opsAuditLogs || [];
    const createdAt = U.fmt(new Date());
    st.opsAuditLogs.push({
      id: st.opsAuditLogs.length ? Math.max(...st.opsAuditLogs.map((l) => l.id)) + 1 : 1,
      scene: 'ADMIN_ORDER_RECEIVER_REVEAL',
      target: `order#${o.orderNo}`,
      // 审计只记字段名，不把明文落库
      beforeValue: null,
      afterValue: JSON.stringify({ fields: ['receiverName', 'receiverPhone', 'receiverAddress'] }),
      detail: o.orderNo,
      payload: null,
      reason: `[查看字段:收货人姓名,收货人电话,收货人地址] ${reason}`.slice(0, 200),
      operatorId: admin.id,
      operatorName: admin.nickname || admin.username || '平台管理员',
      createdAt
    });
    db.save();
    ctx.ok({
      orderNo: o.orderNo,
      receiverName: o.receiverName,
      receiverPhone: o.receiverPhone,
      receiverAddress: o.receiverAddress,
      revealedAt: createdAt
    });
  });

  /* ===== 3.3 平台库存总览（管理端） ===== */

  function adminInventoryRow(product, today) {
    const merchantName = D.merchantName(product.merchantId)
    const batches = mockBatchesOf(product, today)
    const threshold = U.toInt(product.alertThreshold, 0) > 0 ? U.toInt(product.alertThreshold, 0) : 10
    const stock = U.toInt(product.stock, 0)
    const sellable = batches.filter((b) => b.status === 1)
      .reduce((s, b) => s + U.toInt(b.availableQty, 0), 0)
    const near = batches.filter((b) => b.status === 1 && U.toInt(b.availableQty, 0) > 0
      && isNearExpiry(b.expiresAt, today)).length
    // 与 Java 同口径：最早到期日只取可售且有可用量的批次
    const earliest = batches.filter((b) => b.status === 1 && U.toInt(b.availableQty, 0) > 0)
      .map((b) => dayStart(b.expiresAt)).filter(Boolean)
      .sort((a, b) => a - b)[0]
    return {
      productId: product.id,
      productName: product.name,
      productImage: product.mainImage,
      merchantId: product.merchantId,
      merchantName,
      stock,
      sellableBatchQty: sellable,
      nearExpiryBatchCount: near,
      outOfStock: stock <= 0,
      lowStock: stock > 0 && stock <= threshold,
      alertThreshold: threshold,
      expiryDate: earliest ? U.fmtDate(earliest) : (product.expiryDate ?? null),
      status: product.status
    }
  }

  app.get('/api/admin/inventory', (ctx) => {
    ctx.requireRole('ADMIN');
    const today = dayStart(U.fmtDate(new Date()));
    const keyword = String(ctx.q('keyword') || '').trim();
    const merchantId = Number(ctx.q('merchantId') || 0);
    const lowOnly = String(ctx.q('lowOnly') || '') === 'true';
    let list = db.state.products.slice().sort((a, b) => b.id - a.id);
    if (keyword) list = list.filter((p) => String(p.name || '').includes(keyword));
    if (merchantId) list = list.filter((p) => p.merchantId === merchantId);
    if (lowOnly) {
      list = list.filter((p) => {
        const threshold = U.toInt(p.alertThreshold, 0) > 0 ? U.toInt(p.alertThreshold, 0) : 10;
        return U.toInt(p.stock, 0) <= threshold;
      });
    }
    const rows = list.map((p) => adminInventoryRow(p, today));
    ctx.ok(U.page(rows, ctx.q('page', 1), ctx.q('size', 10)));
  });

  app.get('/api/admin/inventory/:productId', (ctx) => {
    ctx.requireRole('ADMIN');
    const productId = Number(ctx.params.productId);
    const product = db.state.products.find((p) => p.id === productId);
    if (!product) throw biz('商品不存在');
    const today = dayStart(U.fmtDate(new Date()));
    // 流水时间倒序：种子数据里 createdAt 既有 'yyyy-MM-dd HH:mm:ss' 也有毫秒时间戳，
    // 直接比较字符串会把数字时间戳排到最后，必须统一成数值时间再排
    const tsOf = (v) => {
      if (typeof v === 'number') return v
      if (v instanceof Date) return v.getTime()
      const t = parseTime(v)
      return Number.isNaN(t) ? 0 : t
    }
    const rows = db.state.stockLogs
      .filter((l) => l.productId === productId)
      .slice()
      .sort((a, b) => (tsOf(b.createdAt) - tsOf(a.createdAt)) || (b.id - a.id))
    const BIZ_TEXT = {
      ORDER_RESERVE: '下单预占', ORDER_CANCEL: '取消回补', PURCHASE_IN: '采购入库',
      MANUAL: '后台调整', DAMAGE: '损耗出库', EXPIRE: '过期报废', REFUND_PARTIAL: '部分退款回补'
    };
    const logs = rows.map((l) => {
      const u = l.operatorId ? db.state.users.find((x) => x.id === l.operatorId) : null;
      return {
        id: l.id, batchId: l.batchId ?? null, changeQty: l.changeQty,
        beforeStock: l.beforeStock, afterStock: l.afterStock,
        bizType: l.bizType, bizTypeText: BIZ_TEXT[l.bizType] || l.bizType,
        bizNo: l.bizNo ?? null, remark: l.remark ?? null, reasonCode: l.reasonCode ?? null,
        operatorId: l.operatorId ?? null,
        operatorName: u ? (u.nickname || u.username) : '系统',
        createdAt: typeof l.createdAt === 'number' ? U.fmt(l.createdAt) : l.createdAt
      };
    });
    ctx.ok({
      product: adminInventoryRow(product, today),
      batches: mockBatchesOf(product, today),
      logs: U.page(logs, ctx.q('logPage', 1), ctx.q('logSize', 10))
    });
  });

  /* ===== 4. 数据质量事件 ===== */
  app.get('/api/admin/data-quality/events', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = dataQualityEvents().map(withDataQualityHandled);
    const domain = String(ctx.q('domain') || '').trim();
    const ruleCode = String(ctx.q('ruleCode') || '').trim();
    const severity = String(ctx.q('severity') || '').trim();
    const status = String(ctx.q('status') || '').trim();
    const keyword = String(ctx.q('keyword') || '').trim();
    if (domain) list = list.filter((e) => e.domain === domain);
    if (ruleCode) list = list.filter((e) => e.ruleCode.includes(ruleCode));
    if (severity) list = list.filter((e) => e.severity === severity);
    if (status) list = list.filter((e) => e.status === status);
    if (keyword) list = list.filter((e) => e.detail.includes(keyword) || e.bizKey.includes(keyword));
    ctx.ok(U.page(list, ctx.q('page', 1), ctx.q('size', 20)));
  });

  app.get('/api/admin/data-quality/stats', (ctx) => {
    ctx.requireRole('ADMIN');
    const list = dataQualityEvents().map(withDataQualityHandled);
    const domains = new Map();
    for (const e of list) {
      const d = domains.get(e.domain) || { domain: e.domain, total: 0, open: 0 };
      d.total += 1;
      if (e.status === 'OPEN') d.open += 1;
      domains.set(e.domain, d);
    }
    ctx.ok({
      total: list.length,
      open: list.filter((e) => e.status === 'OPEN').length,
      blockOpen: list.filter((e) => e.status === 'OPEN' && e.severity === 'BLOCK').length,
      warnOpen: list.filter((e) => e.status === 'OPEN' && e.severity === 'WARN').length,
      domains: [...domains.values()].sort((a, b) => b.total - a.total)
    });
  });

  /* ===== 5. 秒杀对账日报 ===== */
  app.get('/api/admin/seckill-reconcile/preview', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(reconcileRows(1));
  });

  app.get('/api/admin/seckill-reconcile/history', (ctx) => {
    ctx.requireRole('ADMIN');
    const days = Math.max(1, Math.min(90, Number(ctx.q('days', 7)) || 7));
    const activityId = Number(ctx.q('activityId')) || null;
    let rows = reconcileRows(days);
    if (activityId) rows = rows.filter((r) => r.activityId === activityId);
    ctx.ok(rows);
  });

  app.post('/api/admin/seckill-reconcile/run', (ctx) => {
    ctx.requireRole('ADMIN');
    const rows = reconcileRows(1);
    ctx.ok({
      scanned: db.state.seckills.length,
      created: rows.filter((r) => r.grade !== 'OK').length,
      ok: rows.filter((r) => r.grade === 'OK').length,
      block: rows.filter((r) => r.grade === 'BLOCK').length,
      warn: rows.filter((r) => r.grade === 'WARN').length,
      ranAt: U.fmt(Date.now()),
      message: '对账完成（同日同活动幂等）'
    });
  });

  /* ===== 6. 运力风险 ===== */
  app.get('/api/admin/delivery-capacity/risks', (ctx) => {
    ctx.requireRole('ADMIN');
    const rows = capacityRiskRows(ctx.q('merchantId'));
    ctx.ok(U.page(rows, ctx.q('page', 1), ctx.q('size', 10)));
  });

  app.post('/api/admin/delivery-capacity/refresh', (ctx) => {
    ctx.requireRole('ADMIN');
    const rows = capacityRiskRows(ctx.q('merchantId'));
    ctx.ok({
      flagged: rows.length,
      checkedAt: U.fmt(Date.now()),
      message: `已复核 ${rows.length} 单运力风险${rows.length ? '，请尽快人工调度' : '，当前运力充足'}`
    });
  });

  /* ===== 7. 风控复核（Java: POST /api/admin/risk-events/{id}/review） ===== */
  app.post('/api/admin/risk-events/:id/review', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const id = Number(ctx.params.id);
    const event = riskEvents().find((e) => e.id === id);
    if (!event) throw biz('风控事件不存在');
    if (event.decision !== 'REVIEW') throw biz('仅待复核（REVIEW）的风控事件可人工复核');
    const prev = riskReviewOverrides.get(id);
    if (prev && prev.reviewed) throw biz('该事件已复核，无需重复操作');
    const b = ctx.body || {};
    const conclusion = String(b.conclusion || '').trim();
    if (conclusion.length < 2) throw biz('请填写至少 2 个字的复核结论');
    if (conclusion.length > 200) throw biz('复核结论不能超过 200 字');
    const rec = {
      reviewed: true,
      reviewedBy: admin.id,
      reviewedByName: admin.nickname || admin.username || `管理员#${admin.id}`,
      reviewedAt: U.fmt(Date.now()),
      reviewConclusion: conclusion
    };
    riskReviewOverrides.set(id, rec);
    ctx.ok(withRiskReview(event));
  });

  /* ===== 8. 明文解析与审计（Java: /api/admin/privacy/**） ===== */
  app.post('/api/admin/privacy/unmask', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const b = ctx.body || {};
    const scene = String(b.scene || '').trim().toUpperCase();
    const reason = String(b.reason || '').trim();
    if (!['RISK_EVENT', 'ORDER'].includes(scene)) throw biz('不支持的明文查看场景');
    if (b.id == null || b.id === '') throw biz('明文查看缺少目标标识');
    if (reason.length < 2) throw biz('请填写查看原因（至少 2 个字）');
    if (reason.length > 100) throw biz('查看原因最多 100 字');
    const now = Date.now();
    const auditId = privacyAuditLogs.length + 1;
    let data;
    if (scene === 'RISK_EVENT') {
      const event = riskEvents().find((e) => e.id === Number(b.id));
      if (!event) throw biz('风控事件不存在');
      const uid = Number(String(event.subjectId || '').replace(/[^0-9]/g, '')) || 0;
      const user = db.state.users.find((u) => u.id === uid) || null;
      data = {
        subjectType: event.subjectType,
        subjectId: user ? (user.phone || user.username) : event.subjectId,
        userPhone: user ? user.phone : null,
        evidence: `${event.ruleCode} / ${event.evidence}`,
        operatorName: admin.nickname || admin.username,
        createdAt: U.fmt(now),
        auditId
      };
    } else {
      const o = db.state.orders.find((x) => x.orderNo === String(b.id));
      if (!o) throw biz('订单不存在');
      data = {
        orderNo: o.orderNo,
        receiverName: o.receiverName,
        receiverPhone: o.receiverPhone,
        receiverAddress: o.receiverAddress,
        operatorName: admin.nickname || admin.username,
        createdAt: U.fmt(now),
        auditId
      };
    }
    privacyAuditLogs.unshift({
      id: auditId,
      scene,
      target: `#${b.id}`,
      reason,
      operatorId: admin.id,
      operatorName: admin.nickname || admin.username,
      createdAt: U.fmt(now)
    });
    ctx.ok(data);
  });

  app.get('/api/admin/privacy/audit-logs', (ctx) => {
    ctx.requireRole('ADMIN');
    const scene = String(ctx.q('scene') || '').trim().toUpperCase();
    let list = privacyAuditLogs.slice();
    if (scene) list = list.filter((l) => l.scene === scene);
    ctx.ok(U.page(list, ctx.q('page', 1), ctx.q('size', 10)));
  });

  /* ===== 9. 价格预警汇总（Java: GET /api/admin/price-logs/warnings） ===== */
  app.get('/api/admin/price-logs/warnings', (ctx) => {
    ctx.requireRole('ADMIN');
    const counts = new Map();
    for (const p of db.state.products) {
      for (const row of priceLogsOf(p, 20)) {
        if (!row.warningCode) continue;
        const cur = counts.get(row.warningCode) || { code: row.warningCode, count: 0, message: row.warningMessage };
        cur.count += 1;
        counts.set(row.warningCode, cur);
      }
    }
    const byCode = [...counts.values()].sort((a, b) => b.count - a.count);
    ctx.ok({ total: byCode.reduce((s, x) => s + x.count, 0), byCode });
  });

  /* ===== 10. 数据质量处置/扫描（Java: /api/admin/data-quality/**） ===== */
  app.post('/api/admin/data-quality/events/:id/handle', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const id = Number(ctx.params.id);
    const event = dataQualityEvents().find((e) => e.id === id);
    if (!event) throw biz('数据质量事件不存在');
    const cur = withDataQualityHandled(event);
    if (cur.status !== 'OPEN') throw biz('该事件已处理，无需重复操作');
    const b = ctx.body || {};
    const status = String(b.status || 'HANDLED').trim().toUpperCase();
    if (!['HANDLED', 'IGNORED'].includes(status)) throw biz('处置状态仅支持 HANDLED / IGNORED');
    const rec = {
      status,
      handledByName: admin.nickname || admin.username,
      handledAt: U.fmt(Date.now()),
      handleRemark: String(b.remark || '').trim().slice(0, 200) || null
    };
    dataQualityHandled.set(id, rec);
    ctx.ok(withDataQualityHandled(event));
  });

  app.post('/api/admin/data-quality/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    const list = dataQualityEvents().map(withDataQualityHandled);
    const domains = {};
    for (const e of list) {
      const d = domains[e.domain] || (domains[e.domain] = { total: 0, open: 0 });
      d.total += 1;
      if (e.status === 'OPEN') d.open += 1;
    }
    ctx.ok({
      scannedAt: U.fmt(Date.now()),
      total: list.length,
      open: list.filter((e) => e.status === 'OPEN').length,
      domains,
      message: `本次扫描由确定性规则推导，共 ${list.length} 条事件，其中 ${list.filter((e) => e.status === 'OPEN').length} 条待处理`
    });
  });

  /* ===== 11. 运力调度（Java: /api/admin/delivery-capacity/**） ===== */
  app.get('/api/admin/delivery-capacity/riders', (ctx) => {
    ctx.requireRole('ADMIN');
    const merchantId = Number(ctx.q('merchantId'));
    if (!merchantId) throw biz('merchantId 不能为空');
    const merchant = db.state.merchants.find((m) => m.id === merchantId);
    if (!merchant) throw biz('商家不存在');
    const load = new Map();
    for (const o of db.state.orders) {
      if (!IN_FLIGHT.includes(o.status) || o.riderId == null) continue;
      load.set(o.riderId, (load.get(o.riderId) || 0) + 1);
    }
    const records = db.state.riders
      .filter((r) => r.merchantId === merchantId)
      .map((r) => {
        const cur = load.get(r.id) || 0;
        const online = r.status !== 'OFFLINE';
        const selectable = online && cur < (r.maxLoad || 3);
        return {
          id: r.id,
          name: r.name,
          phone: r.phone,
          load: cur,
          maxLoad: r.maxLoad || 3,
          online,
          selectable,
          statusText: !online ? '离线' : (cur >= (r.maxLoad || 3) ? '满载' : (cur > 0 ? '配送中' : '空闲'))
        };
      })
      .sort((a, b) => Number(b.selectable) - Number(a.selectable) || a.id - b.id);
    ctx.ok({ records, selectable: records.filter((r) => r.selectable).length });
  });

  app.post('/api/admin/delivery-capacity/risks/:orderNo/assign-rider', (ctx) => {
    ctx.requireRole('ADMIN');
    const orderNo = String(ctx.params.orderNo);
    const o = db.state.orders.find((x) => x.orderNo === orderNo);
    if (!o) throw biz('订单不存在');
    const disp = capacityDispositions.get(orderNo);
    if (disp && (disp.action === 'ASSIGNED' || disp.action === 'HANDLED')) throw biz('该单已处置，无需重复补派');
    if (!IN_FLIGHT.includes(o.status)) throw biz('订单当前状态不可补派骑手');
    const riderId = Number((ctx.body || {}).riderId);
    if (!riderId) throw biz('请选择要补派的骑手');
    const rider = db.state.riders.find((r) => r.id === riderId && r.merchantId === o.merchantId);
    if (!rider) throw biz('骑手不存在或不属于该商家');
    if (rider.status === 'OFFLINE') throw biz('骑手已离线，无法派单');
    let load = 0;
    for (const x of db.state.orders) {
      if (x.riderId === rider.id && IN_FLIGHT.includes(x.status)) load += 1;
    }
    const maxLoad = rider.maxLoad || 3;
    if (load >= maxLoad) throw biz(`骑手已满载（${load}/${maxLoad}），请选择其他骑手`);
    const overdue = o.expectedArrivalTime ? parseTime(o.expectedArrivalTime) < Date.now() : false;
    const force = String(ctx.q('force') || (ctx.body || {}).force || '') === 'true';
    if (overdue && !force) throw biz('该单承诺送达时间已超时，请先与用户协商确认后再补派（可带 force=true 继续）');
    o.riderId = rider.id;
    o.riderName = rider.name;
    db.save();
    const at = U.fmt(Date.now());
    capacityDispositions.set(orderNo, { action: 'ASSIGNED', at, remark: null, riderId: rider.id, riderName: rider.name });
    ctx.ok({
      orderNo,
      riderId: rider.id,
      riderName: rider.name,
      load: load + 1,
      maxLoad,
      assignedAt: at,
      message: `已补派 ${rider.name}（负载 ${load + 1}/${maxLoad}），承诺送达时间不变`
    });
  });

  app.post('/api/admin/delivery-capacity/risks/:orderNo/contact-merchant', (ctx) => {
    ctx.requireRole('ADMIN');
    const orderNo = String(ctx.params.orderNo);
    const o = db.state.orders.find((x) => x.orderNo === orderNo);
    if (!o) throw biz('订单不存在');
    const merchant = db.state.merchants.find((m) => m.id === o.merchantId) || null;
    if (!merchant) throw biz('商家不存在');
    const remark = String((ctx.body || {}).remark || '').trim().slice(0, 200);
    const at = U.fmt(Date.now());
    capacityDispositions.set(orderNo, { action: 'CONTACTED', at, remark: remark || '已联系商家', riderId: o.riderId, riderName: o.riderName });
    ctx.ok({
      orderNo,
      shopName: merchant.shopName,
      contactName: merchant.contactName,
      contactPhone: merchant.contactPhone,
      contactedAt: at,
      actionText: '已联系商家',
      message: `已向「${merchant.shopName}」发送站内通知`
    });
  });

  app.post('/api/admin/delivery-capacity/risks/:orderNo/handle', (ctx) => {
    ctx.requireRole('ADMIN');
    const orderNo = String(ctx.params.orderNo);
    const o = db.state.orders.find((x) => x.orderNo === orderNo);
    if (!o) throw biz('订单不存在');
    const disp = capacityDispositions.get(orderNo);
    if (disp && disp.action === 'HANDLED') throw biz('该单已标记处理，无需重复操作');
    const remark = String((ctx.body || {}).remark || '').trim().slice(0, 200);
    const at = U.fmt(Date.now());
    capacityDispositions.set(orderNo, { action: 'HANDLED', at, remark: remark || null, riderId: o.riderId, riderName: o.riderName });
    ctx.ok({
      orderNo,
      handledAt: at,
      remark: remark || null,
      message: remark ? `订单 ${orderNo} 已标记处理（备注：${remark}）` : `订单 ${orderNo} 已标记处理`
    });
  });
};

// 管理端总览的临期货值复用同一套批次还原与 D-3 判定，避免 Mock 内部两处口径分叉
module.exports.inventoryHelpers = { NEAR_EXPIRY_DAYS, dayStart, isNearExpiry, mockBatchesOf };
