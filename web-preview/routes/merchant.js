'use strict';
/** 商家中心：商品 / 订单 / 资金 / SLA / 库存 / 定价 / 活动 / 进销存 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const TS = require('../lib/traffic-source');
const { biz } = require('../lib/core');
const R = require('../lib/refund');
const RC = require('../lib/rider-capacity');
const AM = require('../lib/amap');
const FC = require('../lib/factors');
const { probe } = require('../lib/imgsize');
const { currentTerm, SEASON_LABEL } = require('../lib/solar-term');
const fs = require('fs');
const path = require('path');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const compact = (d = Date.now()) => U.fmt(d).replace(/[-:]/g, '').replace(' ', '');
const URGENCY_ORDER = { HIGH: 0, MEDIUM: 1, LOW: 2, NONE: 3 };

const CREDIT_CODE_RE = /^[0-9A-Z]{18}$/;
const QUAL_DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

/**
 * 商家端订单出口统一脱敏（对齐 Java MerchantConsoleServiceImpl / OrderServiceImpl 的商家订单口径）：
 * 姓名留首字、手机前三后四、地址只到区县。消费者本人看自己的订单走 domain.orderVO，不受此影响。
 */
function maskOrderVO(vo) {
  return Object.assign({}, vo, {
    receiverName: U.maskName(vo.receiverName),
    receiverPhone: U.maskPhone(vo.receiverPhone),
    receiverAddress: U.maskAddress(vo.receiverAddress)
  });
}

/**
 * 供应商资质字段统一校验与写入（与后端 SupplierServiceImpl.applyQualification 同口径）：
 * 信用代码 18 位数字/大写字母、到期日 YYYY-MM-DD，未填即置空（视为「待完善」）。
 */
function qualificationFields(body) {
  const trim = (v) => (v === undefined || v === null ? null : String(v).trim());
  const creditCode = trim(body.creditCode);
  if (creditCode && !CREDIT_CODE_RE.test(creditCode)) throw biz('统一社会信用代码应为 18 位数字或大写字母');
  const date = (v, label) => {
    const t = trim(v);
    if (t && !QUAL_DATE_RE.test(t)) throw biz(`${label}格式应为 YYYY-MM-DD`);
    return t;
  };
  return {
    creditCode,
    legalRepresentative: trim(body.legalRepresentative),
    bankName: trim(body.bankName),
    licenseNo: trim(body.licenseNo),
    foodLicenseNo: trim(body.foodLicenseNo),
    licenseExpiry: date(body.licenseExpiry, '营业执照到期日'),
    foodLicenseExpiry: date(body.foodLicenseExpiry, '食品经营许可证到期日')
  };
}

function merchantProducts(m) {
  return db.state.products.filter((p) => p.merchantId === m.id);
}

function merchantOrders(m) {
  return db.state.orders.filter((o) => o.merchantId === m.id);
}

/** 商品 14 天日均销量 */
function avgDailyOf(p, days = 14) {
  return D.avgDaily(p.id, days);
}

/** 加权移动平均基线（近 7 天权重递减，不含逐日外生因子） */
function wmaBase(series) {
  const W = [0.30, 0.22, 0.16, 0.12, 0.09, 0.06, 0.05];
  const tail = series.slice(-7);
  let base = 0;
  let wSum = 0;
  tail.forEach((v, i) => { base += v * W[i]; wSum += W[i]; });
  if (wSum === 0) return 0;
  return U.round2(base / wSum * (7 / Math.max(1, tail.length)));
}

/**
 * 加权移动平均预测（近 7 天权重递减 × 外生因子）
 * 因子与 Java 侧同口径：节令/周末为本地静态系数表，天气来自 wttr.in 实时源；
 * 天气源不可用时自动只用节令因子，并由响应的 weatherEnabled 如实上报（前端据此改文案）。
 */
function wmaForecast(series, horizon) {
  const base = wmaBase(series);
  const out = [];
  for (let i = 0; i < horizon; i++) {
    const dayMs = U.startOfDayOffset(U.daysAfter(i + 1));
    const ymd = U.fmtDate(dayMs);
    const holiday = FC.holidayFactor(ymd);
    const weekend = FC.weekendFactor(new Date(dayMs));
    const weather = FC.available() ? FC.weatherFactor(ymd) : 1;
    const factor = U.round2(Math.max(0.8, Math.min(1.6, holiday * weekend * weather)));
    const note = [FC.holidayNote(ymd), weekend > 1 ? '周末' : '', FC.available() ? FC.weatherNote(ymd) : '']
      .filter(Boolean).join('·');
    out.push({ value: U.round2(base * factor), factor, note });
  }
  return { base, points: out };
}

/**
 * 滚动原点回测（与后端 com.fresh.algorithm.ForecastBacktest 同口径）：
 * 回测窗口内每个目标日，用该日之前的历史重复训练，把命中该日的 1..horizon 步预测
 * 的绝对百分比误差取平均；实际销量为 0 的目标日 MAPE 无定义，输出 null（图表断点）。
 */
function forecastBacktest(series, dates, horizon, firstTarget) {
  const MIN_TRAIN = 2;
  const n = series.length;
  if (n < MIN_TRAIN + 1) return null;
  const start = Math.min(Math.max(firstTarget, MIN_TRAIN), n - 1);
  const days = n - start;
  if (days < 1) return null;

  const outDates = [];
  const mape = [];
  let apeSumAll = 0;
  let samples = 0;
  let maxOrigins = 0;
  for (let t = start; t < n; t++) {
    const from = Math.max(MIN_TRAIN - 1, t - horizon);
    const origins = t - from;
    maxOrigins = Math.max(maxOrigins, origins);
    outDates.push(dates[t]);
    if (!(series[t] > 0)) {
      mape.push(null);
      continue;
    }
    let apeSum = 0;
    for (let o = from; o <= t - 1; o++) {
      const pred = wmaBase(series.slice(0, o + 1));
      const ape = Math.abs(series[t] - pred) / series[t] * 100;
      apeSum += ape;
      apeSumAll += ape;
      samples++;
    }
    mape.push(U.round2(apeSum / origins));
  }
  if (samples === 0) return null;

  // 7 日滚动平均：窗口内全为 null 时保持 null，不把「无定义」画成 0 误差
  const ma = mape.map((_, i) => {
    let sum = 0;
    let count = 0;
    for (let j = Math.max(0, i - 6); j <= i; j++) {
      if (mape[j] != null) { sum += mape[j]; count++; }
    }
    return count > 0 ? U.round2(sum / count) : null;
  });
  return {
    dates: outDates, mape, mapeMovingAverage: ma,
    avgMape: U.round2(apeSumAll / samples),
    days, origins: maxOrigins, samples
  };
}

/** 动态定价规则（与后端 PricingRules 对齐） */
function pricingRate(p, avgDaily, avgAll) {
  const dte = D.daysToExpiry(p);
  const dts = avgDaily > 0 ? p.stock / avgDaily : 999;
  let rate = 1.0;
  const reasons = [];
  if (dte <= 2) { rate -= 0.35; reasons.push('临期2天内'); }
  else if (dte <= 4) { rate -= 0.25; reasons.push('临期4天内'); }
  else if (dte <= 7) { rate -= 0.15; reasons.push('临期7天内'); }
  if (dts >= 90) { rate -= 0.30; reasons.push('可售超90天'); }
  else if (dts >= 45) { rate -= 0.20; reasons.push('可售超45天'); }
  if (avgDaily > 0 && avgAll > 0 && avgDaily < avgAll / 2 && dts > 30) { rate -= 0.08; reasons.push('动销偏慢'); }
  if (dts < 7 && dte > 7) return { rate: 1.0, reasons: ['库存紧俏，维持原价'], dte, dts };
  rate = U.clamp(U.round2(rate), 0.50, 1.00);
  if (!reasons.length) reasons.push('定价合理');
  return { rate, reasons, dte, dts };
}

function urgencyOf(rate) {
  if (rate <= 0.65) return 'HIGH';
  if (rate <= 0.80) return 'MEDIUM';
  if (rate < 1.0) return 'LOW';
  return 'NONE';
}

