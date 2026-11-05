'use strict';
/** 运营域：冷链温控 / 库存预警 / 图片上传 / 内部告警分发 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const { biz, unauth } = require('../lib/core');
const imgsize = require('../lib/imgsize');
const removebg = require('../lib/removebg');
const EMAIL = require('../lib/email');
const JWT = require('../lib/jwt');
const SS = require('../lib/supplier-score');
const fs = require('fs');
const path = require('path');

function buildAlertEmail(title, content, link) {
  const parts = [String(title || '').trim(), String(content || '').trim()];
  if (link) parts.push('查看详情：' + link);
  parts.push('本邮件由鲜达生鲜系统自动发送，请勿直接回复。');
  return parts.filter(Boolean).join('\n\n');
}

const ZONES = ['COLD', 'FROZEN', 'NORMAL', 'AMBIENT'];
const ZONE_RANGE = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] };
const ALERT_TYPE_TEXT = { LOW_STOCK: '低库存', EXPIRING: '临期', EXPIRING_URGENT: '紧急临期' };
const DECISION_TEXT = { RESTOCK: '建议补货', DISCOUNT: '建议折扣清仓', NONE: '暂无需操作' };

/**
 * 单条探针采样：温区中值 ± 30% 区间噪声，裁剪到温区上下界。
 * 传入 orderId/waybillNo 即为「在途绑定采样」，记录可按订单/运单追溯。
 */
function zoneSample(p, now, orderId, waybillNo) {
  const bounds = ZONE_RANGE[p.tempZone] || ZONE_RANGE.NORMAL;
  const center = p.tempZone === 'FROZEN' ? -18.0 : p.tempZone === 'COLD' ? 2.0 : p.tempZone === 'AMBIENT' ? 22.0 : 18.0;
  const noise = (Math.random() - 0.5) * (bounds[1] - bounds[0]) * 0.3;
  let temp = Math.round((center + noise) * 10) / 10;
  temp = Math.min(bounds[1], Math.max(bounds[0], temp));
  const rec = {
    id: db.nextId('temperatureRecords'), productId: p.id, merchantId: p.merchantId,
    zone: p.tempZone, temp, source: 'IOT_MOCK', status: 'OK', recordedAt: now, createdAt: now
  };
  if (orderId) rec.orderId = orderId;
  if (waybillNo) rec.waybillNo = waybillNo;
  return rec;
}

/** 商品访问范围：商家看本店，平台看全部 */
function scopedProducts(ctx) {
  const u = ctx.requireUser();
  if (u.role === 'ADMIN') return db.state.products;
  const m = db.state.merchants.find((x) => x.userId === u.id);
  if (!m || m.auditStatus !== 'APPROVED') throw biz('商家店铺尚未通过平台审核，暂无法使用该功能');
  return db.state.products.filter((p) => p.merchantId === m.id);
}