/** 图片文件定位（内置商品图 / 上传图）：URL 形如 /products/xxx.jpg */
function resolveImage(imgPath) {
  if (!imgPath || !imgPath.startsWith('/')) return null;
  const rel = imgPath.replace(/^\/products\//, '');
  if (!rel || rel.includes('..')) return null;
  for (const base of [path.join(__dirname, '..', 'products'), path.join(__dirname, '..', 'uploads', 'products')]) {
    const full = path.join(base, rel);
    // 防御性校验：解析后必须仍落在允许目录内（防路径穿越）
    if (full.startsWith(base) && fs.existsSync(full)) return full;
  }
  return null;
}

// 商品图片地址白名单：仅允许 /products/<安全文件名>，杜绝 ../ 穿越
const IMG_RE = /^\/products\/[A-Za-z0-9._-]+\.(svg|jpg|jpeg|png|webp|gif)$/i;
function validateImageField(img, fieldName) {
  if (img === undefined || img === null || img === '') return;
  if (typeof img !== 'string' || !IMG_RE.test(img)) {
    throw biz(`${fieldName} 地址非法（仅支持 /products/ 下的图片）`);
  }
}

// 质检报告地址白名单：图片 + PDF（与 /api/upload/report 可上传格式对齐）
const REPORT_RE = /^\/products\/[A-Za-z0-9._-]+\.(svg|jpg|jpeg|png|webp|gif|pdf)$/i;
function validateReportField(url, fieldName) {
  if (url === undefined || url === null || url === '') return;
  if (typeof url !== 'string' || !REPORT_RE.test(url)) {
    throw biz(`${fieldName} 地址非法（仅支持 /products/ 下的图片或 PDF）`);
  }
}

module.exports = function register(app) {
  // 天气因子：启动即异步拉一次，失败自动降级（预测页文案随之变为「未接入」）
  FC.start();
  /* ================= 商品管理 ================= */
  app.get('/api/merchant/products', (ctx) => {
    const m = ctx.requireMerchant();
    let list = merchantProducts(m);
    const keyword = ctx.q('keyword');
    if (keyword) {
      list = list.filter((p) => p.name.includes(keyword) || (p.subtitle || '').includes(keyword));
    }
    if (ctx.q('status') !== undefined && ctx.q('status') !== '') {
      list = list.filter((p) => p.status === U.toInt(ctx.q('status'), 1));
    }
    list = [...list].sort((a, b) => b.createdAt - a.createdAt);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map(D.merchantProductVO);
    ctx.ok(page);
  });

  app.post('/api/merchant/products', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body;
    if (!b.name) throw biz('请填写商品名称');
    if (!b.categoryId) throw biz('请选择商品分类');
    if (!(Number(b.price) > 0)) throw biz('请填写有效的商品售价');
    if (b.originalPrice != null && !(Number(b.originalPrice) > 0)) throw biz('商品原价必须大于 0');
    if (b.stock === undefined || b.stock === null || Number(b.stock) < 0) throw biz('请填写有效的库存数量');
    // 标重是缺重补差的计算基准：静默丢弃会让 WEIGHT 工单退化成按整件退款（红队 T13）
    if (U.isFractionalNumber(b.specWeight)) throw biz('标重必须为整数（克）');
    if (b.specWeight !== undefined && b.specWeight !== null && !(U.toInt(b.specWeight, -1) >= 1)) throw biz('标重必须大于 0（克）');
    if (b.weightTolerance !== undefined && b.weightTolerance !== null && !(Number(b.weightTolerance) >= 0)) throw biz('允许偏差率不能为负');
    if (b.servingTag !== undefined && b.servingTag !== null && !['SMALL', 'FAMILY'].includes(b.servingTag)) throw biz('份量标签只能是 SMALL / FAMILY');
    const id = db.nextId('products');
    const now = Date.now();
    const p = {
      id, merchantId: m.id, categoryId: Number(b.categoryId), name: b.name,
      subtitle: b.subtitle || null,
      mainImage: (() => { validateImageField(b.mainImage, '商品主图'); return b.mainImage || '/products/placeholder.svg'; })(),
      images: (() => { validateImageField(b.images, '商品图集'); return b.images || b.mainImage || null; })(),
      qualityReportUrl: (() => { validateReportField(b.qualityReportUrl, '质检报告'); return b.qualityReportUrl || null; })(),
      qualityReportName: b.qualityReportName || null, price: Number(b.price),
      originalPrice: b.originalPrice != null ? Number(b.originalPrice) : null,
      stock: 0, alertThreshold: U.toInt(b.alertThreshold, 10),
      specWeight: b.specWeight != null ? U.toInt(b.specWeight, 0) : null,
      weightTolerance: b.weightTolerance != null ? Number(b.weightTolerance) : null,
      servingTag: b.servingTag || null,
      unit: b.unit || null, originPlace: b.originPlace || null,
      shelfLifeDays: U.toInt(b.shelfLifeDays, 0), productionDate: b.productionDate || null,
      expiryDate: b.expiryDate || null, freshnessLevel: b.freshnessLevel || 'FRESH',
      coldChainRequired: U.toBool(b.coldChainRequired) ? 1 : 0,
      tempZone: b.tempZone || (b.freshnessLevel === 'FROZEN' ? 'FROZEN' : b.freshnessLevel === 'COLD' ? 'COLD' : 'NORMAL'),
      sales: 0, status: 0, description: b.description || null,
      dynamicRate: null, dynamicPrice: null, dynamicExpireAt: null,
      createdAt: now, updatedAt: now
    };
    db.state.products.push(p);
    const initialStock = U.toInt(b.stock, 0);
    if (initialStock > 0) {
      D.pushStockLog(p, initialStock, 'MANUAL', 'SEED', '新建商品初始库存', ctx.user.id);
    }
    db.save();
    ctx.ok(D.merchantProductVO(p));
  });

  app.put('/api/merchant/products/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const p = D.P(ctx.params.id);
    if (!p || p.merchantId !== m.id) throw biz('无权操作该商品');
    const b = ctx.body;
    // 价格/库存合法性：负数或 0 价会污染统计、排序与结算数据
    if (b.price !== undefined && b.price !== null && !(Number(b.price) > 0)) throw biz('商品售价必须大于 0');
    if (b.originalPrice !== undefined && b.originalPrice !== null && !(Number(b.originalPrice) > 0)) throw biz('商品原价必须大于 0');
    if (b.stock !== undefined && b.stock !== null && !(Number(b.stock) >= 0)) throw biz('库存不能为负数');
    if (b.alertThreshold !== undefined && b.alertThreshold !== null && !(Number(b.alertThreshold) >= 0)) throw biz('库存预警阈值不能为负数');
    // 与新建同口径：标重/偏差率/份量标签原先被编辑接口整体丢弃，商家改标重后缺重补差基准失真（T13）
    if (U.isFractionalNumber(b.specWeight)) throw biz('标重必须为整数（克）');
    if (b.specWeight !== undefined && b.specWeight !== null && !(U.toInt(b.specWeight, -1) >= 1)) throw biz('标重必须大于 0（克）');
    if (b.weightTolerance !== undefined && b.weightTolerance !== null && !(Number(b.weightTolerance) >= 0)) throw biz('允许偏差率不能为负');
    if (b.servingTag !== undefined && b.servingTag !== null && !['SMALL', 'FAMILY'].includes(b.servingTag)) throw biz('份量标签只能是 SMALL / FAMILY');
    const before = p.stock;
    const priceBefore = p.price;
    // 图片字段须先过白名单校验，防止路径穿越
    validateImageField(b.mainImage, '商品主图');
    validateImageField(b.images, '商品图集');
    validateReportField(b.qualityReportUrl, '质检报告');
    const fields = ['name', 'subtitle', 'mainImage', 'images', 'categoryId', 'price', 'originalPrice',
      'alertThreshold', 'unit', 'originPlace', 'shelfLifeDays', 'productionDate', 'expiryDate',
      'freshnessLevel', 'tempZone', 'description', 'qualityReportUrl', 'qualityReportName',
      'specWeight', 'weightTolerance', 'servingTag'];
    for (const f of fields) {
      if (b[f] !== undefined && b[f] !== null) {
        p[f] = ['price', 'originalPrice', 'weightTolerance'].includes(f) ? Number(b[f])
          : ['stock', 'alertThreshold', 'shelfLifeDays', 'categoryId', 'specWeight'].includes(f) ? U.toInt(b[f], p[f])
          : b[f];
      }
    }
    if (b.coldChainRequired !== undefined) p.coldChainRequired = U.toBool(b.coldChainRequired) ? 1 : 0;
    // 库存单独处理：pushStockLog 为增量语义，须传差值而非绝对值，避免二次叠加
    if (b.stock !== undefined && b.stock !== null) {
      const target = U.toInt(b.stock, before);
      if (target < 0) throw biz('库存数量不能为负数');
      if (target !== before) {
        D.pushStockLog(p, target - before, 'MANUAL', null, `后台调整库存（${before} → ${target}）`, ctx.user.id);
      }
    }
    p.updatedAt = Date.now();
    // 改价即失效折扣（T29-A，与 Java MerchantConsoleServiceImpl#updateProduct 同口径）：
    // 折扣价是建折扣那一刻按当时售价冻结的快照，读取处无条件覆盖现价；不失效就会出现
    // 「售价 ¥30 却按折扣快照 ¥55.93 成交」——成交价高于店里标价。
    if (priceBefore !== p.price) {
      p.discountPrice = null;
      p.discountRate = null;
      p.discountExpireAt = null;
      p.dynamicRate = null;
      p.dynamicPrice = null;
      p.dynamicExpireAt = null;
    }
    db.save();
    ctx.ok(D.merchantProductVO(p));
  });

  app.put('/api/merchant/products/:id/status', (ctx) => {
    const m = ctx.requireMerchant();
    const p = D.P(ctx.params.id);
    if (!p || p.merchantId !== m.id) throw biz('无权操作该商品');
    const status = U.toInt(ctx.q('status'), -1);
    if (status !== 1 && status !== 0) throw biz('status 仅支持 1（上架）/ 0（下架）');
    p.status = status;
    p.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  /* ---------- P0-1 零库存现采现发：履约模式 ---------- */
  app.put('/api/merchant/products/:id/fulfillment-mode', (ctx) => {
    const m = ctx.requireMerchant();
    const p = D.P(ctx.params.id);
    if (!p || p.merchantId !== m.id) throw biz('无权操作该商品');
    const mode = ctx.q('mode');
    // 显式校验：非法值拒绝而非静默兜底（准入一致性口径）
    if (mode !== 'HOLD' && mode !== 'DROPSHIP') throw biz('无效的履约模式，仅支持 HOLD（平台持库）或 DROPSHIP（产地直发）');
    p.fulfillmentMode = mode;
    p.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  app.get('/api/merchant/fulfillment/dropship-orders', (ctx) => {
    const m = ctx.requireMerchant();
    const orders = db.state.orders
      .filter((o) => o.merchantId === m.id && o.fulfillmentMode === 'DROPSHIP')
      .sort((a, b) => b.id - a.id)
      .slice(0, 50)
      .map((o) => ({
        id: o.id, orderNo: o.orderNo, status: o.status,
        payAmount: o.payAmount, totalAmount: o.totalAmount,
        receiverName: U.maskName(o.receiverName), receiverPhone: U.maskPhone(o.receiverPhone),
        payTime: o.payTime, shipTime: o.shipTime, createdAt: o.createdAt,
        dispatches: db.state.purchases
          .filter((po) => po.merchantId === m.id && (po.remark || '').includes(o.orderNo))
          .map((po) => ({ purchaseNo: po.purchaseNo, productId: po.productId, quantity: po.quantity, supplier: po.supplier, status: po.status }))
      }));
    ctx.ok(orders);
  });

  app.delete('/api/merchant/products/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const p = D.P(ctx.params.id);
    if (!p || p.merchantId !== m.id) throw biz('无权操作该商品');
    db.state.products = db.state.products.filter((x) => x.id !== p.id);
    db.state.cartItems = db.state.cartItems.filter((c) => c.productId !== p.id);
    db.save();
    ctx.ok(null);
  });

  /* ================= 订单管理 ================= */
  app.get('/api/merchant/orders', (ctx) => {
    const m = ctx.requireMerchant();
    let list = merchantOrders(m);
    if (ctx.q('status')) list = list.filter((o) => o.status === ctx.q('status'));
    list = [...list].sort((a, b) => b.id - a.id);
    // 通知定位：按订单号精确过滤（前端用「存在性确认 + 分页扫描」跳到所在页并高亮）
    if (ctx.q('orderNo')) list = list.filter((o) => o.orderNo === ctx.q('orderNo'));
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((o) => {
      const vo = D.orderVO(o);
      vo.aftersalePending = db.state.aftersaleTickets.some((t) => t.orderId === o.id && t.status === 'PENDING');
      // 与 Java OrderServiceImpl 的订单 VO 同口径：已支付冷链单存在超温时给出暂缓发货依据
      if (o.status === 'PAID' && o.deliveryType === 'COLD_CHAIN') {
        const issue = D.coldChainIssue((o.items || []).map((it) => it.productId));
        if (issue) { vo.coldBlocked = true; vo.coldHold = issue; }
      }
      return maskOrderVO(vo);
    });
    ctx.ok(page);
  });

  app.get('/api/merchant/orders/:orderNo', (ctx) => {
    const m = ctx.requireMerchant();
    const o = merchantOrders(m).find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    const vo = D.orderVO(o);
    vo.aftersalePending = db.state.aftersaleTickets.some((t) => t.orderId === o.id && t.status === 'PENDING');
    // 与 Java 同口径：详情同样返回 coldBlocked/coldHold（列表与详情共用一个判定）
    if (o.status === 'PAID' && o.deliveryType === 'COLD_CHAIN') {
      const issue = D.coldChainIssue((o.items || []).map((it) => it.productId));
      if (issue) { vo.coldBlocked = true; vo.coldHold = issue; }
    }
    // 售后工单（最新在前）：与订单级整单退款字段分开呈现，避免误读旧退款原因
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
    ctx.ok(maskOrderVO(vo));
  });

  /** 重新派单（自有运力）：下单瞬间调度未命中（满载/离线/超半径）时，商家手动重跑调度引擎。
   *  与真实后端 OrderServiceImpl.redispatch 同语义：仅 SELF 单、未挂骑手、待支付/待发货可重派；
   *  平台运力单由平台自动推进，不提供重派。 */
  app.post('/api/merchant/orders/:orderNo/redispatch', (ctx) => {
    const m = ctx.requireMerchant();
    const o = merchantOrders(m).find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (o.deliveryChannel === 'PLATFORM') throw biz('平台运力订单由平台自动推进，无需重新派单');
    if (o.riderId || o.riderName) throw biz('该订单已挂骑手，无需重新派单');
    if (o.status !== 'CREATED' && o.status !== 'PAID') throw biz('仅待支付/待发货订单可重新派单');
    const addr = db.state.addresses.find((a) => a.id === o.addressId);
    const rider = RC.attach(o, addr ? addr.latitude : null, addr ? addr.longitude : null, {
      merchantId: o.merchantId,
      etaMinutes: RC.resolveEta(o, addr || {}),
      promiseMinutes: o.deliveryMode === 'HALF_HOUR' ? 30 : 0
    });
    if (!rider) throw biz('仍未匹配到可用骑手：自有运力满载/离线/超出服务半径，请稍后重试');
    o.updatedAt = U.fmt(Date.now());
    db.state.traces.push({
      id: db.nextId('traces'), orderId: o.id, node: '骑手已接单',
      description: `商家重新派单成功，骑手 ${o.riderName} 已接单`,
      location: null, coldTemp: null, traceTime: U.fmt(Date.now())
    });
    db.save();
    const vo = D.orderVO(o);
    vo.aftersalePending = db.state.aftersaleTickets.some((t) => t.orderId === o.id && t.status === 'PENDING');
    ctx.ok(maskOrderVO(vo));
  });

  /** 商家处理售后工单：同意退款 / 拒绝（仅 PENDING 可处理，与 48h 超时自动同意互为补充） */
  app.post('/api/merchant/aftersale/:ticketNo/handle', (ctx) => {
    const m = ctx.requireMerchant();
    const t = db.state.aftersaleTickets.find((x) => x.ticketNo === ctx.params.ticketNo);
    if (!t) throw biz('售后工单不存在');
    const order = db.state.orders.find((o) => o.id === t.orderId);
    if (!order || order.merchantId !== m.id) throw biz('无权处理该工单');
    if (t.status !== 'PENDING') throw biz('该工单已处理完成，请勿重复操作');
    const { action, remark } = ctx.body || {};
    const now = U.fmt(Date.now());
    if (action === 'APPROVE') {
      // 审核时二次封顶：申请后订单可能又退过款，实赔额不得超过剩余可赔额度（T5.5）
      const remaining = R.remainingRefundable(order);
      const amount = U.round2(Math.min(Number(t.applyAmount) || 0, remaining));
      if (amount <= 0) throw biz('该订单累计退款/补偿已达实付金额，无法继续赔付');
      t.status = 'REFUNDED';
      t.refundNo = R.compensate(order, amount, `售后工单 ${t.ticketNo} 商家同意退款`, { notify: false });
      t.refundDiff = amount;
      t.handledAt = now;
      t.handleRemark = remark ? `商家同意退款：${remark}` : '商家同意退款，已原路退回';
      db.state.notifications.push({
        id: db.nextId('notifications'), userId: order.userId, type: 'AFTER_SALE',
        title: '商家已同意你的售后申请',
        content: `工单 ${t.ticketNo} 商家已同意退款 ¥${amount.toFixed(2)} 原路退回${remark ? `，备注：${remark}` : ''}。`,
        readFlag: 0, link: `/order/${order.orderNo}`, bizNo: `AFTER_SALE_MERCHANT:${t.ticketNo}`, createdAt: now
      });
    } else if (action === 'REJECT') {
      t.status = 'REJECTED';
      t.handledAt = now;
      t.handleRemark = remark ? `商家拒绝：${remark}` : '商家拒绝了该售后申请';
      db.state.notifications.push({
        id: db.nextId('notifications'), userId: order.userId, type: 'AFTER_SALE',
        title: '售后工单处理结果：商家已拒绝',
        content: `工单 ${t.ticketNo} 商家已拒绝${remark ? `，原因：${remark}` : ''}。如需继续协商可联系平台客服，或直接申请平台介入。`,
        readFlag: 0, link: `/order/${order.orderNo}?escalate=1`, bizNo: `AFTER_SALE_MERCHANT:${t.ticketNo}`, createdAt: now
      });
    } else {
      throw biz('无效的处理动作');
    }
    db.save();
    ctx.ok({ id: t.id, ticketNo: t.ticketNo, status: t.status });
  });

  /** 商家主动取消（缺货关单） */
  app.post('/api/merchant/orders/:orderNo/cancel', (ctx) => {
    const m = ctx.requireMerchant();
    const o = merchantOrders(m).find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    const reason = ctx.body.reason || '商家取消订单';
    const now = U.fmt(Date.now());
    if (o.status === 'CREATED') {
      R.restoreAssets(o);
      o.status = 'CANCELLED';
      o.cancelReason = reason;
      o.updatedAt = now;
      RC.release(o.riderId);
      for (const pay of db.state.payments) if (pay.orderId === o.id && pay.status === 'PENDING') pay.status = 'FAILED';
      D.pushNotification(o.userId, 'ORDER', '订单已取消', `很抱歉，您的订单 ${o.orderNo} 已被商家取消：${reason}`, `/orders?orderNo=${o.orderNo}`, `CANCEL:${o.orderNo}`);
      db.save();
      ctx.ok(null);
      return;
    }
    if (o.status === 'PAID' && !o.shipTime && !o.pickingStarted) {
      // 与用户取消同口径：退款额按「剩余可退」封顶，先部分退款再关单不会双倍退款（T17）
      const remaining = R.remainingRefundable(o);
      if (remaining <= 0) throw biz('该订单已无可退金额，无需取消');
      const refundNo = `R${compact()}${U.randCode(8)}`;
      const refund = {
        id: db.nextId('refunds'), refundNo, orderId: o.id, orderNo: o.orderNo, userId: o.userId,
        merchantId: m.id, kind: 'FULL', amount: remaining, reason, status: 'APPLIED',
        auditRemark: null, applyTime: now, auditTime: null, refundTime: null, createdAt: now
      };
      db.state.refunds.push(refund);
      o.refundNo = refundNo;
      o.refundAmount = remaining;
      o.refundReason = reason;
      o.cancelReason = reason;
      // 资金/库存/券/积分/发票红冲/运力复用退款内核（旧手写副本漏红冲与积分，T14/T15/T17 同源）
      R.executeApprovedRefund(o, refund, '商家主动关单（缺货/无法履约），原路退款');
      db.save();
      ctx.ok(null);
      return;
    }
    throw biz('已发货/已拣货订单无法直接取消，请引导用户走退款审核');
  });

  /** 退款审核 */
  app.post('/api/merchant/orders/:orderNo/refund/audit', (ctx) => {
    const m = ctx.requireMerchant();
    const o = merchantOrders(m).find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (o.refundStatus !== 'APPLIED') throw biz('当前退款单状态不支持审核');
    const approve = U.toBool(ctx.body.approve);
    const remark = ctx.body.remark || (approve ? '同意退款' : '驳回退款');
    const refund = db.state.refunds.find((r) => r.orderId === o.id && r.status === 'APPLIED');
    const now = U.fmt(Date.now());
    o.refundAuditRemark = remark;
    o.updatedAt = now;
    if (!approve) {
      o.refundStatus = 'REJECTED';
      if (refund) { refund.status = 'REJECTED'; refund.auditRemark = remark; refund.auditTime = now; }
      D.replaceNotification(o.userId, 'ORDER', '退款申请已驳回', `订单 ${o.orderNo} 的退款申请未通过审核：${remark}，可重新申请或申请平台介入`, `/merchant/orders?orderNo=${o.orderNo}`, `REFUND_REJECT:${o.orderNo}`);
      db.save();
      ctx.ok(null);
      return;
    }
    // 同意退款（CAS）：交由共享退款内核执行全额/部分两条分支
    o.refundStatus = 'APPROVED';
    if (refund) R.executeApprovedRefund(o, refund, remark);
    db.save();
    ctx.ok(null);
  });

  /* ================= 经营概览 ================= */
  app.get('/api/merchant/overview', (ctx) => {
    const m = ctx.requireMerchant();
    const today = U.fmtDate(Date.now());
    const orders = merchantOrders(m);
    const products = merchantProducts(m);
    const PAID_STATUSES = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];
    const todayOrders = orders.filter((o) => o.payTime && o.payTime.slice(0, 10) === today && PAID_STATUSES.includes(o.status));
    const statusCounts = {};
    for (const o of orders) statusCounts[o.status] = (statusCounts[o.status] || 0) + 1;

    /* ---------- 经营指标（与管理端 /api/admin/overview 同口径，按支付时间 + 净额） ---------- */
    let todayNetSales = todayOrders.reduce(
      (s, o) => s + Number(o.payAmount || 0) - Number(o.partialRefundAmount || 0), 0);
    // 平台赔付（COMP 流水）不改订单退款字段，净额需单独按关联订单支付时间扣减
    for (const pay of db.state.payments || []) {
      if (!String(pay.payNo || '').startsWith('COMP') || pay.status !== 'REFUNDED') continue;
      const o = orders.find((x) => x.id === pay.orderId);
      if (o && o.payTime && o.payTime.slice(0, 10) === today) todayNetSales -= Number(pay.refundAmount || 0);
    }
    todayNetSales = U.round2(todayNetSales);
    const todayPaidOrders = todayOrders.length;

    const costOf = new Map(products.map((p) => [p.id, Number(p.costPrice != null ? p.costPrice : (p.price || 0))]));
    const productIds = new Set(products.map((p) => p.id));

    // 临期货值：可售（status=1）且 D-3 内到期批次 × 采购单价
    const IH = require('./insight').inventoryHelpers;
    const todayDate = IH.dayStart(today);
    let nearExpiryValue = 0;
    for (const p of products) {
      for (const b of IH.mockBatchesOf(p, todayDate)) {
        const available = U.toInt(b.availableQty, 0);
        if (b.status !== 1 || available <= 0 || !IH.isNearExpiry(b.expiresAt, todayDate)) continue;
        const unitCost = b.unitCost != null ? Number(b.unitCost) : (costOf.get(p.id) || 0);
        nearExpiryValue += available * unitCost;
      }
    }

    // 近 30 天损耗（DAMAGE + EXPIRE，兼容历史 SCRAP）÷ 采购入库成本
    const since = Date.now() - 30 * 86400000;
    let lossAmount = 0;
    let purchaseAmount = 0;
    const soldProductIds = new Set();
    for (const l of db.state.stockLogs || []) {
      if (!productIds.has(l.productId)) continue;
      const t = typeof l.createdAt === 'number' ? l.createdAt : parseTime(l.createdAt);
      if (!t || t < since) continue;
      if (l.bizType === 'ORDER_RESERVE') {
        if (U.toInt(l.changeQty, 0) < 0) soldProductIds.add(l.productId);
        continue;
      }
      if (l.bizType !== 'DAMAGE' && l.bizType !== 'EXPIRE' && l.bizType !== 'SCRAP' && l.bizType !== 'PURCHASE_IN') continue;
      const amount = Math.abs(U.toInt(l.changeQty, 0)) * (costOf.get(l.productId) || 0);
      if (l.bizType === 'PURCHASE_IN') purchaseAmount += amount;
      else lossAmount += amount;
    }

    // 呆滞库存：库存 > 0 且近 30 天无销售出库流水
    const slowProducts = products.filter((p) => U.toInt(p.stock, 0) > 0 && !soldProductIds.has(p.id));
    const slowMovingStockValue = slowProducts.reduce(
      (s, p) => s + U.toInt(p.stock, 0) * (costOf.get(p.id) || 0), 0);

    /* ---------- 工作台待办计数（商家维度） ---------- */
    const pendingAfterSaleCount = db.state.aftersaleTickets
      .filter((t) => t.merchantId === m.id && t.status === 'PENDING').length;
    const pendingAlerts = (db.state.stockAlerts || [])
      .filter((a) => a.status === 'PENDING' && productIds.has(a.productId));

    ctx.ok({
      todayOrderCount: todayOrders.length,
      todaySales: U.round2(todayOrders.reduce((s, o) => s + Number(o.payAmount || 0), 0)),
      totalProducts: products.length,
      onSaleProducts: products.filter((p) => p.status === 1).length,
      lowStockCount: products.filter((p) => p.stock <= p.alertThreshold).length,
      pendingShipOrders: orders.filter((o) => o.status === 'PAID').length,
      statusCounts,

      todayPaidOrders,
      todayNetSales,
      todayAvgOrderValue: todayPaidOrders === 0 ? null : U.round2(todayNetSales / todayPaidOrders),
      nearExpiryValue: U.round2(nearExpiryValue),
      pendingShipment: orders.filter((o) => o.status === 'PAID').length,
      lossAmount: U.round2(lossAmount),
      purchaseAmount: U.round2(purchaseAmount),
      lossRate: purchaseAmount === 0 ? null : U.round2((lossAmount * 100) / purchaseAmount),
      slowMovingSkuCount: slowProducts.length,
      slowMovingStockValue: U.round2(slowMovingStockValue),

      pendingAfterSaleCount,
      pendingAlertCount: pendingAlerts.length,
      pendingExpiryAlertCount: pendingAlerts.filter((a) => a.alertType === 'EXPIRING').length,
      pendingLowStockAlertCount: pendingAlerts.filter((a) => a.alertType === 'LOW_STOCK').length
    });
  });

  /* ================= 店铺与配送设置 ================= */
  app.get('/api/merchant/shop/status', (ctx) => {
    const u = ctx.requireRole('MERCHANT');
    const m = db.state.merchants.find((x) => x.userId === u.id);
    if (!m) { ctx.ok({ auditStatus: 'NONE', shopName: null, auditRemark: null, appliedAt: null }); return; }
    ctx.ok({ auditStatus: m.auditStatus, shopName: m.shopName, auditRemark: m.auditRemark, appliedAt: U.fmt(m.createdAt) });
  });

  /* 店铺资料：名称/简介/联系方式/门店地址（含坐标）/配送半径；冷链资质与审核状态由平台维护 */
  app.get('/api/merchant/shop', (ctx) => {
    const m = ctx.requireMerchant();
    ctx.ok({
      shopName: m.shopName || '',
      description: m.description || '',
      logo: m.logo || '',
      contactName: m.contactName || '',
      contactPhone: m.contactPhone || '',
      address: m.address || '',
      latitude: m.latitude == null ? null : Number(m.latitude),
      longitude: m.longitude == null ? null : Number(m.longitude),
      deliveryRadiusKm: m.deliveryRadiusKm == null ? 10 : Number(m.deliveryRadiusKm),
      halfHourEnabled: m.halfHourEnabled === 1,
      coldChainCertified: m.coldChainCertified === 1,
      // 门店业态与线下营业时段：与 Java ShopProfile 同名字段，前端表单直接回填
      storeFormat: m.storeFormat || null,
      offlineStart: m.offlineStart || null,
      offlineEnd: m.offlineEnd || null,
      auditStatus: m.auditStatus,
      auditRemark: m.auditRemark || null
    });
  });

  app.put('/api/merchant/shop', async (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body || {};
    const shopName = String(b.shopName || '').trim();
    if (shopName.length < 2 || shopName.length > 40) throw biz('店铺名称需为 2-40 个字符');
    const description = String(b.description || '').trim();
    if (description.length > 200) throw biz('店铺简介不超过 200 字');
    const contactName = String(b.contactName || '').trim();
    const contactPhone = String(b.contactPhone || '').trim();
    if (contactPhone && !/^1[3-9]\d{9}$/.test(contactPhone)) throw biz('联系电话需为 11 位手机号');
    const address = String(b.address || '').trim();
    if (address.length < 4) throw biz('请填写门店地址（不少于 4 个字）');
    const storeFormat = b.storeFormat == null || b.storeFormat === '' ? null : String(b.storeFormat);
    if (storeFormat != null && !['LIFE', 'SUPERMARKET'].includes(storeFormat)) throw biz('门店业态仅支持 LIFE / SUPERMARKET');
    // 线下营业时段与后端 StoreHoursRules 同口径：整体留空合法，只填一半或开始不早于结束直接拒绝
    const offlineStart = b.offlineStart == null || b.offlineStart === '' ? null : String(b.offlineStart).slice(0, 5);
    const offlineEnd = b.offlineEnd == null || b.offlineEnd === '' ? null : String(b.offlineEnd).slice(0, 5);
    const hhmm = /^([01]\d|2[0-3]):[0-5]\d$/;
    if ((offlineStart && !offlineEnd) || (!offlineStart && offlineEnd)) throw biz('线下营业时段需同时填写开始与结束时间，或整体留空');
    if (offlineStart && (!hhmm.test(offlineStart) || !hhmm.test(offlineEnd))) throw biz('线下营业时段格式需为 HH:mm');
    if (offlineStart && offlineStart >= offlineEnd) throw biz('线下营业开始时间需早于结束时间');
    const radius = Number(b.deliveryRadiusKm == null ? m.deliveryRadiusKm : b.deliveryRadiusKm);
    if (!Number.isFinite(radius) || radius < 1 || radius > 50) throw biz('配送半径需在 1-50 公里之间');
    let lat = b.latitude == null || b.latitude === '' ? null : Number(b.latitude);
    let lng = b.longitude == null || b.longitude === '' ? null : Number(b.longitude);
    if (lat != null && (!Number.isFinite(lat) || lat < -90 || lat > 90)) throw biz('纬度需在 -90~90 之间');
    if (lng != null && (!Number.isFinite(lng) || lng < -180 || lng > 180)) throw biz('经度需在 -180~180 之间');
    // 没填坐标时用高德按地址补齐（失败不阻断：可留空或手填）
    if (lat == null || lng == null) {
      const point = await AM.geocode(address);
      if (point) {
        lat = point.latitude;
        lng = point.longitude;
      }
    }
    m.shopName = shopName;
    m.description = description;
    if (contactName) m.contactName = contactName;
    m.contactPhone = contactPhone || null;
    m.address = address;
    m.deliveryRadiusKm = U.round2(radius);
    m.storeFormat = storeFormat;
    m.offlineStart = offlineStart;
    m.offlineEnd = offlineEnd;
    if (lat != null && lng != null) {
      m.latitude = lat;
      m.longitude = lng;
    }
    m.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  app.get('/api/merchant/delivery-settings', (ctx) => {
    const m = ctx.requireMerchant();
    // 统一输出 "HH:mm"：与前端 el-time-picker(value-format="HH:mm")、
    // order.js / activity.js 的营业时段字符串比较口径一致；
    // 兼容历史 "HH:mm:ss" 脏数据（线上旧状态可能是 5 位或 8 位）
    const clock = (v) => {
      const mt = /^(\d{1,2}):(\d{2})(?::(\d{2}))?$/.exec(String(v == null ? '' : v).trim());
      if (!mt || +mt[1] > 23 || +mt[2] > 59) return null;
      return `${String(+mt[1]).padStart(2, '0')}:${mt[2]}`;
    };
    // 平台运力接入信息：演示站固定接入「达达快送」（mock），让商家知道走的是哪家平台
    const today = U.fmt(Date.now()).slice(0, 10);
    const todayDispatched = db.state.orders.filter(
      (o) => o.merchantId === m.id && o.deliveryChannel === 'PLATFORM' && String(o.createdAt || '').slice(0, 10) === today
    ).length;
    ctx.ok({
      halfHourEnabled: m.halfHourEnabled === 1,
      businessStart: clock(m.businessStart), businessEnd: clock(m.businessEnd),
      // 配送运力渠道：SELF-自有骑手(默认) PLATFORM-平台运力(第三方配送平台)
      deliveryChannel: m.deliveryChannel === 'PLATFORM' ? 'PLATFORM' : 'SELF',
      // 平台运力可用性：演示环境平台在线；离线时订单自动降级自有骑手兜底
      platformOnline: true,
      // 接入的平台供应商与今日发单量（订单列表的平台单亦展示运单号与发单状态）
      platformProvider: { code: 'DADA', name: '达达快送', mode: '模拟接入', online: true, todayDispatched }
    });
  });

  /** 本店骑手运力（字段与后端 /api/merchant/riders/capacity 对齐） */
  app.get('/api/merchant/riders/capacity', (ctx) => {
    const m = ctx.requireMerchant();
    ctx.ok(RC.overview(m.id));
  });

  app.put('/api/merchant/delivery-settings', (ctx) => {
    const m = ctx.requireMerchant();
    if (ctx.body.halfHourEnabled === undefined) throw biz('请设置半小时达开关');
    m.halfHourEnabled = U.toBool(ctx.body.halfHourEnabled) ? 1 : 0;
    // 入参接受 "HH:mm" / "HH:mm:ss"，规范化为 "HH:mm" 存储，
    // 与 order.js / activity.js 的 fmtClock 字符串比较口径一致
    const clock = (v, label) => {
      const mt = /^(\d{1,2}):(\d{2})(?::(\d{2}))?$/.exec(String(v || '').trim());
      if (!mt || +mt[1] > 23 || +mt[2] > 59) throw biz(`${label}格式应为 HH:mm`);
      return `${String(+mt[1]).padStart(2, '0')}:${mt[2]}`;
    };
    if (ctx.body.businessStart) m.businessStart = clock(ctx.body.businessStart, '营业开始时间');
    if (ctx.body.businessEnd) m.businessEnd = clock(ctx.body.businessEnd, '营业结束时间');
    // 配送运力渠道：仅接受 PLATFORM / SELF 两个枚举值，其余按 SELF 兜底
    if (ctx.body.deliveryChannel) {
      m.deliveryChannel = ctx.body.deliveryChannel === 'PLATFORM' ? 'PLATFORM' : 'SELF';
    }
    m.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  /* ================= 资金 ================= */
  app.get('/api/merchant/funds', (ctx) => {
    const m = ctx.requireMerchant();
    const f = D.fundOf(m);
    // 累计结算/佣金按结算流水求和（对齐 Java MerchantFundServiceImpl#overview 的流水求和口径）：
    // SETTLE 入账 +、REFUND_BACK 冲回 −，退款后自动回落；不再读 fund 上的运行计数器，
    // 避免计数器与流水两套真值（T32 前计数器还按毛额累加，与真实后端含义不同）。
    const rows = db.state.settlements.filter((s) => s.merchantId === m.id);
    ctx.ok({
      merchantId: m.id, shopName: m.shopName,
      balance: U.round2(f.balance || 0), frozenBalance: U.round2(f.frozenBalance || 0),
      totalSettled: U.round2(rows.reduce((s, x) => s + (x.amount || 0), 0)),
      totalCommission: U.round2(rows.reduce((s, x) => s + (x.commission || 0), 0)),
      totalWithdrawn: U.round2(f.totalWithdrawn || 0), commissionRate: m.commissionRate || 0.05,
      withdrawAccount: m.withdrawAccount || null
    });
  });

  app.get('/api/merchant/funds/settlements', (ctx) => {
    const m = ctx.requireMerchant();
    const limit = U.clamp(U.toInt(ctx.q('limit', 50), 50), 1, 200);
    const list = db.state.settlements.filter((s) => s.merchantId === m.id)
      .sort((a, b) => b.id - a.id).slice(0, limit)
      .map((s) => ({ ...s }));
    ctx.ok(list);
  });

  app.get('/api/merchant/funds/withdrawals', (ctx) => {
    const m = ctx.requireMerchant();
    const list = db.state.withdrawals.filter((w) => w.merchantId === m.id)
      .sort((a, b) => b.id - a.id).slice(0, 100).map((w) => ({ ...w }));
    ctx.ok(list);
  });

  app.post('/api/merchant/funds/withdraw', (ctx) => {
    const m = ctx.requireMerchant();
    const amount = Number(ctx.body.amount);
    if (!(amount >= 0.01)) throw biz('提现金额格式不正确');
    // 提现阈值（对齐 Java MerchantFundServiceImpl#checkWithdrawLimits）：单笔 5 万 / 单日 10 万 / 单日 3 次。
    // 单日口径只统计仍占用额度的单（审核中/受理中/已打款），已驳回与转账失败的当天可重新申请。
    const singleMax = Number(process.env.WITHDRAW_SINGLE_MAX || 50000);
    const dailyMax = Number(process.env.WITHDRAW_DAILY_MAX || 100000);
    const dailyCount = Number(process.env.WITHDRAW_DAILY_COUNT || 3);
    if (singleMax > 0 && amount > singleMax) {
      throw biz(`单笔提现不能超过 ¥${singleMax}`);
    }
    const today = U.fmtDate(Date.now());
    const todayList = db.state.withdrawals.filter((w) => w.merchantId === m.id
      && ['APPLIED', 'PROCESSING', 'PAID'].includes(w.status)
      && String(w.applyTime || w.createdAt || '').startsWith(today));
    const todayAmount = U.round2(todayList.reduce((s, w) => s + Number(w.amount || 0), 0));
    if (dailyMax > 0 && U.round2(todayAmount + amount) > dailyMax) {
      throw biz(`单日累计提现不能超过 ¥${dailyMax}（今日已申请 ¥${todayAmount.toFixed(2)}）`);
    }
    if (dailyCount > 0 && todayList.length >= dailyCount) {
      throw biz(`单日提现次数不能超过 ${dailyCount} 次`);
    }
    const fund = D.fundOf(m);
    const balance = U.round2((fund.balance || 0));
    if (amount > balance) throw biz(`可提现余额不足（当前 ¥${balance.toFixed(2)}）`);
    const now = U.fmt(Date.now());
    fund.balance = U.round2(balance - amount);
    fund.frozenBalance = U.round2((fund.frozenBalance || 0) + amount);
    const w = {
      id: db.nextId('withdrawals'), withdrawalNo: `W${compact()}${U.randCode(8)}`, merchantId: m.id,
      amount: U.round2(amount), status: 'APPLIED', remark: ctx.body.remark || null, auditRemark: null,
      applyTime: now, auditTime: null, createdAt: now
    };
    db.state.withdrawals.push(w);
    db.save();
    ctx.ok({ ...w });
  });

  /** 设置提现收款支付宝账号（空串清除；运行期字段，不改 seed 结构、不动 SEED_VERSION） */
  app.put('/api/merchant/funds/withdraw-account', (ctx) => {
    const m = ctx.requireMerchant();
    const raw = String((ctx.body && ctx.body.account) || '').trim();
    if (raw.length > 64) throw biz('收款账号过长（最多 64 位）');
    m.withdrawAccount = raw || null;
    db.save();
    ctx.ok(null);
  });

  /* ================= 履约 SLA ================= */
  app.get('/api/merchant/fulfillment/sla', (ctx) => {
    const m = ctx.requireMerchant();
    const since = U.daysAgo(30);
    const orders = merchantOrders(m).filter((o) => parseTime(o.createdAt) >= since && o.status !== 'CANCELLED');
    const finished = orders.filter((o) => ['COMPLETED', 'DELIVERED'].includes(o.status));
    let onTime = 0;
    let late = 0;
    let delaySum = 0;
    for (const o of finished) {
      if (o.receiveTime && o.expectedArrivalTime && parseTime(o.receiveTime) <= parseTime(o.expectedArrivalTime)) onTime++;
      else { late++; delaySum += o.delayMinutes || Math.round((parseTime(o.receiveTime || U.fmt(Date.now())) - parseTime(o.expectedArrivalTime)) / 60e3); }
    }
    const atRisk = orders.filter((o) => o.status === 'SHIPPED' && o.expectedArrivalTime && parseTime(o.expectedArrivalTime) < Date.now()).length;
    const cold = orders.filter((o) => o.deliveryType === 'COLD_CHAIN');
    const coldFinished = cold.filter((o) => ['COMPLETED', 'DELIVERED'].includes(o.status));
    const coldOnTime = coldFinished.filter((o) => o.receiveTime && o.expectedArrivalTime && parseTime(o.receiveTime) <= parseTime(o.expectedArrivalTime)).length;
    // 半小时达专项：仅统计有预计送达时间的 HALF_HOUR 订单
    const halfHourOrders = orders.filter((o) => o.deliveryMode === 'HALF_HOUR' && o.expectedArrivalTime);
    const halfHourFinished = halfHourOrders.filter((o) => ['COMPLETED', 'DELIVERED'].includes(o.status));
    const halfHourOnTime = halfHourFinished.filter((o) => o.receiveTime && parseTime(o.receiveTime) <= parseTime(o.expectedArrivalTime)).length;
    const total = finished.length;
    ctx.ok({
      windowDays: 30, totalOrders: orders.length, onTimeOrders: onTime, lateOrders: late,
      onTimeRate: total ? U.round2((onTime / total) * 100) : null,
      atRiskOrders: atRisk, coldChainOrders: cold.length,
      coldChainOnTimeRate: coldFinished.length ? U.round2((coldOnTime / coldFinished.length) * 100) : null,
      avgDelayMinutes: late ? Math.round(delaySum / late) : 0,
      halfHourOrders: halfHourOrders.length,
      halfHourOnTimeOrders: halfHourOnTime,
      halfHourOnTimeRate: halfHourFinished.length ? U.round2((halfHourOnTime / halfHourFinished.length) * 100) : null
    });
  });

  /* 4c 单均履约成本核算：配送 ¥4/单 + 冷链 ¥3/冷链单 + 包装 ¥1.5/单 + SLA 超时赔付（真实发生额） */
  app.get('/api/merchant/fulfillment/cost-summary', (ctx) => {
    const m = ctx.requireMerchant();
    const since = U.daysAgo(30);
    const orders = merchantOrders(m).filter((o) => o.payTime && parseTime(o.payTime) >= since);
    const COST_DELIVERY = 4.0;
    const COST_COLD = 3.0;
    const COST_PACK = 1.5;
    const orderIds = new Set(orders.map((o) => o.id));
    // SLA 赔付：COMP 前缀补偿单挂本店订单，refundTime 在窗口内
    const compByOrder = new Map();
    for (const pay of db.state.payments || []) {
      if (orderIds.has(pay.orderId) && String(pay.payNo || '').startsWith('COMP')
        && pay.refundTime && parseTime(pay.refundTime) >= since) {
        compByOrder.set(pay.orderId, (compByOrder.get(pay.orderId) || 0) + Number(pay.refundAmount || 0));
      }
    }
    let gmv = 0;
    let delivery = 0;
    let coldCost = 0;
    let pack = 0;
    let comp = 0;
    let coldOrders = 0;
    let compOrders = 0;
    const trendMap = new Map();
    for (const o of orders) {
      const isCold = o.deliveryType === 'COLD_CHAIN';
      let c = COST_DELIVERY + COST_PACK + (isCold ? COST_COLD : 0);
      const oc = compByOrder.get(o.id) || 0;
      if (oc > 0) { c += oc; comp += oc; compOrders++; }
      gmv += Number(o.payAmount || 0);
      delivery += COST_DELIVERY;
      pack += COST_PACK;
      if (isCold) { coldCost += COST_COLD; coldOrders++; }
      // 近 7 天趋势（按支付日聚合）
      const day = String(o.payTime || '').slice(0, 10);
      if (day && parseTime(o.payTime) >= U.daysAgo(6)) {
        const cell = trendMap.get(day) || { orderCount: 0, totalCost: 0 };
        cell.orderCount += 1;
        cell.totalCost += c;
        trendMap.set(day, cell);
      }
    }
    const total = delivery + coldCost + pack + comp;
    const r2 = (v) => U.round2(v);
    const trend = [];
    for (let i = 6; i >= 0; i--) {
      const d = U.fmtDate(U.daysAgo(i));
      const cell = trendMap.get(d);
      trend.push({
        date: d,
        orderCount: cell ? cell.orderCount : 0,
        totalCost: r2(cell ? cell.totalCost : 0),
        avgCost: cell && cell.orderCount ? r2(cell.totalCost / cell.orderCount) : 0
      });
    }
    ctx.ok({
      windowDays: 30,
      orderCount: orders.length,
      gmv: r2(gmv),
      deliveryCost: r2(delivery),
      coldChainCost: r2(coldCost),
      packagingCost: r2(pack),
      compensationCost: r2(comp),
      totalCost: r2(total),
      avgCost: orders.length ? r2(total / orders.length) : 0,
      costRatio: gmv > 0 ? r2((total / gmv) * 100) : 0,
      coldChainOrders: coldOrders,
      compensationOrders: compOrders,
      trend
    });
  });

  app.get('/api/merchant/sla-alerts', (ctx) => {
    const m = ctx.requireMerchant();
    let list = db.state.slaAlerts.filter((a) => a.merchantId === m.id);
    if (ctx.q('status')) list = list.filter((a) => a.status === ctx.q('status'));
    list = [...list].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1)).slice(0, 200);
    ctx.ok(list.map((a) => {
      const o = db.state.orders.find((x) => x.id === a.orderId) || {};
      // 同 admin 侧：历史状态里的毫秒数统一成日期串，避免前端拿到裸时间戳
      return {
        ...a,
        createdAt: typeof a.createdAt === 'number' ? U.fmt(a.createdAt) : a.createdAt,
        receiverName: U.maskName(o.receiverName) || null, receiverPhone: U.maskPhone(o.receiverPhone) || null
      };
    }));
  });

  app.get('/api/merchant/sla-alerts/pending-count', (ctx) => {
    const m = ctx.requireMerchant();
    // 已责令（URGED）对商家同样是待办：平台责令后商家要接力处理
    ctx.ok(db.state.slaAlerts.filter((a) => a.merchantId === m.id && a.status !== 'HANDLED').length);
  });

  app.put('/api/merchant/sla-alerts/:id/handle', (ctx) => {
    const m = ctx.requireMerchant();
    const a = db.state.slaAlerts.find((x) => x.id === Number(ctx.params.id) && x.merchantId === m.id);
    if (!a) throw biz('告警不存在');
    // 平台责令（URGED）的告警同样由商家处理后完结——状态机接力闭环
    if (a.status !== 'PENDING' && a.status !== 'URGED') throw biz('该告警已处理');
    a.status = 'HANDLED';
    a.handledAt = U.fmt(Date.now());
    db.save();
    ctx.ok(null);
  });

  /* ================= 商品图巡检 ================= */
  app.get('/api/merchant/images/audit', (ctx) => {
    const m = ctx.requireMerchant();
    const products = merchantProducts(m).filter((p) => p.status === 1 && (p.mainImage || '').startsWith('/'));
    const issues = [];
    let passed = 0;
    for (const p of products) {
      const full = resolveImage(p.mainImage);
      const info = full ? probe(full) : null;
      const sizeBytes = full ? fs.statSync(full).size : 0;
      const problems = [];
      if (!info) problems.push('无法读取');
      else {
        if (info.width < 300 || info.height < 300) problems.push('尺寸过小 (<300px)');
        if (info.width > 3000 || info.height > 3000) problems.push('尺寸过大 (>3000px)');
        const ratio = info.width / info.height;
        if (ratio < 0.8 || ratio > 1.25) problems.push('比例偏离');
        if (sizeBytes > 1024 * 1024) problems.push('文件过大 (>1MB)');
      }
      if (problems.length) {
        issues.push({
          productId: p.id, productName: p.name, image: p.mainImage,
          width: info ? info.width : 0, height: info ? info.height : 0, sizeBytes, problems
        });
      } else {
        passed++;
      }
    }
    const total = products.length;
    ctx.ok({
      total, passed, failed: issues.length,
      passRate: total ? U.round2((passed / total) * 100) : 100, issues
    });
  });

  /* ================= 店铺宣传页（按商家分槽，互不覆盖） ================= */
  /** 二维码与 state.json 同放 app-data（发布目录之外），重新发布不丢失；文件按商家编号隔离 */
  const APP_DATA = path.join(__dirname, '..', '..', 'app-data');
  const QR_MIME = { '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.webp': 'image/webp' };

  const promoOf = (mid) => db.promoSlots()[mid] || null;
  /** 宣传页可自定义的图片位：hero=首屏主视觉，cat-*=品类层架六格 */
  const PROMO_IMG_SLOTS = ['hero', 'cat-fruit', 'cat-egg', 'cat-veg', 'cat-seafood', 'cat-dumpling', 'cat-milk'];
  const promoPayload = (m) => {
    const s = promoOf(m.id) || {};
    const imgs = {};
    for (const k of PROMO_IMG_SLOTS) {
      const rec = (s.imgs || {})[k];
      if (rec && rec.file) imgs[k] = `/api/public/promo-img?shop=${m.id}&slot=${k}&v=${encodeURIComponent(rec.updatedAt || '')}`;
    }
    return {
      merchantId: m.id,
      shopName: m.shopName,
      link: s.link || null,
      qr: s.qrFile ? `/api/public/promo-qr?shop=${m.id}&v=${encodeURIComponent(s.updatedAt || '')}` : null,
      hasPromo: true,
      personalized: !!(s.link || s.qrFile),
      imgs,
      updatedAt: s.updatedAt || null
    };
  };

  app.get('/api/merchant/promo-settings', (ctx) => {
    const m = ctx.requireMerchant();
    ctx.ok(promoPayload(m));
  });

  app.put('/api/merchant/promo-settings', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body;
    if (b.link != null && b.link !== '') {
      const link = String(b.link).trim();
      if (!/^(https?:\/\/|weixin:\/\/)/i.test(link)) throw biz('进店链接须以 http://、https:// 或 weixin:// 开头');
      if (link.length > 500) throw biz('进店链接过长（≤500 字符）');
      const slots = db.promoSlots();
      slots[m.id] = Object.assign({}, slots[m.id] || {}, { link, updatedAt: U.fmt(Date.now()) });
      db.save();
    }
    ctx.ok(promoPayload(m));
  });

  app.post('/api/merchant/promo-settings/qr', (ctx) => {
    const m = ctx.requireMerchant();
    const file = ctx.files && ctx.files.file;
    if (!file) throw biz('请选择要上传的二维码图片');
    if (file.data.length > 2 * 1024 * 1024) throw biz('二维码图片不能超过 2MB');
    const magic = file.data.subarray(0, 12);
    let ext = null;
    if (magic[0] === 0x89 && magic[1] === 0x50 && magic[2] === 0x4e && magic[3] === 0x47) ext = 'png';
    else if (magic[0] === 0xff && magic[1] === 0xd8 && magic[2] === 0xff) ext = 'jpg';
    else if (magic.toString('ascii', 0, 4) === 'RIFF' && magic.toString('ascii', 8, 12) === 'WEBP') ext = 'webp';
    if (!ext) throw biz('仅支持 PNG / JPG / WebP 格式，建议使用白底方形码');
    // 本店同名覆盖（promo-qr-<mid>.<ext>），并清理换格式后遗留的旧文件（含旧版全局 promo-qr.*）
    const re = new RegExp(`^promo-qr(-${m.id})?\\.(png|jpe?g|webp)$`);
    for (const old of fs.readdirSync(APP_DATA)) {
      if (re.test(old)) { try { fs.unlinkSync(path.join(APP_DATA, old)); } catch { /* 忽略 */ } }
    }
    const name = `promo-qr-${m.id}.${ext}`;
    fs.mkdirSync(APP_DATA, { recursive: true });
    fs.writeFileSync(path.join(APP_DATA, name), file.data);
    const slots = db.promoSlots();
    slots[m.id] = Object.assign({}, slots[m.id] || {}, { qrFile: name, updatedAt: U.fmt(Date.now()) });
    db.save();
    ctx.ok(promoPayload(m));
  });

  app.delete('/api/merchant/promo-settings/qr', (ctx) => {
    const m = ctx.requireMerchant();
    const s = promoOf(m.id);
    if (s && s.qrFile) {
      try { fs.unlinkSync(path.join(APP_DATA, s.qrFile)); } catch { /* 文件可能已不存在 */ }
      s.qrFile = null;
      s.updatedAt = U.fmt(Date.now());
      db.save();
    }
    ctx.ok(promoPayload(m));
  });

  /** 公开商家列表（品牌馆）：过审店铺均可展示宣传页（零配置时页面用默认素材，页尾显示待配置占位） */
  app.get('/api/public/promo-shops', (ctx) => {
    const slots = db.promoSlots();
    const list = db.state.merchants
      .filter((m) => m.auditStatus === 'APPROVED')
      .map((m) => {
        const s = slots[m.id] || {};
        return {
          id: m.id, shopName: m.shopName, logo: m.logo, description: m.description,
          storeFormat: m.storeFormat || null,
          hasPromo: true,
          personalized: !!(s.link || s.qrFile)
        };
      });
    ctx.ok(list);
  });

  /* ---------- 宣传页自定义图片（按商家分槽） ---------- */

  app.post('/api/merchant/promo-settings/img', (ctx) => {
    const m = ctx.requireMerchant();
    const slot = String(ctx.q('slot') || '');
    if (!PROMO_IMG_SLOTS.includes(slot)) throw biz('未知的图片位置');
    const file = ctx.files && ctx.files.file;
    if (!file) throw biz('请选择要上传的图片');
    if (file.data.length > 2 * 1024 * 1024) throw biz('图片不能超过 2MB');
    const magic = file.data.subarray(0, 12);
    let ext = null;
    if (magic[0] === 0x89 && magic[1] === 0x50 && magic[2] === 0x4e && magic[3] === 0x47) ext = 'png';
    else if (magic[0] === 0xff && magic[1] === 0xd8 && magic[2] === 0xff) ext = 'jpg';
    else if (magic.toString('ascii', 0, 4) === 'RIFF' && magic.toString('ascii', 8, 12) === 'WEBP') ext = 'webp';
    if (!ext) throw biz('仅支持 PNG / JPG / WebP 格式');
    fs.mkdirSync(APP_DATA, { recursive: true });
    // 先落盘再探测尺寸（probe 读取文件头）；不合格即删，不产生脏文件
    const name = `promo-img-${m.id}-${slot}.${ext}`;
    const fp = path.join(APP_DATA, name);
    fs.writeFileSync(fp, file.data);
    const info = probe(fp);
    if (!info || info.width < 300 || info.height < 300) {
      try { fs.unlinkSync(fp); } catch { /* 忽略 */ }
      throw biz('图片尺寸过小（建议 ≥600×600，至少 300×300）');
    }
    if (info.width > 3000 || info.height > 3000) {
      try { fs.unlinkSync(fp); } catch { /* 忽略 */ }
      throw biz('图片尺寸过大（≤3000×3000）');
    }
    // 同位覆盖：清理本店本位旧格式遗留
    const re = new RegExp(`^promo-img-${m.id}-${slot}\\.(png|jpe?g|webp)$`);
    for (const old of fs.readdirSync(APP_DATA)) {
      if (old !== name && re.test(old)) { try { fs.unlinkSync(path.join(APP_DATA, old)); } catch { /* 忽略 */ } }
    }
    const slots = db.promoSlots();
    const cur = slots[m.id] || {};
    const now = U.fmt(Date.now());
    slots[m.id] = Object.assign({}, cur, {
      imgs: Object.assign({}, cur.imgs, { [slot]: { file: name, updatedAt: now } }),
      updatedAt: now
    });
    db.save();
    ctx.ok(promoPayload(m));
  });

  app.delete('/api/merchant/promo-settings/img', (ctx) => {
    const m = ctx.requireMerchant();
    const slot = String(ctx.q('slot') || '');
    if (!PROMO_IMG_SLOTS.includes(slot)) throw biz('未知的图片位置');
    const s = promoOf(m.id);
    const rec = s && s.imgs && s.imgs[slot];
    if (rec && rec.file) {
      try { fs.unlinkSync(path.join(APP_DATA, rec.file)); } catch { /* 文件可能已不存在 */ }
      delete s.imgs[slot];
      s.updatedAt = U.fmt(Date.now());
      db.save();
    }
    ctx.ok(promoPayload(m));
  });

  /** 公开二维码图片（?shop= 按商家取，缺省回退第一家已配置商家）；已在白名单放行 */
  app.get('/api/public/promo-qr', (ctx) => {
    const shopId = U.toInt(ctx.q('shop'), 0) || null;
    const { slot } = db.resolvePromoMerchant(shopId);
    const fp = slot && slot.qrFile ? path.join(APP_DATA, slot.qrFile) : null;
    if (!fp || !fp.startsWith(APP_DATA) || !fs.existsSync(fp)) {
      ctx.res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' });
      ctx.res.end('Not Found');
      return;
    }
    ctx.res.writeHead(200, {
      'Content-Type': QR_MIME[path.extname(fp).toLowerCase()] || 'application/octet-stream',
      'Cache-Control': 'no-store'
    });
    fs.createReadStream(fp).pipe(ctx.res);
  });

  /** 公开宣传页自定义图片（?shop=商家id&slot=hero/cat-*）；已在白名单放行 */
  app.get('/api/public/promo-img', (ctx) => {
    const shopId = U.toInt(ctx.q('shop'), 0) || null;
    const slot = String(ctx.q('slot') || '');
    if (!PROMO_IMG_SLOTS.includes(slot)) { ctx.res.writeHead(404); ctx.res.end('Not Found'); return; }
    const { slot: ps } = db.resolvePromoMerchant(shopId);
    const rec = ps && ps.imgs && ps.imgs[slot];
    const fp = rec && rec.file ? path.join(APP_DATA, rec.file) : null;
    if (!fp || !fp.startsWith(APP_DATA) || !fs.existsSync(fp)) {
      ctx.res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' });
      ctx.res.end('Not Found');
      return;
    }
    ctx.res.writeHead(200, {
      'Content-Type': QR_MIME[path.extname(fp).toLowerCase()] || 'application/octet-stream',
      'Cache-Control': 'public, max-age=300'
    });
    fs.createReadStream(fp).pipe(ctx.res);
  });

  /* ================= 站内信 ================= */
  app.get('/api/merchant/notifications', (ctx) => {
    const m = ctx.requireMerchant();
    const u = db.state.users.find((x) => x.id === m.userId);
    let list = db.state.notifications.filter((n) => n.userId === u.id);
    if (ctx.qBool('unreadOnly')) list = list.filter((n) => n.readFlag === 0);
    const limit = U.clamp(U.toInt(ctx.q('limit', 20), 20), 1, 100);
    list = [...list].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1)).slice(0, limit);
    ctx.ok(list.map(D.notifyVO));
  });

  app.get('/api/merchant/notifications/unread-count', (ctx) => {
    const m = ctx.requireMerchant();
    const u = db.state.users.find((x) => x.id === m.userId);
    ctx.ok(db.state.notifications.filter((n) => n.userId === u.id && n.readFlag === 0).length);
  });

  app.put('/api/merchant/notifications/:id/read', (ctx) => {
    const m = ctx.requireMerchant();
    const u = db.state.users.find((x) => x.id === m.userId);
    const n = db.state.notifications.find((x) => x.id === Number(ctx.params.id) && x.userId === u.id);
    if (!n) throw biz('通知不存在或无权操作');
    n.readFlag = 1;
    db.save();
    ctx.ok(null);
  });

  /* 站外投放渠道读数：与 Java GET /api/merchant/traffic-sources 逐字段同口径
     —— 只算已支付及以上（PAID/SHIPPED/DELIVERED/COMPLETED）、金额取 payAmount（实付不是商品总额）、
     空渠道归 (direct) 桶、窗口取 created_at 日期 >= 今天往前推 days 天。 */
  app.get('/api/merchant/traffic-sources', (ctx) => {
    const m = ctx.requireMerchant();
    // 与 Java MerchantConsoleServiceImpl#trafficSources 同兜法：days<=0 走默认 30，上限夹 90
    // （原先用 U.clamp(…,1,90) 会把 days=0 变成 1，两侧对同一个请求给不同窗口）
    const asked = U.toInt(ctx.q('days', 30), 30);
    const days = asked <= 0 ? 30 : Math.min(asked, 90);
    const cutoff = U.fmtDate(U.startOfDayOffset(U.daysAgo(days)));
    const paid = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];
    const map = new Map();
    for (const o of merchantOrders(m)) {
      if (!paid.includes(o.status)) continue;
      if (!o.createdAt || String(o.createdAt).slice(0, 10) < cutoff) continue;
      const key = o.trafficSource || TS.DIRECT_BUCKET;
      const row = map.get(key) || { trafficSource: key, orderCount: 0, payAmount: 0 };
      row.orderCount += 1;
      row.payAmount += Number(o.payAmount) || 0;
      map.set(key, row);
    }
    const rows = [...map.values()]
      .map((r) => ({ trafficSource: r.trafficSource, orderCount: r.orderCount, payAmount: U.round2(r.payAmount) }))
      .sort((a, b) => b.payAmount - a.payAmount || a.trafficSource.localeCompare(b.trafficSource));
    const totalOrders = rows.reduce((s, r) => s + r.orderCount, 0);
    const totalAmount = U.round2(rows.reduce((s, r) => s + r.payAmount, 0));
    ctx.ok({ days, rows, totalOrders, totalAmount });
  });

  /* ================= 销售趋势 / 预测 ================= */
  app.get('/api/merchant/sales-trend', (ctx) => {
    const m = ctx.requireMerchant();
    const days = U.clamp(U.toInt(ctx.q('days', 7), 7), 1, 60);
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    const dates = [];
    const orderCounts = [];
    const salesAmounts = [];
    for (let i = days - 1; i >= 0; i--) {
      const dayMs = U.startOfDayOffset(U.daysAgo(i));
      const key = U.fmtDate(dayMs);
      dates.push(U.fmtMD(dayMs));
      const rows = db.state.salesDaily.filter((r) => productIds.has(r.productId) && r.statDate === key);
      salesAmounts.push(U.round2(rows.reduce((s, r) => s + r.amount, 0)));
      const orderCount = merchantOrders(m).filter((o) =>
        o.payTime && o.payTime.slice(0, 10) === key && ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status)).length;
      orderCounts.push(orderCount);
    }
    ctx.ok({ dates, orderCounts, salesAmounts });
  });

  app.get('/api/merchant/sales-forecast', (ctx) => {
    const m = ctx.requireMerchant();
    const horizon = U.clamp(U.toInt(ctx.q('days', 7), 7), 1, 30);
    const historyDays = U.clamp(U.toInt(ctx.q('historyDays', 60), 60), 7, 180);
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    // 全店历史序列
    const hist = [];
    for (let i = historyDays - 1; i >= 0; i--) {
      const dayMs = U.startOfDayOffset(U.daysAgo(i));
      const key = U.fmtDate(dayMs);
      const rows = db.state.salesDaily.filter((r) => productIds.has(r.productId) && r.statDate === key);
      hist.push({ date: U.fmtMD(dayMs), value: rows.reduce((s, r) => s + r.qty, 0) });
    }
    const series = hist.map((h) => h.value);
    const fc = wmaForecast(series, horizon);
    // 样本内误差（用前 7 天预测最近 7 天）
    const tail7 = series.slice(-7);
    const prev7 = series.slice(-14, -7);
    const pred7 = wmaForecast(prev7, 7).points.map((p) => p.value);
    let mae = 0, mape = 0, rmse = 0;
    for (let i = 0; i < 7; i++) {
      const err = Math.abs(pred7[i] - tail7[i]);
      mae += err;
      mape += tail7[i] ? err / tail7[i] : 0;
      rmse += err * err;
    }
    mae = U.round2(mae / 7);
    mape = U.round2((mape / 7) * 100);
    rmse = U.round2(Math.sqrt(rmse / 7));
    const forecastDates = [];
    const forecastValues = [];
    const lowerBounds = [];
    const upperBounds = [];
    const adjustFactors = [];
    const adjustNotes = [];
    for (let i = 0; i < horizon; i++) {
      const dayMs = U.startOfDayOffset(U.daysAfter(i + 1));
      forecastDates.push(U.fmtMD(dayMs));
      const pt = fc.points[i];
      forecastValues.push(pt.value);
      lowerBounds.push(U.round2(pt.value * 0.85));
      upperBounds.push(U.round2(pt.value * 1.15));
      adjustFactors.push(pt.factor);
      adjustNotes.push(pt.note || '');
    }
    // 补货建议
    const replenishment = [];
    for (const p of merchantProducts(m).filter((x) => x.status === 1)) {
      const pSeries = [];
      for (let i = historyDays - 1; i >= 0; i--) {
        const key = U.fmtDate(U.startOfDayOffset(U.daysAgo(i)));
        const row = db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === key);
        pSeries.push(row ? row.qty : 0);
      }
      const pFc = wmaForecast(pSeries, horizon);
      const forecastTotal = U.round2(pFc.points.reduce((s, x) => s + x.value, 0));
      const avg = avgDailyOf(p);
      const daysToStockout = avg > 0 ? U.round2(p.stock / avg) : 999;
      const suggest = Math.max(0, Math.ceil(forecastTotal + avg * 3 - p.stock));
      replenishment.push({
        productId: p.id, productName: p.name, productImage: p.mainImage,
        stock: p.stock, alertThreshold: p.alertThreshold, avgDaily: avg,
        forecastTotal, suggestReplenish: suggest, daysToStockout,
        urgency: daysToStockout < 2 ? 'HIGH' : daysToStockout < 5 ? 'MEDIUM' : 'LOW'
      });
    }
    replenishment.sort((a, b) => URGENCY_ORDER[a.urgency] - URGENCY_ORDER[b.urgency] || a.daysToStockout - b.daysToStockout);
    // 逐日准确率回测（与后端同口径：窗口取最近最多 30 天，且不早于 14 天历史）
    const bt = forecastBacktest(series, hist.map((h) => h.date), horizon, Math.max(14, series.length - 30));
    if (bt) Object.assign(bt, { model: '加权移动平均', holdoutMape: mape });
    ctx.ok({
      horizonDays: horizon,
      historyDates: hist.map((h) => h.date), historyValues: series,
      forecastDates, forecastValues, lowerBounds, upperBounds, adjustFactors, adjustNotes,
      weatherEnabled: FC.available(),
      holidayEnabled: true,
      backtest: bt,
      metrics: {
        model: '加权移动平均', mae, mape, rmse,
        avgDaily: U.round2(series.reduce((s, v) => s + v, 0) / series.length), historyDays,
        candidates: [{ model: '加权移动平均', mae, mape, rmse }]
      },
      replenishment
    });
  });

  /* ================= 智能定价 ================= */
  function pricingSuggestionsOf(m) {
    const products = merchantProducts(m).filter((p) => p.status === 1);
    const avgAll = products.length
      ? U.round2(products.reduce((s, p) => s + avgDailyOf(p), 0) / products.length) : 0;
    const list = products.map((p) => {
      const avgDaily = avgDailyOf(p);
      const { rate, reasons, dte, dts } = pricingRate(p, avgDaily, avgAll);
      return {
        productId: p.id, productName: p.name, productImage: p.mainImage,
        price: p.price, originalPrice: p.originalPrice, stock: p.stock,
        expiryDate: p.expiryDate, daysToExpiry: dte, avgDaily,
        daysToStockout: avgDaily > 0 ? U.round2(p.stock / avgDaily) : 999,
        suggestRate: rate, suggestPrice: U.round2(p.price * rate),
        reason: reasons.join('，'), urgency: urgencyOf(rate),
        currentRate: p.dynamicRate, currentDiscountPrice: p.dynamicPrice
      };
    });
    list.sort((a, b) => URGENCY_ORDER[a.urgency] - URGENCY_ORDER[b.urgency] || a.daysToStockout - b.daysToStockout);
    return list;
  }

  app.get('/api/merchant/pricing/suggestions', (ctx) => {
    const m = ctx.requireMerchant();
    ctx.ok(pricingSuggestionsOf(m));
  });

  /* ---------- 损耗顾问简报（与 Java LossAdvisorService 逐字对齐） ---------- */
  app.get('/api/merchant/loss-advisor/brief', (ctx) => {
    const m = ctx.requireMerchant();
    const all = pricingSuggestionsOf(m);
    const risk = all.filter((v) => v.urgency !== 'NONE');
    const discountZh = (rate) => (rate == null ? '维持原价'
      : (Number(rate) * 10).toFixed(1).replace(/\.0$/, '') + ' 折');
    let valueAtRisk = 0;
    let expectedRecovery = 0;
    let stockAtRisk = 0;
    const actions = [];
    for (const v of risk) {
      const stock = v.stock || 0;
      stockAtRisk += stock;
      valueAtRisk += Number(v.price || 0) * stock;
      const avg = Number(v.avgDaily || 0);
      const dte = Math.max(1, v.daysToExpiry);
      const sellable = avg > 0 ? Math.min(stock, Math.ceil(avg * dte)) : 0;
      expectedRecovery += Number(v.suggestPrice || 0) * sellable;
      if (actions.length < 5) {
        actions.push({
          productId: v.productId, productName: v.productName, daysToExpiry: v.daysToExpiry,
          stock, suggestRate: v.suggestRate, suggestPrice: U.round2(v.suggestPrice),
          urgency: v.urgency, reason: v.reason
        });
      }
    }
    const vat = U.round2(valueAtRisk);
    const rec = U.round2(Math.min(expectedRecovery, vat));
    const residual = U.round2(Math.max(0, vat - rec));
    const summary = risk.length === 0
      ? '今日暂无临期动销风险商品，保持当前定价节奏即可。'
      : `今日 ${risk.length} 件商品存在动销风险：在险货值 ¥${vat.toFixed(2)}，按建议折扣预计可回收 ¥${rec.toFixed(2)}，仍有 ¥${residual.toFixed(2)} 存在损耗风险；优先处理「${risk[0].productName}」。`;
    const tips = [];
    if (risk.length) {
      const first = risk[0];
      tips.push(`今日优先：「${first.productName}」剩 ${first.daysToExpiry} 天到期，建议 ${discountZh(first.suggestRate)}（¥${U.round2(first.suggestPrice).toFixed(2)}）`);
      const zeroSale = risk.filter((v) => Number(v.avgDaily || 0) <= 0).length;
      if (zeroSale > 0) tips.push(`${zeroSale} 件商品近 14 天无动销：单靠折扣难以回收，可考虑组合装/菜谱推荐导流`);
      tips.push('采纳建议后可在「动态定价」页追踪折扣生效与销量回升，形成损耗治理闭环');
    }
    ctx.ok({ summary, totals: { riskProducts: risk.length, stockAtRisk, valueAtRisk: vat, expectedRecovery: rec, expectedLossWithPlan: residual }, actions, tips });
  });

  app.post('/api/merchant/pricing/apply', (ctx) => {
    const m = ctx.requireMerchant();
    const p = D.P(ctx.q('productId'));
    if (!p || p.merchantId !== m.id) throw biz('无权操作该商品');
    const rate = U.clamp(Number(ctx.q('rate') || 1), 0.50, 1.00);
    // 折扣窗口上限 = 商品到期日 23:59:59（expiryDate 是纯日期，不能用只认「日期 时间」的 parseTime，否则 NaN → 折扣永不生效）
    const expiryEndMs = p.expiryDate ? new Date(p.expiryDate + 'T23:59:59+08:00').getTime() : NaN;
    const expireMs = Math.min(Date.now() + 7 * U.DAY, Number.isFinite(expiryEndMs) ? expiryEndMs : Infinity);
    p.dynamicRate = U.round2(rate);
    p.dynamicPrice = U.round2(p.price * rate);
    p.dynamicExpireAt = U.fmt(expireMs);
    p.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  app.post('/api/merchant/pricing/revert', (ctx) => {
    const m = ctx.requireMerchant();
    const p = D.P(ctx.q('productId'));
    if (!p || p.merchantId !== m.id) throw biz('无权操作该商品');
    p.dynamicRate = null;
    p.dynamicPrice = null;
    p.dynamicExpireAt = null;
    p.updatedAt = Date.now();
    db.save();
    ctx.ok(null);
  });

  /* ================= 评价管理 ================= */
  app.get('/api/merchant/reviews', (ctx) => {
    const m = ctx.requireMerchant();
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    let list = db.state.reviews.filter((r) => productIds.has(r.productId));
    if (ctx.q('rating')) list = list.filter((r) => r.rating === U.toInt(ctx.q('rating'), 0));
    if (ctx.q('hasReply') !== undefined && ctx.q('hasReply') !== '') {
      const has = U.toInt(ctx.q('hasReply'), 0);
      list = list.filter((r) => (r.reply ? 1 : 0) === has);
    }
    list = [...list].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((r) => {
      const p = D.P(r.productId);
      const item = db.state.orderItems.find((i) => i.id === r.orderItemId);
      const order = item ? db.state.orders.find((o) => o.id === item.orderId) : null;
      const u = db.state.users.find((x) => x.id === r.userId);
      return {
        id: r.id, productId: r.productId, productName: p ? p.name : '', productImage: p ? p.mainImage : '',
        orderNo: order ? order.orderNo : null,
        userNickname: r.anonymous === 1 ? '匿名用户' : U.maskNickname(u?.nickname || '用户'),
        rating: r.rating, content: r.content, images: r.images, reply: r.reply, createdAt: r.createdAt
      };
    });
    ctx.ok(page);
  });

  app.post('/api/merchant/reviews/:id/reply', (ctx) => {
    const m = ctx.requireMerchant();
    const r = db.state.reviews.find((x) => x.id === Number(ctx.params.id));
    if (!r) throw biz('评价不存在');
    const p = D.P(r.productId);
    if (!p || p.merchantId !== m.id) throw biz('无权回复该评价');
    const content = ctx.body.content;
    if (!content || !content.trim()) throw biz('请填写回复内容');
    r.reply = content.trim();
    db.save();
    ctx.ok(null);
  });

  /* ================= 智能活动 ================= */
  app.get('/api/merchant/activity-recommendations', (ctx) => {
    const m = ctx.requireMerchant();
    const products = merchantProducts(m).filter((p) => p.status === 1);
    const avgAll = products.length
      ? U.round2(products.reduce((s, p) => s + avgDailyOf(p), 0) / products.length) : 0;
    const seckill = [];
    const presale = [];
    const skipped = [];
    for (const p of products) {
      const avgDaily = avgDailyOf(p);
      const { rate, dte, dts } = pricingRate(p, avgDaily, avgAll);
      const pSeries = [];
      for (let i = 59; i >= 0; i--) {
        const key = U.fmtDate(U.startOfDayOffset(U.daysAgo(i)));
        const row = db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === key);
        pSeries.push(row ? row.qty : 0);
      }
      const forecastDemand = Math.ceil(wmaForecast(pSeries, 7).points.reduce((s, x) => s + x.value, 0));
      const inputs = {
        stock: p.stock, alertThreshold: p.alertThreshold, avgDaily,
        daysToStockout: avgDaily > 0 ? U.round2(p.stock / avgDaily) : 999,
        daysToExpiry: dte, forecastDemand, price: p.price
      };
      if (dts < 7 && dte > 7) {
        skipped.push({ productId: p.id, productName: p.name, reason: '库存紧俏，维持原价' });
        continue;
      }
      if (p.freshnessLevel === 'FRESH' && p.productionDate && dte > 14 && avgDaily > 0) {
        const start = U.startOfDayOffset(U.daysAfter(1)) + 10 * 3600e3;
        const end = start + 3 * U.DAY;
        const lead = U.clamp(Math.round((p.shelfLifeDays || 7) / 2), 1, 6);
        presale.push({
          productId: p.id, productName: p.name, productImage: p.mainImage, categoryId: p.categoryId,
          freshnessLevel: p.freshnessLevel,
          suggestTitle: `${p.name} · 产地预售`,
          suggestPresalePrice: U.round2(p.price * Math.max(0.90, rate)),
          suggestRate: U.round2(Math.max(0.90, rate)),
          suggestStock: Math.max(10, Math.ceil(forecastDemand * 1.5)), limitPerUser: 3,
          startTime: U.fmt(start), endTime: U.fmt(end), deliveryTime: U.fmt(end + lead * U.DAY),
          inputs, reasons: ['产地直发新鲜品', '提前锁量'], urgency: 'MEDIUM', score: 75
        });
        continue;
      }
      if (dte <= 7 || dts >= 45 || (avgDaily > 0 && avgAll > 0 && avgDaily < avgAll / 2)) {
        // 排期：今天10点 / 今天18点 / 明天10点 中首个 ≥ now+30min 的档位
        const todayStart = U.startOfDayOffset();
        const slots = [todayStart + 10 * 3600e3, todayStart + 18 * 3600e3, U.startOfDayOffset(U.daysAfter(1)) + 10 * 3600e3];
        const start = slots.find((s) => s >= Date.now() + 30 * 60e3) || slots[slots.length - 1];
        const end = start + 2 * 3600e3;
        const stockCap = dts >= 45 ? 6 : 4;
        const urgency = rate <= 0.65 ? 'HIGH' : rate <= 0.80 ? 'MEDIUM' : 'LOW';
        seckill.push({
          productId: p.id, productName: p.name, productImage: p.mainImage, categoryId: p.categoryId,
          freshnessLevel: p.freshnessLevel,
          suggestTitle: `${p.name} · 秒杀清仓`,
          suggestSeckillPrice: U.round2(p.price * rate), suggestRate: U.round2(rate),
          suggestStock: Math.min(p.stock, Math.max(10, Math.ceil(forecastDemand * stockCap))), limitPerUser: 2,
          startTime: U.fmt(start), endTime: U.fmt(end),
          inputs,
          reasons: dte <= 7 ? ['临期7天内', dts >= 45 ? '库存偏高' : '动销偏慢'] : dts >= 45 ? ['库存偏高', '动销偏慢'] : ['动销偏慢'],
          urgency, score: Math.round(100 - rate * 30)
        });
        continue;
      }
      skipped.push({ productId: p.id, productName: p.name, reason: '暂无适配活动' });
    }
    seckill.sort((a, b) => b.score - a.score);
    presale.sort((a, b) => b.score - a.score);

    // —— 惜食盲盒候选：临期 / 积压慢销商品自动成组 ——
    const catNameMap = new Map(db.state.categories.map((c) => [c.id, c.name]));
    const blindBox = [];
    const boxCands = products
      .filter((p) => p.stock > 0)
      .map((p) => {
        const ad = avgDailyOf(p);
        const { rate, dte, dts } = pricingRate(p, ad, avgAll);
        return { p, ad, rate, dte, dts };
      })
      .filter((c) => c.dte <= 7 || (c.dts >= 30 && (avgAll > 0 && c.ad < avgAll / 2)))
      .sort((a, b) => (a.dte - b.dte) || (b.dts - a.dts))
      .slice(0, 5);
    if (boxCands.length >= 2) {
      const items = boxCands.map((c) => ({ productId: c.p.id, productName: c.p.name, productImage: c.p.mainImage, price: c.p.price, quantity: 1 }));
      const originalTotal = U.round2(items.reduce((s, i) => s + i.price * i.quantity, 0));
      const suggestPrice = U.round2(Math.max(9.9, Math.min(originalTotal * 0.5, originalTotal - 1)));
      const savePercent = originalTotal > 0 ? Math.round((1 - suggestPrice / originalTotal) * 100) : 0;
      const minDte = Math.min(...boxCands.map((c) => c.dte));
      const urgency = minDte <= 3 ? 'HIGH' : minDte <= 5 ? 'MEDIUM' : 'LOW';
      blindBox.push({
        key: 'BLINDBOX-1',
        suggestTitle: `惜食盲盒 · 临期清仓（${boxCands.length} 件）`,
        items,
        itemCount: items.reduce((s, i) => s + i.quantity, 0),
        originalTotal,
        suggestPrice,
        savePercent,
        suggestStock: Math.min(20, Math.max(5, Math.floor(boxCands.reduce((s, c) => s + c.p.stock, 0) / boxCands.length))),
        coverImage: items[0].productImage || null,
        reasons: ['临期 / 积压商品打包清仓', '减少单品损耗，提升毛利', '盲盒形式增强下单转化'],
        urgency,
        score: Math.min(95, 70 + boxCands.length * 3 + (minDte <= 3 ? 10 : 0))
      });
    }

    // —— 节气推荐：依据当前节气匹配当季时令商品 ——
    const term = currentTerm(Date.now());
    const kw = term.keywords.map((k) => k.toLowerCase());
    const matched = products
      .filter((p) => p.stock > 0)
      .filter((p) => {
        const name = (p.name || '').toLowerCase();
        const cname = (catNameMap.get(p.categoryId) || '').toLowerCase();
        return kw.some((k) => name.includes(k) || cname.includes(k));
      })
      .slice(0, 6);
    const solarTerm = [{
      termName: term.name,
      nextName: term.nextName,
      season: term.season,
      seasonLabel: term.seasonLabel,
      theme: term.theme,
      tip: term.tip,
      suggestTitle: `${term.name}·${term.theme}`,
      matchedProducts: matched.map((p) => ({ productId: p.id, productName: p.name, productImage: p.mainImage, price: p.price })),
      matchedCount: matched.length,
      reasons: [
        `当前节气：${term.name}（${term.seasonLabel}季，下一个 ${term.nextName}）`,
        term.tip,
        matched.length ? `匹配到 ${matched.length} 款当季时令商品，建议做节气体验装 / 主题秒杀` : '本店暂无精确时令品，建议上架当季新品引流'
      ],
      urgency: 'LOW',
      score: matched.length ? 80 : 60
    }];

    ctx.ok({
      generatedAt: U.fmt(Date.now()),
      config: {
        seckillWindowHours: 2, presaleWindowDays: 3, presaleDeliveryLeadDays: 3,
        minRate: 0.50, stockSafetyFactor: 4.0, dataAsOf: U.fmtDate(Date.now()), forecastModel: '加权移动平均'
      },
      seckill, presale, skipped, blindBox, solarTerm
    });
  });

  app.get('/api/merchant/activities', (ctx) => {
    const m = ctx.requireMerchant();
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    const list = [];
    for (const sk of db.state.seckills.filter((s) => productIds.has(s.productId))) {
      const p = D.P(sk.productId);
      const now = Date.now();
      const s = parseTime(sk.startTime);
      const e = parseTime(sk.endTime);
      const activityStatus = sk.status !== 1 ? 'DISABLED' : now < s ? 'UPCOMING' : now >= e ? 'ENDED' : 'ONGOING';
      list.push({
        id: sk.id, type: 'SECKILL', productId: sk.productId, productName: p ? p.name : '',
        productImage: p ? p.mainImage : '', title: sk.title, price: sk.seckillPrice,
        stock: sk.seckillStock, limitPerUser: sk.limitPerUser,
        startTime: sk.startTime, endTime: sk.endTime, deliveryTime: null,
        status: sk.status, activityStatus, createdAt: sk.createdAt, source: sk.source || null
      });
    }
    for (const ps of db.state.presales.filter((s) => productIds.has(s.productId))) {
      const p = D.P(ps.productId);
      const now = Date.now();
      const s = parseTime(ps.startTime);
      const e = parseTime(ps.endTime);
      const activityStatus = ps.status !== 1 ? 'DISABLED' : now < s ? 'UPCOMING' : now >= e ? 'ENDED' : 'ONGOING';
      list.push({
        id: ps.id, type: 'PRESALE', productId: ps.productId, productName: p ? p.name : '',
        productImage: p ? p.mainImage : '', title: ps.title, price: ps.presalePrice,
        stock: ps.presaleStock, limitPerUser: ps.limitPerUser,
        startTime: ps.startTime, endTime: ps.endTime, deliveryTime: ps.deliveryTime,
        status: ps.status, activityStatus, createdAt: ps.createdAt, source: ps.source || null
      });
    }
    list.sort((a, b) => (a.startTime < b.startTime ? 1 : -1));
    ctx.ok(list);
  });

  app.post('/api/merchant/activities', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body;
    const type = b.type === 'PRESALE' ? 'PRESALE' : b.type === 'SECKILL' ? 'SECKILL' : null;
    if (!type) throw biz('活动类型仅支持 SECKILL / PRESALE');
    const p = D.P(b.productId);
    if (!p || p.merchantId !== m.id) throw biz('商品不存在或不属于本店');
    if (!(Number(b.price) > 0)) throw biz('请填写有效的活动价格');
    if (b.stock === undefined || Number(b.stock) < 0) throw biz('请填写有效的活动库存');
    if (!b.startTime || !b.endTime) throw biz('请填写活动起止时间');
    if (type === 'PRESALE' && !b.deliveryTime) throw biz('预售活动须填写发货时间');
    const start = parseTime(b.startTime);
    const end = parseTime(b.endTime);
    if (!(start < end)) throw biz('活动开始时间须早于结束时间');
    // 来源取值域与 Java 侧 normalizeSource 同口径：只认 solar-term，留空＝商家自建。
    // 列本身是 varchar(20)，所以先卡长度再卡取值，报错顺序也与 Java 的 @Size → service 一致。
    const source = (b.source || '').trim();
    if (source.length > 20) throw biz('活动来源过长');
    if (source && source !== 'solar-term') throw biz('活动来源仅支持 solar-term（节气推荐采纳），自建活动请留空');
    const now = Date.now();
    const common = {
      productId: p.id, title: b.title || `${p.name} · ${type === 'SECKILL' ? '秒杀' : '预售'}`,
      price: U.round2(Number(b.price)), stock: U.toInt(b.stock, 0),
      limitPerUser: U.toInt(b.limitPerUser, type === 'SECKILL' ? 1 : 2),
      startTime: U.fmt(start), endTime: U.fmt(end), status: 1, createdAt: now,
      source: source || null
    };
    if (type === 'SECKILL') {
      const sk = { id: db.nextId('seckills'), seckillPrice: common.price, seckillStock: common.stock, soldCount: 0, ...common };
      db.state.seckills.push(sk);
      db.save();
      ctx.ok({ id: sk.id, type: 'SECKILL', productId: sk.productId, productName: p.name, productImage: p.mainImage, title: sk.title, price: sk.seckillPrice, stock: sk.seckillStock, limitPerUser: sk.limitPerUser, startTime: sk.startTime, endTime: sk.endTime, deliveryTime: null, status: 1, activityStatus: 'UPCOMING', createdAt: U.fmt(now), source: sk.source || null });
    } else {
      const ps = { id: db.nextId('presales'), presalePrice: common.price, presaleStock: common.stock, soldCount: 0, deliveryTime: U.fmt(parseTime(b.deliveryTime)), ...common };
      db.state.presales.push(ps);
      db.save();
      ctx.ok({ id: ps.id, type: 'PRESALE', productId: ps.productId, productName: p.name, productImage: p.mainImage, title: ps.title, price: ps.presalePrice, stock: ps.presaleStock, limitPerUser: ps.limitPerUser, startTime: ps.startTime, endTime: ps.endTime, deliveryTime: ps.deliveryTime, status: 1, activityStatus: 'UPCOMING', createdAt: U.fmt(now), source: ps.source || null });
    }
  });

  app.put('/api/merchant/activities/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body;
    const type = b.type === 'PRESALE' ? 'PRESALE' : 'SECKILL';
    const id = Number(ctx.params.id);
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    if (type === 'SECKILL') {
      const sk = db.state.seckills.find((x) => x.id === id);
      if (!sk || !productIds.has(sk.productId)) throw biz('活动不存在或不属于本店');
      if (b.title) sk.title = b.title;
      if (b.price) sk.seckillPrice = U.round2(Number(b.price));
      if (b.stock !== undefined) sk.seckillStock = U.toInt(b.stock, sk.seckillStock);
      if (b.limitPerUser !== undefined) sk.limitPerUser = U.toInt(b.limitPerUser, sk.limitPerUser);
      if (b.startTime) sk.startTime = U.fmt(parseTime(b.startTime));
      if (b.endTime) sk.endTime = U.fmt(parseTime(b.endTime));
      const p = D.P(sk.productId);
      db.save();
      ctx.ok({ id: sk.id, type: 'SECKILL', productId: sk.productId, productName: p.name, productImage: p.mainImage, title: sk.title, price: sk.seckillPrice, stock: sk.seckillStock, limitPerUser: sk.limitPerUser, startTime: sk.startTime, endTime: sk.endTime, deliveryTime: null, status: sk.status, activityStatus: 'UPCOMING', createdAt: U.fmt(sk.createdAt), source: sk.source || null });
    } else {
      const ps = db.state.presales.find((x) => x.id === id);
      if (!ps || !productIds.has(ps.productId)) throw biz('活动不存在或不属于本店');
      if (b.title) ps.title = b.title;
      if (b.price) ps.presalePrice = U.round2(Number(b.price));
      if (b.stock !== undefined) ps.presaleStock = U.toInt(b.stock, ps.presaleStock);
      if (b.limitPerUser !== undefined) ps.limitPerUser = U.toInt(b.limitPerUser, ps.limitPerUser);
      if (b.startTime) ps.startTime = U.fmt(parseTime(b.startTime));
      if (b.endTime) ps.endTime = U.fmt(parseTime(b.endTime));
      if (b.deliveryTime) ps.deliveryTime = U.fmt(parseTime(b.deliveryTime));
      const p = D.P(ps.productId);
      db.save();
      ctx.ok({ id: ps.id, type: 'PRESALE', productId: ps.productId, productName: p.name, productImage: p.mainImage, title: ps.title, price: ps.presalePrice, stock: ps.presaleStock, limitPerUser: ps.limitPerUser, startTime: ps.startTime, endTime: ps.endTime, deliveryTime: ps.deliveryTime, status: ps.status, activityStatus: 'UPCOMING', createdAt: U.fmt(ps.createdAt), source: ps.source || null });
    }
  });

  app.delete('/api/merchant/activities/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const type = ctx.q('type') === 'PRESALE' ? 'PRESALE' : 'SECKILL';
    const id = Number(ctx.params.id);
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    if (type === 'SECKILL') {
      const sk = db.state.seckills.find((x) => x.id === id);
      if (!sk || !productIds.has(sk.productId)) throw biz('活动不存在或不属于本店');
      sk.status = 0;
    } else {
      const ps = db.state.presales.find((x) => x.id === id);
      if (!ps || !productIds.has(ps.productId)) throw biz('活动不存在或不属于本店');
      ps.status = 0;
    }
    db.save();
    ctx.ok(null);
  });

  /* ================= 供应商 ================= */
  /* 供应商服务端分页（keyword 模糊匹配名称/联系人） */
  app.get('/api/merchant/suppliers/page', (ctx) => {
    const m = ctx.requireMerchant();
    let list = db.state.suppliers.filter((s) => s.merchantId === m.id);
    const kw = ctx.q('keyword');
    if (kw) list = list.filter((s) => (s.name || '').includes(kw) || (s.contact || '').includes(kw));
    list = [...list].sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((s) => D.supplierVO(s));
    ctx.ok(page);
  });

  app.get('/api/merchant/suppliers', (ctx) => {
    const m = ctx.requireMerchant();
    ctx.ok(db.state.suppliers.filter((s) => s.merchantId === m.id)
      .sort((a, b) => b.id - a.id).map((s) => D.supplierVO(s)));
  });

  app.post('/api/merchant/suppliers', (ctx) => {
    const m = ctx.requireMerchant();
    const { name, contact, phone, remark } = ctx.body;
    if (!name || !name.trim()) throw biz('请填写供应商名称');
    const dup = db.state.suppliers.find((x) => x.merchantId === m.id && x.name === name.trim());
    if (dup) throw biz('同名供应商已存在');
    const s = {
      id: db.nextId('suppliers'), merchantId: m.id, name: name.trim(),
      contact: contact || null, phone: phone || null, remark: remark || null, createdAt: U.fmt(Date.now()),
      ...qualificationFields(ctx.body)
    };
    db.state.suppliers.push(s);
    db.save();
    ctx.ok(D.supplierVO(s));
  });

  app.put('/api/merchant/suppliers/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const s = db.state.suppliers.find((x) => x.id === Number(ctx.params.id) && x.merchantId === m.id);
    if (!s) throw biz('供应商不存在');
    const { name, contact, phone, remark } = ctx.body;
    if (!name || !name.trim()) throw biz('请填写供应商名称');
    const dup = db.state.suppliers.find((x) => x.merchantId === m.id && x.id !== s.id && x.name === name.trim());
    if (dup) throw biz('同名供应商已存在');
    s.name = name.trim();
    if (contact !== undefined) s.contact = contact;
    if (phone !== undefined) s.phone = phone;
    if (remark !== undefined) s.remark = remark;
    Object.assign(s, qualificationFields(ctx.body));
    db.save();
    ctx.ok(D.supplierVO(s));
  });

  app.delete('/api/merchant/suppliers/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const idx = db.state.suppliers.findIndex((x) => x.id === Number(ctx.params.id) && x.merchantId === m.id);
    if (idx < 0) throw biz('供应商不存在');
    const sid = db.state.suppliers[idx].id;
    const referenced = db.state.purchases.some((x) => x.supplierId === sid && x.status !== 'CANCELLED');
    if (referenced) throw biz('该供应商已被采购单引用，无法删除');
    db.state.suppliers.splice(idx, 1);
    db.save();
    ctx.ok(null);
  });

  /* ================= 采购 ================= */
  const purchaseVO = (x, p) => ({
    id: x.id, purchaseNo: x.purchaseNo, productId: x.productId,
    productName: p ? p.name : '', productImage: p ? p.mainImage : '',
    quantity: x.quantity, supplierId: x.supplierId ?? null, supplier: x.supplier ?? null,
    unitPrice: x.unitPrice ?? null,
    amount: x.unitPrice != null ? U.round2(Number(x.unitPrice) * x.quantity) : null,
    returnedQty: U.toInt(x.returnedQty, 0),
    batchNo: x.batchNo ?? null, producedAt: x.producedAt ?? null, expiresAt: x.expiresAt ?? null,
    status: x.status,
    statusText: x.status === 'STOCKED' ? '已入库' : x.status === 'CANCELLED' ? '已作废' : '待入库',
    remark: x.remark ?? null,
    // 种子与历史状态里这两个字段是毫秒数，统一成日期串，与真实后端的 LocalDateTime 口径对齐
    createdAt: typeof x.createdAt === 'number' ? U.fmt(x.createdAt) : x.createdAt,
    stockedAt: x.stockedAt == null ? null : typeof x.stockedAt === 'number' ? U.fmt(x.stockedAt) : x.stockedAt
  });

  /* 采购统计：金额汇总 / 各状态单数 / 供应商供货排行 / 近 30 天趋势 */
  app.get('/api/merchant/purchases/stats', (ctx) => {
    const m = ctx.requireMerchant();
    const list = db.state.purchases.filter((x) => x.merchantId === m.id);
    const amt = (x) => (x.unitPrice != null ? Number(x.unitPrice) * x.quantity : 0);
    const stocked = list.filter((x) => x.status === 'STOCKED');
    const pending = list.filter((x) => x.status === 'PENDING');
    const cancelled = list.filter((x) => x.status === 'CANCELLED');
    const bySupplier = new Map();
    for (const x of stocked) {
      const name = x.supplier || '未填供应商';
      bySupplier.set(name, U.round2((bySupplier.get(name) || 0) + amt(x)));
    }
    const supplierRank = [...bySupplier.entries()]
      .map(([supplierName, amount]) => ({ supplierName, amount }))
      .sort((a, b) => b.amount - a.amount).slice(0, 5);
    const trend = [];
    const dayOf = (x) => (typeof x.createdAt === 'number' ? U.fmtDate(x.createdAt) : String(x.createdAt || '').slice(0, 10));
    for (let i = 29; i >= 0; i--) {
      const day = U.fmtDate(U.daysAgo(i));
      const amount = U.round2(list
        .filter((x) => x.status !== 'CANCELLED' && dayOf(x) === day)
        .reduce((s, x) => s + amt(x), 0));
      trend.push({ date: day, amount });
    }
    ctx.ok({
      totalAmount: U.round2(stocked.reduce((s, x) => s + amt(x), 0)),
      pendingAmount: U.round2(pending.reduce((s, x) => s + amt(x), 0)),
      pendingCount: pending.length, stockedCount: stocked.length, cancelledCount: cancelled.length,
      supplierRank, trend
    });
  });

  /* 批次级视图：已入库单即批次，按到期日升序（FIFO / 临期精度） */
  app.get('/api/merchant/purchases/batches', (ctx) => {
    const m = ctx.requireMerchant();
    let list = db.state.purchases.filter((x) => x.merchantId === m.id && x.status === 'STOCKED');
    if (ctx.q('productId')) list = list.filter((x) => x.productId === Number(ctx.q('productId')));
    const now = Date.now();
    const batches = list.map((x) => {
      const p = D.P(x.productId);
      const daysLeft = x.expiresAt ? Math.ceil((new Date(x.expiresAt).getTime() - now) / U.DAY) : null;
      return {
        id: x.id, purchaseNo: x.purchaseNo, productId: x.productId,
        productName: p ? p.name : '', productImage: p ? p.mainImage : '',
        batchNo: x.batchNo || x.purchaseNo,
        supplier: x.supplier ?? null,
        quantity: x.quantity, remaining: x.quantity - U.toInt(x.returnedQty, 0) - U.toInt(x.writtenOffQty, 0),
        producedAt: x.producedAt ?? null, expiresAt: x.expiresAt ?? null,
        daysLeft, stockedAt: x.stockedAt == null ? null : typeof x.stockedAt === 'number' ? U.fmt(x.stockedAt) : x.stockedAt
      };
    }).sort((a, b) => (a.daysLeft == null ? 99999 : a.daysLeft) - (b.daysLeft == null ? 99999 : b.daysLeft));
    ctx.ok(batches);
  });

  app.get('/api/merchant/purchases', (ctx) => {
    const m = ctx.requireMerchant();
    let list = db.state.purchases.filter((x) => x.merchantId === m.id);
    if (ctx.q('status')) list = list.filter((x) => x.status === ctx.q('status'));
    list = [...list].sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((x) => purchaseVO(x, D.P(x.productId)));
    ctx.ok(page);
  });

  const resolveSupplier = (m, b) => {
    let supplierName = b.supplier || null;
    let supplierId = b.supplierId ? Number(b.supplierId) : null;
    if (supplierId) {
      if (!Number.isFinite(supplierId) || supplierId <= 0) throw biz('供应商参数非法');
      const s = db.state.suppliers.find((x) => x.id === supplierId && x.merchantId === m.id);
      if (!s) throw biz('供应商不存在或不属于本店');
      // 与改单/入库同一口径：建单即拦过期资质，避免生成必然卡在入库的采购单
      if (D.hasExpiredQualification(s, U.fmtDate(new Date()))) {
        throw biz(`供应商「${s.name}」资质已过期，无法用于采购单；请先更新证照有效期`);
      }
      supplierName = s.name;
    }
    return { supplierId, supplierName };
  };

  const validPrice = (v, label) => {
    if (v != null && !(Number(v) > 0)) throw biz(`${label}采购单价必须大于 0`);
    return v != null ? Number(v) : null;
  };

  const buildPurchase = (m, id, purchaseNo, it, supplierId, supplierName, remark, now) => ({
    id, purchaseNo, merchantId: m.id, productId: it.productId, quantity: it.quantity,
    supplierId, supplier: supplierName, unitPrice: validPrice(it.unitPrice, ''),
    batchNo: it.batchNo || null, producedAt: it.producedAt || null, expiresAt: it.expiresAt || null,
    status: 'PENDING', remark: remark || null, createdAt: now, stockedAt: null
  });

  app.post('/api/merchant/purchases', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body;
    const p = D.P(b.productId);
    if (!p || p.merchantId !== m.id) throw biz('商品不存在或不属于本店');
    const quantity = U.toInt(b.quantity, 0);
    if (quantity < 1) throw biz('采购数量须 ≥ 1');
    const { supplierId, supplierName } = resolveSupplier(m, b);
    const now = U.fmt(Date.now());
    const purchase = buildPurchase(m, db.nextId('purchases'), `CG${Date.now()}${U.randCode(4)}`,
      { ...b, quantity }, supplierId, supplierName, b.remark, now);
    db.state.purchases.push(purchase);
    db.save();
    ctx.ok(purchaseVO(purchase, p));
  });

  /* 批量建单：一次提交多行明细（≤20 行），单号「主单号-序号」批内归组 */
  app.post('/api/merchant/purchases/batch', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body || {};
    const items = Array.isArray(b.items) ? b.items : [];
    if (!items.length) throw biz('请至少提交一行采购明细');
    if (items.length > 20) throw biz('一次最多提交 20 行采购明细');
    const { supplierId, supplierName } = resolveSupplier(m, b);
    const now = U.fmt(Date.now());
    const mainNo = `CG${Date.now()}${U.randCode(4)}`;
    const created = [];
    items.forEach((it, i) => {
      const p = D.P(it.productId);
      if (!p || p.merchantId !== m.id) throw biz(`第 ${i + 1} 行商品不存在或不属于本店`);
      const quantity = U.toInt(it.quantity, 0);
      if (quantity < 1) throw biz(`第 ${i + 1} 行采购数量须 ≥ 1`);
      validPrice(it.unitPrice, `第 ${i + 1} 行`);
      const purchase = buildPurchase(m, db.nextId('purchases'),
        `${mainNo}-${String(i + 1).padStart(2, '0')}`, { ...it, quantity },
        supplierId, supplierName, b.remark, now);
      db.state.purchases.push(purchase);
      created.push(purchaseVO(purchase, p));
    });
    db.save();
    ctx.ok(created);
  });

  /* 待入库采购单：改供应商 / 采购单价（仅 PENDING；供应商须属本店且资质未过期） */
  app.put('/api/merchant/purchases/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const x = db.state.purchases.find((y) => y.id === Number(ctx.params.id) && y.merchantId === m.id);
    if (!x) throw biz('采购单不存在');
    if (x.status !== 'PENDING') throw biz('仅待入库的采购单可修改供应商/单价');
    const b = ctx.body || {};
    if (b.supplierId !== undefined) {
      if (b.supplierId == null || b.supplierId === '') {
        x.supplierId = null;
        x.supplier = null;
      } else {
        const sid = Number(b.supplierId);
        if (!Number.isFinite(sid) || sid <= 0) throw biz('供应商参数非法');
        const sp = db.state.suppliers.find((s) => s.id === sid && s.merchantId === m.id);
        if (!sp) throw biz('供应商不存在或不属于本店');
        if (D.hasExpiredQualification(sp, U.fmtDate(new Date()))) {
          throw biz(`供应商「${sp.name}」资质已过期，无法用于采购单；请先更新证照有效期`);
        }
        x.supplierId = sp.id;
        x.supplier = sp.name;
      }
    }
    if (b.unitPrice !== undefined) {
      x.unitPrice = b.unitPrice == null || b.unitPrice === '' ? null : validPrice(b.unitPrice, '');
    }
    x.updatedAt = U.fmt(Date.now());
    db.save();
    ctx.ok(purchaseVO(x, D.P(x.productId)));
  });

  /* 作废：仅待入库可转 CANCELLED */
  app.post('/api/merchant/purchases/:id/cancel', (ctx) => {
    const m = ctx.requireMerchant();
    const x = db.state.purchases.find((y) => y.id === Number(ctx.params.id) && y.merchantId === m.id);
    if (!x) throw biz('采购单不存在');
    if (x.status !== 'PENDING') throw biz('仅待入库的采购单可作废');
    x.status = 'CANCELLED';
    x.cancelledAt = U.fmt(Date.now());
    db.save();
    ctx.ok(purchaseVO(x, D.P(x.productId)));
  });

  app.post('/api/merchant/purchases/:id/receive', (ctx) => {
    const m = ctx.requireMerchant();
    const x = db.state.purchases.find((y) => y.id === Number(ctx.params.id) && y.merchantId === m.id);
    if (!x) throw biz('采购单不存在');
    if (x.status !== 'PENDING') throw biz('该采购单已入库，请勿重复操作');
    // 供应商资质准入：任一证件过期即拦截入库（未录入资质的历史供应商放行，不阻塞存量业务）
    if (x.supplierId) {
      const sup = db.state.suppliers.find((s) => s.id === x.supplierId);
      if (D.hasExpiredQualification(sup, U.fmtDate(new Date()))) {
        throw biz(`供应商「${sup.name}」资质已过期，禁止入库；请先在供应商档案更新营业执照/食品经营许可证有效期`);
      }
    }
    const p = D.P(x.productId);
    if (!p) throw biz('商品不存在');
    // 冷链温控准入：温区最近采样超温时暂停收货（与发货拦截同口径，防止"带病入库"）
    D.assertStorable(p.id);
    /* 移动加权平均成本价：入库前快照旧库存/旧成本 */
    const price = x.unitPrice != null ? Number(x.unitPrice) : null;
    if (price != null && price > 0) {
      const oldStock = p.stock || 0;
      const oldCost = p.costPrice != null ? Number(p.costPrice) : price;
      const total = oldStock + x.quantity;
      p.costPrice = total > 0 ? U.round2((oldStock * oldCost + x.quantity * price) / total) : price;
    }
    x.status = 'STOCKED';
    x.stockedAt = U.fmt(Date.now());
    D.pushStockLog(p, x.quantity, 'PURCHASE_IN', x.purchaseNo, '采购入库', ctx.user.id);
    /* 批次到期日：最早批次驱动商品级临期预警（FIFO 语义） */
    if (x.expiresAt) {
      const exp = String(x.expiresAt).slice(0, 10);
      if (!p.expiryDate || exp < p.expiryDate) p.expiryDate = exp;
    }
    // 联动解除低库存预警
    for (const a of db.state.stockAlerts) {
      if (a.productId === p.id && a.alertType === 'LOW_STOCK' && a.status === 'PENDING') {
        a.status = 'HANDLED';
        a.handledAt = U.fmt(Date.now());
      }
    }
    db.save();
    ctx.ok(purchaseVO(x, p));
  });

  /* 退货：已入库单按量退货，库存原子扣减 + 反向 PURCHASE_RETURN 流水 */
  app.post('/api/merchant/purchases/:id/return', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body || {};
    const x = db.state.purchases.find((y) => y.id === Number(ctx.params.id) && y.merchantId === m.id);
    if (!x) throw biz('采购单不存在');
    if (x.status !== 'STOCKED') throw biz('仅已入库的采购单可退货');
    const qty = U.toInt(b.quantity, 0);
    if (qty < 1) throw biz('退货数量须 ≥ 1');
    const returned = U.toInt(x.returnedQty, 0);
    if (qty + returned > x.quantity) throw biz(`累计退货量不得超过采购量 ${x.quantity}`);
    const p = D.P(x.productId);
    if (!p) throw biz('商品不存在');
    if ((p.stock || 0) < qty) throw biz(`当前库存仅 ${p.stock}，不足以退货`);
    D.pushStockLog(p, -qty, 'PURCHASE_RETURN', x.purchaseNo, b.reason ? `采购退货：${b.reason}` : '采购退货', ctx.user.id);
    x.returnedQty = returned + qty;
    db.save();
    ctx.ok(purchaseVO(x, p));
  });

  /* ================= 库存流水 ================= */
  app.get('/api/merchant/stock-logs', (ctx) => {
    const m = ctx.requireMerchant();
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    let list = db.state.stockLogs.filter((l) => productIds.has(l.productId));
    if (ctx.q('productId')) list = list.filter((l) => l.productId === Number(ctx.q('productId')));
    if (ctx.q('bizType')) list = list.filter((l) => l.bizType === ctx.q('bizType'));
    list = [...list].sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((l) => {
      const p = D.P(l.productId);
      return {
        id: l.id, productId: l.productId, productName: p ? p.name : '',
        changeQty: l.changeQty, beforeStock: l.beforeStock, afterStock: l.afterStock,
        bizType: l.bizType, bizTypeText: D.BIZ_TYPE_TEXT[l.bizType] || l.bizType,
        bizNo: l.bizNo, remark: l.remark, createdAt: l.createdAt
      };
    });
    ctx.ok(page);
  });

  app.post('/api/merchant/stock-logs/loss', (ctx) => {
    const m = ctx.requireMerchant();
    const b = ctx.body;
    const p = D.P(b.productId);
    if (!p || p.merchantId !== m.id) throw biz('商品不存在或不属于本店');
    const quantity = U.toInt(b.quantity, 0);
    if (quantity < 1) throw biz('损耗数量须 ≥ 1');
    const lossType = b.lossType === 'EXPIRE' ? 'EXPIRE' : 'DAMAGE';
    if (p.stock < quantity) throw biz(`库存不足，当前仅剩 ${p.stock} 件`);
    // 原因必须结构化：自由文本只能统计"损耗了多少"，出不了"该改哪一环"的结论
    const reasonCode = D.normalizeLossReason(b.reasonCode);
    if (b.reasonCode && !reasonCode) throw biz('报损原因不在枚举内，请重新选择');
    const note = String(b.reason || '').trim();
    const remarkText = note
      ? `${reasonCode ? D.LOSS_REASONS[reasonCode].label + '：' : ''}${note}`
      : (reasonCode ? D.LOSS_REASONS[reasonCode].label : (lossType === 'EXPIRE' ? '过期报废' : '损耗出库'));
    D.pushStockLog(p, -quantity, lossType, null, remarkText, ctx.user.id, reasonCode || null);
    // 复查预警
    if (p.stock <= p.alertThreshold && !db.state.stockAlerts.some((a) => a.productId === p.id && a.alertType === 'LOW_STOCK' && a.status === 'PENDING')) {
      db.state.stockAlerts.push({
        id: db.nextId('stockAlerts'), productId: p.id, alertType: 'LOW_STOCK', alertThreshold: p.alertThreshold,
        currentStock: p.stock, remark: '库存低于预警阈值', status: 'PENDING', handledBy: null,
        handledAt: null, createdAt: U.fmt(Date.now())
      });
    }
    db.save();
    ctx.ok(null);
  });

  /**
   * 损耗结构表（归因驱动改进）：按报损原因聚合数量/货值/占比，给出占比最高的原因与
   * 对应动作，并列出损耗 Top5 商品。竞品用它决定"改订货、找供应商还是调动线"。
   */
  app.get('/api/merchant/loss/structure', (ctx) => {
    const m = ctx.requireMerchant();
    const productIds = new Set(merchantProducts(m).map((p) => p.id));
    const logs = db.state.stockLogs.filter((l) => productIds.has(l.productId));
    const products = db.state.products.filter((p) => productIds.has(p.id));
    const days = Math.min(365, Math.max(1, U.toInt(ctx.q('days'), 30)));
    ctx.ok(D.lossStructure(logs, products, days));
  });

  app.get('/api/merchant/stock-logs/health', (ctx) => {
    const m = ctx.requireMerchant();
    const products = merchantProducts(m);
    const productIds = new Set(products.map((p) => p.id));
    const logs = db.state.stockLogs.filter((l) => productIds.has(l.productId));
    const lossQty = logs.filter((l) => ['DAMAGE', 'EXPIRE'].includes(l.bizType)).reduce((s, l) => s + Math.abs(l.changeQty), 0);
    const outQty = logs.filter((l) => l.changeQty < 0).reduce((s, l) => s + Math.abs(l.changeQty), 0);
    const inQty = logs.filter((l) => l.changeQty > 0 && l.bizType !== 'MANUAL').reduce((s, l) => s + l.changeQty, 0);
    const onSale = products.filter((p) => p.status === 1);
    const riskCount = onSale.filter((p) => {
      const avg = avgDailyOf(p);
      return avg > 0 && p.stock / avg < 3;
    }).length;
    const expiringCount = onSale.filter((p) => D.daysToExpiry(p) <= 7).length;
    const lossRate = (inQty + outQty) > 0 ? U.round2((lossQty / (inQty + outQty)) * 100) : 0;
    const riskRate = onSale.length ? U.round2((riskCount / onSale.length) * 100) : 0;
    const topLoss = products.map((p) => {
      const pl = logs.filter((l) => l.productId === p.id);
      const lq = pl.filter((l) => ['DAMAGE', 'EXPIRE'].includes(l.bizType)).reduce((s, l) => s + Math.abs(l.changeQty), 0);
      const iq = pl.filter((l) => l.changeQty > 0 && l.bizType !== 'MANUAL').reduce((s, l) => s + l.changeQty, 0);
      return { productId: p.id, productName: p.name, productImage: p.mainImage, lossQty: lq, inQty: iq, lossRate: iq ? U.round2((lq / iq) * 100) : 0 };
    }).filter((x) => x.lossQty > 0).sort((a, b) => b.lossQty - a.lossQty).slice(0, 5);
    let conclusion = '损耗与缺货风险相对均衡';
    if (lossRate >= 8) conclusion = '库存结构偏向损耗侧，建议加强动销与折扣清仓';
    else if (riskRate >= 20) conclusion = '库存结构偏向缺货侧，建议提高补货频次';
    ctx.ok({ lossQty, inQty, lossRate, onSaleCount: onSale.length, stockoutRiskCount: riskCount, stockoutRiskRate: riskRate, expiringCount, topLoss, conclusion });
  });

  /* ================= D2：拣货录入实重（按重量售卖商品） ================= */
  app.post('/api/merchant/order-items/:orderItemId/weight', (ctx) => {
    const m = ctx.requireMerchant();
    const item = db.state.orderItems.find((i) => i.id === Number(ctx.params.orderItemId));
    if (!item) throw biz('订单明细不存在');
    const order = db.state.orders.find((o) => o.id === item.orderId);
    if (!order || order.merchantId !== m.id) throw biz('无权操作该订单');
    if (!['PAID', 'PICKING', 'PACKED'].includes(order.status)) throw biz('仅已支付待发货订单可录入实重');
    const aw = Number((ctx.body || {}).actualWeight);
    if (!aw || aw <= 0) throw biz('请填写有效实重（克）');
    item.actualWeight = Math.round(aw * 10) / 10;
    db.save();
    ctx.ok({ id: item.id, actualWeight: item.actualWeight });
  });

  /* ================= 订单导出 CSV（Java: GET /api/merchant/orders/export） ================= */
  app.get('/api/merchant/orders/export', (ctx) => {
    const m = ctx.requireMerchant();
    let list = db.state.orders.filter((o) => o.merchantId === m.id);
    const status = String(ctx.q('status') || '').trim().toUpperCase();
    if (status && status !== 'ALL') list = list.filter((o) => o.status === status);
    const start = String(ctx.q('startDate') || '').trim();
    const end = String(ctx.q('endDate') || '').trim();
    if (start) list = list.filter((o) => parseTime(o.createdAt) >= parseTime(start + ' 00:00:00'));
    if (end) list = list.filter((o) => parseTime(o.createdAt) <= parseTime(end + ' 23:59:59'));
    list.sort((a, b) => parseTime(b.createdAt) - parseTime(a.createdAt));
    const esc = (v) => `"${String(v == null ? '' : v).replace(/"/g, '""')}"`;
    const header = ['订单号', '下单时间', '状态', '商品数量', '实付金额', '收货人', '联系电话', '收货地址'];
    const lines = [header.map(esc).join(',')];
    for (const o of list) {
      const count = db.state.orderItems.filter((i) => i.orderId === o.id).reduce((s, i) => s + (i.quantity || 0), 0);
      lines.push([
        o.orderNo, o.createdAt, o.statusText || o.status, count,
        o.payAmount, U.maskName(o.receiverName), U.maskPhone(o.receiverPhone), U.maskAddress(o.receiverAddress)
      ].map(esc).join(','));
    }
    const filename = `orders-${compact()}.csv`;
    const buf = Buffer.from('\uFEFF' + lines.join('\n'), 'utf8');
    ctx.res.writeHead(200, {
      'Content-Type': 'text/csv; charset=utf-8',
      'Content-Disposition': `attachment; filename="${filename}"`,
      'Content-Length': buf.length,
      'Cache-Control': 'no-store'
    });
    ctx.res.end(buf);
  });

  /* ================= 商品规格（Java: /api/merchant/products/{id}/specs 与 /api/merchant/specs/{id}） ================= */
  const specsOf = () => {
    if (!Array.isArray(db.state.productSpecs)) db.state.productSpecs = [];
    return db.state.productSpecs;
  };
  const ownProduct = (ctx) => {
    const m = ctx.requireMerchant();
    const p = db.state.products.find((x) => x.id === Number(ctx.params.id));
    if (!p || p.merchantId !== m.id) throw biz('商品不存在或不属于当前商家');
    return p;
  };
  const specVO = (s) => ({
    id: s.id,
    productId: s.productId,
    name: s.name,
    price: s.price,
    stock: s.stock,
    status: s.status === undefined ? 1 : s.status,
    available: (s.status === undefined || s.status === 1) && s.stock > 0,
    image: s.image || null,
    createdAt: s.createdAt,
    updatedAt: s.updatedAt || null
  });
  const specFields = (body) => {
    const name = String(body.name || '').trim();
    if (!name) throw biz('请填写规格名称');
    if (name.length > 40) throw biz('规格名称不超过 40 字');
    const price = Number(body.price);
    if (!Number.isFinite(price) || price <= 0) throw biz('规格价格必须大于 0');
    const stock = body.stock == null ? 0 : Number(body.stock);
    if (!Number.isInteger(stock) || stock < 0) throw biz('规格库存必须是不小于 0 的整数');
    return { name, price: U.round2(price), stock, image: String(body.image || '').trim().slice(0, 300) || null };
  };

  app.get('/api/merchant/products/:id/specs', (ctx) => {
    const p = ownProduct(ctx);
    const records = specsOf().filter((s) => s.productId === p.id).map(specVO)
      .sort((a, b) => Number(b.available) - Number(a.available) || b.id - a.id);
    ctx.ok({ productId: p.id, records, total: records.length });
  });

  app.post('/api/merchant/products/:id/specs', (ctx) => {
    const p = ownProduct(ctx);
    const form = specFields(ctx.body || {});
    if (specsOf().some((s) => s.productId === p.id && s.name === form.name)) throw biz('同名规格已存在');
    const spec = {
      id: db.nextId('productSpecs'), productId: p.id, ...form, status: 1,
      createdAt: U.fmt(Date.now()), updatedAt: null
    };
    specsOf().push(spec);
    db.save();
    ctx.ok(specVO(spec));
  });

  app.put('/api/merchant/specs/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const spec = specsOf().find((s) => s.id === Number(ctx.params.id));
    if (!spec) throw biz('规格不存在');
    const p = db.state.products.find((x) => x.id === spec.productId);
    if (!p || p.merchantId !== m.id) throw biz('无权操作该规格');
    const form = specFields(ctx.body || {});
    if (specsOf().some((s) => s.id !== spec.id && s.productId === spec.productId && s.name === form.name)) {
      throw biz('同名规格已存在');
    }
    Object.assign(spec, form, { updatedAt: U.fmt(Date.now()) });
    db.save();
    ctx.ok(specVO(spec));
  });

  app.delete('/api/merchant/specs/:id', (ctx) => {
    const m = ctx.requireMerchant();
    const idx = specsOf().findIndex((s) => s.id === Number(ctx.params.id));
    if (idx < 0) throw biz('规格不存在');
    const p = db.state.products.find((x) => x.id === specsOf()[idx].productId);
    if (!p || p.merchantId !== m.id) throw biz('无权操作该规格');
    // 有未完成订单引用时不物理删除，避免历史订单明细失去规格口径
    const used = db.state.orderItems.some((i) => i.orderId && i.productId === p.id && i.specId === specsOf()[idx].id);
    if (used) throw biz('该规格存在历史订单引用，不能删除（可改为下架）');
    specsOf().splice(idx, 1);
    db.save();
    ctx.ok(null);
  });

  /* ================= 订单改平台配送（Java: POST /api/merchant/orders/{orderNo}/fallback-platform） ================= */
  app.post('/api/merchant/orders/:orderNo/fallback-platform', (ctx) => {
    const m = ctx.requireMerchant();
    const o = db.state.orders.find((x) => x.orderNo === String(ctx.params.orderNo));
    if (!o || o.merchantId !== m.id) throw biz('订单不存在或无权操作');
    if (!['PAID', 'PICKING', 'PACKED', 'SHIPPING'].includes(o.status)) throw biz('当前订单状态不可转为平台配送');
    if (o.deliveryChannel === 'PLATFORM') throw biz('该订单已是平台配送，无需重复切换');
    o.deliveryChannel = 'PLATFORM';
    o.deliveryChannelChangedAt = U.fmt(Date.now());
    db.save();
    D.pushNotification(o.userId, 'ORDER', '配送方式变更',
      `订单 ${o.orderNo} 已转为平台配送，运力由平台调度，承诺送达时间不变`, `/orders/${o.id}`, `CHANNEL:${o.id}`);
    ctx.ok(maskOrderVO(D.orderVO(o)));
  });
};