module.exports = function register(app) {
  /* ================= 冷链温控 ================= */
  app.get('/api/cold-chain/temperature', (ctx) => {
    const products = scopedProducts(ctx);
    const productId = Number(ctx.q('productId'));
    const p = products.find((x) => x.id === productId);
    if (!p) throw biz('商品不存在或无权访问');
    const list = db.state.temperatureRecords
      .filter((r) => r.productId === p.id)
      .sort((a, b) => (a.recordedAt < b.recordedAt ? 1 : -1))
      .slice(0, 40) // 与前端 ColdChain.MAX_POINTS 一致，曲线更饱满
      .map((r) => ({ ...r }));
    ctx.ok(list);
  });

  app.get('/api/cold-chain/zones', (ctx) => {
    ctx.requireUser();
    ctx.ok(ZONES);
  });

  app.post('/api/cold-chain/simulate-breach', (ctx) => {
    const products = scopedProducts(ctx);
    const productId = Number(ctx.q('productId'));
    const p = products.find((x) => x.id === productId);
    if (!p) throw biz('商品不存在或无权访问');
    if (p.coldChainRequired !== 1) throw biz('非冷链商品无需温控监测');
    const range = ZONE_RANGE[p.tempZone] || ZONE_RANGE.NORMAL;
    const temp = U.round2(range[1] + 5);
    db.state.temperatureRecords.push({
      id: db.nextId('temperatureRecords'), productId: p.id, merchantId: p.merchantId,
      zone: p.tempZone, temp, source: 'MANUAL', status: 'WARN',
      recordedAt: U.fmt(Date.now()), createdAt: U.fmt(Date.now())
    });
    db.save();
    ctx.ok({ productId: p.id, result: '已注入超温记录，下次发货将被冷链拦截' });
  });

  /* ---------- 冷链温度真实上报（车载探针 / 骑手端：订单级 HMAC 令牌，无账号体系） ----------
   * 与 IOT_MOCK 随机采样的区别：这是外部设备真推进来的数，来源标 REPORT，
   * 超温同样落 WARN 记录，因此发货/继续配送的温控拦截按同一套规则生效。
   */
  app.post('/api/cold-chain/report', (ctx) => {
    const b = ctx.body || {};
    const o = db.state.orders.find((x) => x.orderNo === String(b.orderNo || '').trim());
    if (!o) throw biz('订单不存在');
    if (!JWT.verifyDeviceToken('delivery-report', o.orderNo, b.token)) throw biz('上报令牌无效');
    const temp = Number(b.temp);
    if (!Number.isFinite(temp) || temp < -60 || temp > 80) throw biz('温度值超出可上报范围（-60~80℃）');
    const itemIds = db.state.orderItems.filter((i) => i.orderId === o.id).map((i) => i.productId);
    const p = db.state.products.find((x) => itemIds.includes(x.id) && x.coldChainRequired === 1);
    if (!p) throw biz('该订单没有需要温控上报的冷链商品');
    const range = ZONE_RANGE[p.tempZone] || ZONE_RANGE.NORMAL;
    const status = temp > range[1] || temp < range[0] ? 'WARN' : 'OK';
    if (!o.waybillNo) o.waybillNo = `CC${o.orderNo}`;
    const now = U.fmt(Date.now());
    db.state.temperatureRecords.push({
      id: db.nextId('temperatureRecords'), productId: p.id, merchantId: p.merchantId,
      zone: p.tempZone, temp: U.round2(temp), source: 'REPORT',
      sensorId: String(b.sensorId || '').slice(0, 40) || null,
      orderId: o.id, waybillNo: o.waybillNo, status, recordedAt: now, createdAt: now
    });
    /* 在途冷链超温：首次超温即触发处理闭环（标异常 + 轨迹节点 + 双边告警），幂等不刷屏 */
    if (status === 'WARN' && o.deliveryType === 'COLD_CHAIN' && ['SHIPPED', 'TRANSPORT'].includes(o.status)) {
      if (!o.coldAbnormal) {
        o.coldAbnormal = 1;
        db.state.traces.push({
          id: db.nextId('traces'), orderId: o.id, node: '温控异常',
          description: `运输途中温度异常 ${U.round2(temp)}℃，已超出合规区间 ${range[0]}~${range[1]}℃；平台已启动品质保障，可在订单详情申请品质赔付。`,
          location: o.waybillNo || null, coldTemp: U.round2(temp), traceTime: now, status: 'WARN'
        });
        D.pushNotification(o.userId, 'ORDER', '冷链运输温度异常',
          `订单 ${o.orderNo} 运输途中温度达 ${U.round2(temp)}℃（合规 ${range[0]}~${range[1]}℃），已为您启动品质保障，可在订单详情申请品质赔付。`,
          `/order/${o.orderNo}`, `COLD_ABNORMAL:${o.orderNo}`);
        const m = db.state.merchants.find((x) => x.id === o.merchantId);
        if (m && m.userId) D.pushNotification(m.userId, 'ORDER', '在途冷链超温告警',
          `订单 ${o.orderNo}（运单 ${o.waybillNo}）运输途中温度异常 ${U.round2(temp)}℃，请立即核查保温/干冰并评估是否拦截配送；用户可在订单详情申请品质赔付。`,
          `/merchant/orders?orderNo=${o.orderNo}`, `COLD_ABNORMAL:${o.orderNo}`);
      }
    }
    db.save();
    ctx.ok({
      productId: p.id, temp: U.round2(temp), allowedRange: [range[0], range[1]], status,
      message: status === 'WARN'
        ? `超温已记录（合规 ${range[0]}~${range[1]}℃），该单温控拦截按同一规则生效`
        : '温度合规，已作为真实上报点入库'
    });
  });

  /* ---------- 周期采样（对齐 Spring @Scheduled mockSample）：每 60s 为冷链商品补一条合规采样 ---------- */
  function sampleOnce() {
    const cold = db.state.products.filter((p) => p.coldChainRequired === 1);
    const now = U.fmt(Date.now());
    let samples = 0;
    for (const p of cold) {
      db.state.temperatureRecords.push(zoneSample(p, now));
      samples++;
    }
    // 在途采样：已发货冷链订单按订单/运单绑定温度记录（对齐后端 sampleInTransit）
    const inTransit = db.state.orders
      .filter((o) => o.status === 'SHIPPED' && o.deliveryType === 'COLD_CHAIN')
      .slice(0, 50);
    for (const o of inTransit) {
      if (!o.waybillNo) o.waybillNo = `CC${o.orderNo}`;
      const pids = db.state.orderItems.filter((i) => i.orderId === o.id).map((i) => i.productId);
      for (const pid of pids) {
        const p = cold.find((x) => x.id === pid);
        if (p) {
          db.state.temperatureRecords.push(zoneSample(p, now, o.id, o.waybillNo));
          samples++;
        }
      }
    }
    if (!cold.length) return 0;
    // 每商品仅保留最近 50 条常规采样；WARN（超温）记录永不裁剪，保证发货拦截持续生效
    const byProduct = new Map();
    for (const r of db.state.temperatureRecords) {
      if (!byProduct.has(r.productId)) byProduct.set(r.productId, []);
      byProduct.get(r.productId).push(r);
    }
    const drop = new Set();
    for (const [, list] of byProduct) {
      const ok = list.filter((r) => r.status !== 'WARN').sort((a, b) => (a.recordedAt < b.recordedAt ? 1 : -1));
      for (const r of ok.slice(50)) drop.add(r);
    }
    if (drop.size) db.state.temperatureRecords = db.state.temperatureRecords.filter((r) => !drop.has(r));
    db.save();
    return samples;
  }
  // 启动即采一次：新实例首屏就能看到在途温度，不必等满一个周期
  sampleOnce();
  const sampler = setInterval(sampleOnce, 60000);
  sampler.unref(); // 测试进程可正常退出

  // 对齐后端 AdminConsoleController#sampleColdChain：手动触发一轮采样（演示 / 回归可确定性复跑）
  app.post('/api/admin/cold-chain/sample', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(sampleOnce());
  });

  /* ---------- 供应商资质巡检（对齐后端 SupplierQualificationTask）：状态重算 + 过期/临期站内信 ---------- */
  const QUAL_EXPIRING_DAYS = 30;
  function scanSupplierQualification() {
    const today = U.fmtDate(new Date());
    const limit = U.fmtDate(Date.now() + QUAL_EXPIRING_DAYS * 86400e3);
    let expired = 0;
    let expiring = 0;
    for (const s of db.state.suppliers) {
      s.qualificationStatus = D.qualificationStatus(s, today);
      const expiry = D.earliestQualExpiry(s);
      if (!expiry) continue;
      const m = db.state.merchants.find((x) => x.id === s.merchantId);
      if (!m || !m.userId) continue;
      if (D.hasExpiredQualification(s, today)) {
        D.pushNotification(m.userId, 'SUPPLIER', '供应商资质已过期',
          `供应商「${s.name}」的资质已于 ${expiry} 到期，采购入库已被系统拦截；请尽快更新资质后恢复进货。`,
          '/merchant/suppliers', `SUPPLIER_QUAL:EXPIRED:${s.id}:${expiry}`);
        expired++;
      } else if (expiry <= limit) {
        const daysLeft = Math.round((new Date(`${expiry}T00:00:00+08:00`) - new Date(`${today}T00:00:00+08:00`)) / 86400e3);
        D.pushNotification(m.userId, 'SUPPLIER', '供应商资质即将到期',
          `供应商「${s.name}」的资质将于 ${expiry} 到期（剩余 ${daysLeft} 天），请提前更新，避免影响采购入库。`,
          '/merchant/suppliers', `SUPPLIER_QUAL:EXPIRING:${s.id}:${expiry}`);
        expiring++;
      }
    }
    if (expired || expiring) db.save();
    return { expired, expiring };
  }
  scanSupplierQualification();
  const qualScan = setInterval(scanSupplierQualification, 300000); // 演示环境 5 分钟一轮（后端为 6 小时）
  qualScan.unref();

  // 对齐后端 AdminConsoleController#scanSupplierQualification：手动触发一轮资质巡检
  app.post('/api/admin/supplier-qualification/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    const { expired, expiring } = scanSupplierQualification();
    ctx.ok(expired + expiring);
  });

  /* ---------- 库存预警巡检（对齐后端 StockScanTask）：低库存 + 两级效期预警，同档同类仅留一条待处理 ---------- */
  const STOCK_EXPIRING_DAYS = parseInt(process.env.STOCK_ALERT_EXPIRING_DAYS || '7', 10);
  // 竞品口径：到期前 48h（按天档）提醒一次、进入最后 24h 再升级提醒一次，
  // 并同时推给店长与总部——只有一档时"明天到期"和"还有 6 天到期"看起来一样急。
  const STOCK_URGENT_HOURS = Math.max(1, parseInt(process.env.STOCK_ALERT_URGENT_HOURS || '24', 10));
  const STOCK_SCAN_INTERVAL_MS = parseInt(process.env.STOCK_SCAN_INTERVAL_MS || '300000', 10);
  const hasPendingAlert = (productId, alertType) => db.state.stockAlerts.some(
    (a) => a.productId === productId && a.alertType === alertType && a.status === 'PENDING');

  function scanStockAlerts() {
    const todayStart = U.startOfDayOffset();
    let lowCreated = 0;
    let expiringCreated = 0;
    let urgentCreated = 0;
    for (const p of db.state.products) {
      if (p.status !== 1) continue;
      const stock = p.stock || 0;
      const threshold = !p.alertThreshold || p.alertThreshold < 1 ? 10 : p.alertThreshold;
      const pushAlert = (alertType, alertThreshold, remark) => db.state.stockAlerts.push({
        id: db.nextId('stockAlerts'), productId: p.id, alertType, alertThreshold, currentStock: stock,
        remark, status: 'PENDING', handledBy: null, handledAt: null, createdAt: U.fmt(Date.now())
      });
      if (stock <= threshold && !hasPendingAlert(p.id, 'LOW_STOCK')) {
        pushAlert('LOW_STOCK', threshold, '库存低于预警阈值');
        lowCreated++;
      }
      // 已过期商品不进临期预警（与后端 StockScanTask 的 !expiry.isBefore(today) 口径一致）
      if (p.expiryDate && !hasPendingAlert(p.id, 'EXPIRING')) {
        const daysLeft = Math.ceil((new Date(`${p.expiryDate}T00:00:00+08:00`).getTime() - todayStart) / U.DAY);
        if (daysLeft >= 0 && daysLeft <= STOCK_EXPIRING_DAYS) {
          pushAlert('EXPIRING', 0, daysLeft <= 0 ? '今日到期' : `距到期 ${daysLeft} 天`);
          expiringCreated++;
        }
      }
      // 第二档：距该日 23:59:59 不足 STOCK_URGENT_HOURS 小时 → 升级预警并推送店长与总部
      if (p.expiryDate && !hasPendingAlert(p.id, 'EXPIRING_URGENT')) {
        const endOfDay = new Date(`${p.expiryDate}T23:59:59+08:00`).getTime();
        const hoursLeft = Math.ceil((endOfDay - Date.now()) / 3600e3);
        if (hoursLeft > 0 && hoursLeft <= STOCK_URGENT_HOURS) {
          pushAlert('EXPIRING_URGENT', STOCK_URGENT_HOURS, `距到期不足 ${hoursLeft} 小时，请尽快折扣清仓或下架`);
          urgentCreated++;
          const merchant = db.state.merchants.find((x) => x.id === p.merchantId);
          if (merchant) {
            D.pushNotification(merchant.userId, 'STOCK', '商品即将到期（最后提醒）',
              `「${p.name}」距到期不足 ${hoursLeft} 小时，当前库存 ${stock} 件。`
              + `请在「库存预警」页选择折扣清仓或报损下架，逾期将由系统按过期报废处理。`,
              '/merchant/stock-alerts', `STOCK_URGENT:${p.id}`);
          }
          for (const admin of db.state.users.filter((u) => u.role === 'ADMIN')) {
            D.pushNotification(admin.id, 'STOCK', '平台提醒：有商品进入到期最后窗口',
              `「${p.name}」距到期不足 ${hoursLeft} 小时（商家 ${(merchant || {}).shopName || p.merchantId}），`
              + '逾期将计入该商家损耗。', '/admin/stock-alerts', `STOCK_URGENT_ADMIN:${p.id}`);
          }
        }
      }
    }
    if (lowCreated || expiringCreated || urgentCreated) db.save();
    return { lowCreated, expiringCreated, urgentCreated };
  }
  scanStockAlerts(); // 启动即扫一轮，与后端 @Scheduled fixedDelay 首轮立即执行一致
  const stockScan = setInterval(scanStockAlerts, STOCK_SCAN_INTERVAL_MS); // 与后端 stock.alert.scan-interval-ms 默认值一致
  stockScan.unref();

  // 手动触发一轮库存巡检（与冷链/SLA/对账的「立即执行」同一形态）：
  // 演示与回归都不该为了看一条预警去等 5 分钟定时窗口。
  app.post('/api/admin/stock-scan/run', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(scanStockAlerts());
  });

  /* ---------- 到期批次自动报废（对齐后端 ExpiryWriteOffTask）：已入库、已过期且仍有余量的批次 ---------- */
  function writeOffExpiredBatches() {
    const today = U.fmtDate(new Date());
    const nowStr = U.fmt(Date.now());
    let written = 0;
    for (const x of db.state.purchases) {
      if (x.status !== 'STOCKED' || !x.expiresAt) continue;
      const remaining = x.quantity - U.toInt(x.returnedQty, 0) - U.toInt(x.writtenOffQty, 0);
      if (remaining <= 0) continue;
      if (String(x.expiresAt).slice(0, 10) >= today) continue; // 严格早于今天才算过期
      const p = D.P(x.productId);
      if (!p) continue;
      // 与后端同口径：进行中的预售商品库存为预约占位，不参与自动报废
      if (db.state.presales.some((s) => s.productId === p.id && s.status === 1 && String(s.endTime) > nowStr)) continue;
      // 库存漂移保护：最多扣到 0，与后端 min(batchQty, stock) 一致
      const deduct = Math.min(remaining, p.stock || 0);
      if (deduct > 0) {
        D.pushStockLog(p, -deduct, 'EXPIRE', null,
          `批次到期自动报废：批次 ${x.batchNo || x.purchaseNo}，到期日 ${String(x.expiresAt).slice(0, 10)}`, null);
      }
      x.writtenOffQty = U.toInt(x.writtenOffQty, 0) + remaining;
      x.writtenOffAt = nowStr;
      // 商品级到期日随批次刷新（对齐后端 refreshProductExpiry）：取剩余在库批次的最早到期日，无则置空
      const batches = db.state.purchases.filter((y) => y.productId === p.id && y.status === 'STOCKED'
        && y.quantity - U.toInt(y.returnedQty, 0) - U.toInt(y.writtenOffQty, 0) > 0);
      const expiries = batches.filter((y) => y.expiresAt).map((y) => String(y.expiresAt).slice(0, 10)).sort();
      p.expiryDate = expiries.length ? expiries[0] : null;
      written++;
    }
    if (written) {
      db.save();
      scanStockAlerts(); // 报废后库存下降，立即复查低库存/临期预警（对齐后端 scanProduct）
    }
    return written;
  }

  // 对齐后端 AdminConsoleController#scanExpiryWriteOff：手动触发一轮到期报废
  app.post('/api/admin/expiry-writeoff/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(writeOffExpiredBatches());
  });

  // 对齐后端 ExpiryWriteOffTask @Scheduled：到期批次自动报废（演示 30 分钟一轮；种子到期日按天相对生成，安全）。
  // 启动不立即执行：保留刻意布置的过期批次供演示，交给周期触发；手动接口保留用于确定性回归。
  const writeOffTimer = setInterval(writeOffExpiredBatches, 30 * 60 * 1000);
  writeOffTimer.unref();

  /* ================= 库存预警 ================= */
  app.get('/api/stock-alerts', (ctx) => {
    const products = scopedProducts(ctx);
    const productIds = new Set(products.map((p) => p.id));
    let list = db.state.stockAlerts.filter((a) => productIds.has(a.productId));
    if (ctx.q('status')) list = list.filter((a) => a.status === ctx.q('status'));
    list = [...list].sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((a) => {
      const p = D.P(a.productId);
      const avg = D.avgDaily(a.productId, 14);
      const daysToStockout = avg > 0 ? U.round2((p ? p.stock : a.currentStock) / avg) : 999;
      const forecastDemand = Math.ceil(avg * 7);
      return {
        id: a.id, productId: a.productId, productName: p ? p.name : '', productImage: p ? p.mainImage : '',
        alertType: a.alertType, alertTypeText: ALERT_TYPE_TEXT[a.alertType] || a.alertType,
        remark: a.remark, alertThreshold: a.alertThreshold, currentStock: p ? p.stock : a.currentStock,
        status: a.status, statusText: a.status === 'PENDING' ? '待处理' : a.status === 'HANDLED' ? '已处理' : '已忽略',
        avgDaily: avg, daysToStockout, forecastDemand,
        stockoutHint: a.alertType === 'LOW_STOCK' && daysToStockout < 999 ? `⚠ 预计约 ${Math.ceil(daysToStockout)} 天后缺货` : null,
        // 持久化过的历史数据里 createdAt 可能是毫秒数，统一成与真实后端一致的日期串
        createdAt: typeof a.createdAt === 'number' ? U.fmt(a.createdAt) : a.createdAt
      };
    });
    ctx.ok(page);
  });

  app.post('/api/stock-alerts/:id/handle', (ctx) => {
    const products = scopedProducts(ctx);
    const productIds = new Set(products.map((p) => p.id));
    const a = db.state.stockAlerts.find((x) => x.id === Number(ctx.params.id) && productIds.has(x.productId));
    if (!a) throw biz('预警不存在或无权操作');
    if (a.status !== 'PENDING') throw biz('该预警已处理');
    a.status = 'HANDLED';
    a.handledAt = U.fmt(Date.now());
    a.handledBy = ctx.user.id;
    db.save();
    ctx.ok(null);
  });

  /** 补货建议核心计算（单商品查询与整店建议列表共用；ABC/ROP 口径与真实后端一致） */
  const computeRestockAdvice = (p, products) => {
    // ABC 分类（近 14 天销售额累计）
    const sales14 = products.map((x) => {
      const from = U.fmtDate(U.daysAgo(13));
      const rows = db.state.salesDaily.filter((r) => r.productId === x.id && r.statDate >= from);
      return { id: x.id, amount: rows.reduce((s, r) => s + r.amount, 0) };
    }).sort((a, b) => b.amount - a.amount);
    const totalAmt = sales14.reduce((s, x) => s + x.amount, 0) || 1;
    let acc = 0;
    let abc = 'C';
    for (const x of sales14) {
      acc += x.amount;
      const pct = acc / totalAmt;
      if (pct <= 0.7) { if (x.id === p.id) abc = 'A'; }
      else if (pct <= 0.9) { if (x.id === p.id && abc === 'C') abc = 'B'; }
      else { if (x.id === p.id && abc === 'C') abc = 'C'; }
    }
    const z = abc === 'A' ? 1.65 : abc === 'B' ? 1.28 : 1.04;
    // 近 14 天销量标准差
    const from = U.fmtDate(U.daysAgo(13));
    const qtys = [];
    for (let i = 13; i >= 0; i--) {
      const key = U.fmtDate(U.startOfDayOffset(U.daysAgo(i)));
      const row = db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === key);
      qtys.push(row ? row.qty : 0);
    }
    const mean = qtys.reduce((s, v) => s + v, 0) / qtys.length;
    const sigma = Math.sqrt(qtys.reduce((s, v) => s + (v - mean) ** 2, 0) / qtys.length);
    const avgDaily = U.round2(mean);
    const daysToStockout = avgDaily > 0 ? U.round2(p.stock / avgDaily) : 999;
    const shelfLeft = D.daysToExpiry(p);
    const safetyStock = Math.round(z * sigma * Math.sqrt(7));
    const rop = Math.round(avgDaily * 7 + safetyStock);
    const coverDays = Math.min(7 + 3, shelfLeft);
    const sellableInShelf = avgDaily * shelfLeft;
    let decision = 'NONE';
    let reason = '库存与动销匹配，暂无需操作';
    if (shelfLeft <= 2 || p.stock > sellableInShelf) {
      decision = 'DISCOUNT';
      reason = shelfLeft <= 2 ? `保质期仅剩 ${shelfLeft} 天，建议折扣清仓` : '库存已超保质期内可售量，建议折扣清仓';
    } else if (p.stock <= rop) {
      decision = 'RESTOCK';
      reason = `库存低于再订货点（ROP=${rop}），建议补货`;
    }
    const suggestQty = decision === 'RESTOCK' ? Math.max(0, Math.ceil(rop + avgDaily * coverDays - p.stock)) : 0;
    return {
      productId: p.id, productName: p.name, currentStock: p.stock, alertThreshold: p.alertThreshold,
      avgDaily, daysToStockout, shelfLeft, coverDays, abcLevel: abc, leadTimeDays: 7,
      safetyStock, rop, suggestQty, decision, decisionText: DECISION_TEXT[decision], reason
    };
  };

  app.get('/api/stock-alerts/restock-advice', (ctx) => {
    const products = scopedProducts(ctx);
    const productId = Number(ctx.q('productId'));
    const p = products.find((x) => x.id === productId);
    if (!p) throw biz('商品不存在或无权访问');
    ctx.ok(computeRestockAdvice(p, products));
  });

  /* 建议单价回退链：该商品最近一张带单价的采购单 → 商品成本价（都没有则 null，前端可手填） */
  const lastPurchasePrice = (pid) => {
    const last = db.state.purchases
      .filter((x) => x.productId === pid && x.unitPrice != null)
      .sort((x, y) => y.id - x.id)[0];
    return last ? last.unitPrice : null;
  };

  /* 智能补货建议列表（以销定采联动）：仅返回 RESTOCK 决策，附推荐供应商与建议单价 */
  /**
   * 供应商履约评分的采购行来源：只认「已入库」单。未到货的单还没产生任何履约事实，
   * 计入分母等于给一家什么都没交过货的供应商发 100 分/A 级——正是本模块想消掉的
   * 「新供应商一上来就被判满分」，只是换了个形式重演。
   * Java 侧同口径见 StockAlertServiceImpl#supplierCard（查询即过滤，两侧都在取数层拦）。
   */
  function supplierScoreRows(merchantId, today) {
    return SS.rowsFromPurchases(
      db.state.purchases.filter((x) => x.merchantId === merchantId && x.status === 'STOCKED'), today);
  }

  app.get('/api/stock-alerts/restock-suggestions', (ctx) => {
    const m = ctx.requireMerchant();
    const today = U.fmtDate(new Date());
    const products = db.state.products.filter((x) => x.merchantId === m.id);
    // 供应商履约评分（退货率 + 到货后过期报废率）：以前只看「历史合作次数」，
    // 一家总是发烂货的供应商照样被优先推荐——损耗数据没有反哺采购，闭环缺最后一跳。
    const card = SS.scorecard(
      supplierScoreRows(m.id, today),
      db.state.suppliers.filter((s) => s.merchantId === m.id)
    );
    const cardOf = (id) => card.find((r) => r.supplierId === Number(id)) || null;
    // 合作次数仅作次级排序键：先「值得推荐」，再评分高，再合作多
    const rank = (s) => (SS.recommendable(cardOf(s.id)) ? 0 : 1) * 1000
      - (cardOf(s.id) && cardOf(s.id).score != null ? cardOf(s.id).score : 50);
    const useCount = {};
    for (const x of db.state.purchases) {
      if (x.supplierId) useCount[x.supplierId] = (useCount[x.supplierId] || 0) + 1;
    }
    const suggestions = [];
    for (const p of products) {
      if (p.status !== 1) continue;
      const a = computeRestockAdvice(p, products);
      if (a.decision !== 'RESTOCK' || !(a.suggestQty > 0)) continue;
      // 供应商推荐：沿用该商品最近一张采购单的可用供应商；无历史/资质过期时
      // 自动推荐「履约评分最好且资质有效」的供应商，开箱即可一键生成（仍可手动改选）
      const last = db.state.purchases
        .filter((x) => x.productId === p.id && x.supplierId)
        .sort((x, y) => y.id - x.id)[0];
      const lastSupplier = last ? db.state.suppliers.find((s) => s.id === last.supplierId) : null;
      let sup = lastSupplier && !D.hasExpiredQualification(lastSupplier, today)
        && SS.recommendable(cardOf(lastSupplier.id)) ? lastSupplier : null;
      if (!sup) {
        const cands = db.state.suppliers
          .filter((s2) => s2.merchantId === m.id && !D.hasExpiredQualification(s2, today))
          .sort((x, y) => rank(x) - rank(y) || (useCount[y.id] || 0) - (useCount[x.id] || 0) || x.id - y.id);
        sup = cands[0] || null;
      }
      const row = sup ? cardOf(sup.id) : null;
      suggestions.push({
        ...a,
        unitPrice: lastPurchasePrice(p.id) != null ? lastPurchasePrice(p.id) : (p.costPrice != null ? p.costPrice : null),
        supplierId: sup ? sup.id : null,
        supplierName: sup ? sup.name : '待选供应商',
        supplierScore: row && row.score != null ? row.score : null,
        supplierGrade: row ? row.grade : null,
        supplierWarning: SS.warningOf(row)
      });
    }
    suggestions.sort((x, y) => (x.daysToStockout || 999) - (y.daysToStockout || 999));
    ctx.ok(suggestions.slice(0, 10));
  });

  /* 供应商履约评分表（损耗反哺上游：退货率 + 到货后过期报废率 → 评分与建议） */
  app.get('/api/merchant/suppliers/scorecard', (ctx) => {
    const m = ctx.requireMerchant();
    const today = U.fmtDate(new Date());
    const rows = SS.scorecard(
      supplierScoreRows(m.id, today),
      db.state.suppliers.filter((s) => s.merchantId === m.id)
    );
    ctx.ok(rows.map((r) => ({
      ...r,
      qualificationStatus: (() => {
        const s = db.state.suppliers.find((x) => x.id === r.supplierId);
        return s ? D.qualificationStatus(s) : null;
      })(),
      advice: r.noData ? '尚无采购记录，暂不参与考核'
        : r.watch ? '建议减少订单占比，或要求到货时提供采收时间与预冷记录'
        : '履约正常'
    })));
  });

  /* 按补货建议一键生成采购单（以销定采联动闭环） */
  app.post('/api/stock-alerts/restock-purchase', (ctx) => {
    const m = ctx.requireMerchant();
    const today = U.fmtDate(new Date());
    const products = db.state.products.filter((x) => x.merchantId === m.id);
    const p = products.find((x) => x.id === Number(ctx.body.productId));
    if (!p) throw biz('商品不存在或无权访问');
    const advice = computeRestockAdvice(p, products);
    let qty = U.toInt(ctx.body.quantity, 0);
    if (qty < 1) qty = advice.suggestQty > 0 ? advice.suggestQty : Math.max(1, (p.alertThreshold || 10) - (p.stock || 0));
    if (qty > 99999) throw biz('采购数量过大，请人工核对后再下单');
    // 供应商：前端可显式指定（必选）；未指定时沿用最近采购记录，但不回填资质已过期的供应商
    let supplierId = ctx.body.supplierId == null || ctx.body.supplierId === ''
      ? null : Number(ctx.body.supplierId);
    let supplierName = null;
    if (supplierId != null) {
      if (!Number.isFinite(supplierId) || supplierId <= 0) throw biz('供应商参数非法');
      const sp = db.state.suppliers.find((s) => s.id === supplierId && s.merchantId === m.id);
      if (!sp) throw biz('供应商不存在或不属于本店');
      if (D.hasExpiredQualification(sp, today)) {
        throw biz(`供应商「${sp.name}」资质已过期，无法生成采购单；请先在供应商档案更新营业执照/食品经营许可证有效期`);
      }
      supplierName = sp.name;
    } else {
      // 未显式指定：沿用最近采购记录，无历史/资质过期时自动推荐合作最多的合格供应商
      const last = db.state.purchases
        .filter((x) => x.productId === p.id && x.supplierId)
        .sort((x, y) => y.id - x.id)[0];
      const lastSupplier = last ? db.state.suppliers.find((s) => s.id === last.supplierId) : null;
      let sup = lastSupplier && !D.hasExpiredQualification(lastSupplier, today) ? lastSupplier : null;
      if (!sup) {
        const useCount = {};
        for (const x of db.state.purchases) {
          if (x.supplierId) useCount[x.supplierId] = (useCount[x.supplierId] || 0) + 1;
        }
        const cands = db.state.suppliers
          .filter((s2) => s2.merchantId === m.id && !D.hasExpiredQualification(s2, today))
          .sort((x, y) => (useCount[y.id] || 0) - (useCount[x.id] || 0) || x.id - y.id);
        sup = cands[0] || null;
      }
      if (sup) {
        supplierId = sup.id;
        supplierName = sup.name;
      }
    }
    const remark = `智能补货建议生成：${advice.decisionText}；${String(advice.reason || '').slice(0, 180)}`;
    // 单价：显式指定优先（手填）→ 最近采购单价 → 成本价；超上限拦截
    let unitPrice = ctx.body.unitPrice != null && Number(ctx.body.unitPrice) > 0 ? Number(ctx.body.unitPrice) : null;
    if (unitPrice == null) unitPrice = lastPurchasePrice(p.id);
    if (unitPrice == null) unitPrice = p.costPrice != null ? p.costPrice : null;
    if (unitPrice != null && unitPrice > 99999) throw biz('采购单价过大，请人工核对后再下单');
    const now = U.fmt(Date.now());
    const purchase = {
      id: db.nextId('purchases'), purchaseNo: `CG${Date.now()}${U.randCode(4)}`,
      merchantId: m.id, productId: p.id, quantity: qty,
      supplierId, supplier: supplierName, unitPrice,
      batchNo: null, producedAt: null, expiresAt: null,
      status: 'PENDING', remark, createdAt: now, stockedAt: null
    };
    db.state.purchases.push(purchase);
    db.save();
    // 与 merchant.js 的 purchaseVO 同口径的轻量输出
    ctx.ok({
      id: purchase.id, purchaseNo: purchase.purchaseNo, productId: p.id,
      productName: p.name, quantity: purchase.quantity, supplierId, supplier: supplierName,
      unitPrice: purchase.unitPrice, status: purchase.status, remark: purchase.remark,
      createdAt: purchase.createdAt
    });
  });

  /* ================= 图片上传 ================= */
  app.post('/api/upload/image', (ctx) => {
    const u = ctx.requireRole('MERCHANT', 'ADMIN');
    const file = ctx.files && ctx.files.file;
    if (!file) throw biz('请选择要上传的图片');
    const size = file.data.length;
    if (size > 5 * 1024 * 1024) throw biz('图片大小不能超过 5MB');
    const magic = file.data.subarray(0, 12);
    let ext = null;
    if (magic[0] === 0xff && magic[1] === 0xd8 && magic[2] === 0xff) ext = 'jpg';
    else if (magic[0] === 0x89 && magic[1] === 0x50 && magic[2] === 0x4e && magic[3] === 0x47) ext = 'png';
    else if (magic.toString('ascii', 0, 4) === 'RIFF' && magic.toString('ascii', 8, 12) === 'WEBP') ext = 'webp';
    if (!ext) throw biz('仅支持 JPG / PNG / WebP 格式的图片');
    const name = `p_${U.randHex(16)}.${ext}`;
    const dir = path.join(__dirname, '..', 'uploads', 'products');
    fs.mkdirSync(dir, { recursive: true });
    const target = path.join(dir, name);
    fs.writeFileSync(target, file.data);
    // 商品图硬校验：短边 < 600 放大展示会糊（与前端校验同阈值，防止绕过）
    const dim = imgsize.probe(target);
    if (!dim) {
      fs.unlinkSync(target);
      throw biz('无法解析图片尺寸，请更换图片');
    }
    if (Math.min(dim.width, dim.height) < 600) {
      fs.unlinkSync(target);
      throw biz(`图片尺寸 ${dim.width}×${dim.height}，短边不能小于 600px`);
    }
    ctx.ok(`/products/${name}`);
  });

  /* ================= 质检报告上传（图片 / PDF 原样存储，不裁剪成 1:1） ================= */
  app.post('/api/upload/report', (ctx) => {
    ctx.requireRole('MERCHANT', 'ADMIN');
    const file = ctx.files && ctx.files.file;
    if (!file) throw biz('请选择要上传的质检报告');
    const size = file.data.length;
    if (size > 5 * 1024 * 1024) throw biz('质检报告不能超过 5MB');
    const magic = file.data.subarray(0, 12);
    let ext = null;
    if (magic[0] === 0xff && magic[1] === 0xd8 && magic[2] === 0xff) ext = 'jpg';
    else if (magic[0] === 0x89 && magic[1] === 0x50 && magic[2] === 0x4e && magic[3] === 0x47) ext = 'png';
    else if (magic.toString('ascii', 0, 4) === 'RIFF' && magic.toString('ascii', 8, 12) === 'WEBP') ext = 'webp';
    else if (magic.toString('ascii', 0, 4) === '%PDF') ext = 'pdf';
    if (!ext) throw biz('仅支持 JPG / PNG / WebP / PDF 格式的质检报告');
    const name = `p_${U.randHex(16)}.${ext}`;
    const dir = path.join(__dirname, '..', 'uploads', 'products');
    fs.mkdirSync(dir, { recursive: true });
    const target = path.join(dir, name);
    fs.writeFileSync(target, file.data);
    ctx.ok(`/products/${name}`);
  });

  /* ================= AI 抠图（对齐后端 RemoveBgController）：返回透明底 PNG ================= */
  app.post('/api/upload/remove-bg', (ctx) => {
    ctx.requireRole('MERCHANT', 'ADMIN');
    const file = ctx.files && ctx.files.file;
    if (!file) throw biz('请选择要抠图的图片');
    if (file.data.length > 5 * 1024 * 1024) throw biz('图片大小不能超过 5MB');
    const magic = file.data.subarray(0, 12);
    const png = removebg.isPng(file.data);
    const jpg = magic[0] === 0xff && magic[1] === 0xd8 && magic[2] === 0xff;
    const webp = magic.toString('ascii', 0, 4) === 'RIFF' && magic.toString('ascii', 8, 12) === 'WEBP';
    if (!png && !jpg && !webp) throw biz('仅支持 JPG / PNG / WebP 格式的图片');
    if (!png) throw biz('演示镜像的 AI 抠图暂仅支持 PNG（零依赖像素解码）；JPG / WebP 请使用 Java 后端完整版');
    let out;
    try {
      out = removebg.toPngBuffer(file.data);
    } catch (e) {
      throw biz('图片解析失败，请更换 PNG 图片');
    }
    const name = `rb_${U.randHex(16)}.png`;
    const dir = path.join(__dirname, '..', 'uploads', 'products');
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, name), out);
    ctx.ok(`/products/${name}`);
  });

  /* ================= 内部告警分发（X-Alert-Token，须外部注入强令牌，缺省禁用） ================= */
  app.post('/api/internal/alerts/dispatch', async (ctx) => {
    // 安全约束（修复：原先硬编码默认令牌 + 公开白名单 → 匿名可伪造站内信/短信轰炸）：
    // 必须显式注入长度 ≥ 16 的 ALERT_INTERNAL_TOKEN，否则该内部通道视为未启用并直接拒绝。
    const expect = process.env.ALERT_INTERNAL_TOKEN;
    if (!expect || expect.length < 16) throw unauth('内部告警通道未启用');
    const token = ctx.req.headers['x-alert-token'];
    if (token !== expect) throw unauth('无效的告警令牌');
    const { eventKey, title, content, channels, userIds } = ctx.body || {};
    if (!title || !content) throw biz('缺少告警标题或内容');
    if (String(title).length > 100 || String(content).length > 1000) throw biz('告警标题/内容过长');
    const targets = Array.isArray(userIds) && userIds.length
      ? db.state.users.filter((u) => userIds.includes(u.id))
      : db.state.users.filter((u) => u.role === 'ADMIN');
    let dispatched = 0;
    for (const u of targets) {
      D.pushNotification(u.id, 'SYSTEM', String(title).slice(0, 100), String(content).slice(0, 1000), null, eventKey ? `ALERT:${eventKey}:${u.id}` : null);
      dispatched++;
    }
    // 邮件通道：configured SMTP 时真实发送；否则保持日志型 mock
    let emailSent = 0;
    const emailFailed = [];
    if (!channels || channels.includes('email')) {
      if (EMAIL.enabled()) {
        const raw = ctx.body.email ? [String(ctx.body.email)] : targets.map((u) => u.email);
        const recipients = raw.filter((v) => /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(String(v || '')));
        for (const to of recipients) {
          try {
            await EMAIL.send(to, `【鲜达生鲜】${String(title).slice(0, 100)}`,
              buildAlertEmail(title, content, ctx.body.link));
            emailSent++;
          } catch (e) {
            emailFailed.push({ to, error: String(e.message || e).slice(0, 120) });
            console.warn('[alert][email] 发送失败', to, e.message || e);
          }
        }
      } else {
        console.log(`[alert][email-mock] ${title} -> ${targets.map((u) => u.email).join(', ') || '(无接收人)'}`);
      }
    }
    console.log(`[alert] 已分发内部告警 ${dispatched} 条，eventKey=${eventKey || '(无)'}，操作方=${ctx.req.headers['x-forwarded-for'] || ctx.req.socket.remoteAddress || 'unknown'}`);
    ctx.ok({
      eventKey: eventKey || null, dispatched, channels: channels || ['inbox', 'email'],
      emailSent, emailFailed
    });
  });
};
