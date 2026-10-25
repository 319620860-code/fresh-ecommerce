'use strict';
/** 运营域：冷链温控 / 库存预警 / 图片上传 / 内部告警分发 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const { biz, unauth } = require('../lib/core');
const imgsize = require('../lib/imgsize');
const fs = require('fs');
const path = require('path');

const ZONES = ['COLD', 'FROZEN', 'NORMAL', 'AMBIENT'];
const ZONE_RANGE = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] };
const ALERT_TYPE_TEXT = { LOW_STOCK: '低库存', EXPIRING: '临期' };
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

  /* ---------- 周期采样（对齐 Spring @Scheduled mockSample）：每 60s 为冷链商品补一条合规采样 ---------- */
  function sampleOnce() {
    const cold = db.state.products.filter((p) => p.coldChainRequired === 1);
    const now = U.fmt(Date.now());
    for (const p of cold) db.state.temperatureRecords.push(zoneSample(p, now));
    // 在途采样：已发货冷链订单按订单/运单绑定温度记录（对齐后端 sampleInTransit）
    const inTransit = db.state.orders
      .filter((o) => o.status === 'SHIPPED' && o.deliveryType === 'COLD_CHAIN')
      .slice(0, 50);
    for (const o of inTransit) {
      if (!o.waybillNo) o.waybillNo = `CC${o.orderNo}`;
      const pids = db.state.orderItems.filter((i) => i.orderId === o.id).map((i) => i.productId);
      for (const pid of pids) {
        const p = cold.find((x) => x.id === pid);
        if (p) db.state.temperatureRecords.push(zoneSample(p, now, o.id, o.waybillNo));
      }
    }
    if (!cold.length) return;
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
  }
  // 启动即采一次：新实例首屏就能看到在途温度，不必等满一个周期
  sampleOnce();
  const sampler = setInterval(sampleOnce, 60000);
  sampler.unref(); // 测试进程可正常退出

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
        createdAt: a.createdAt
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

  /* 智能补货建议列表（以销定采联动）：仅返回 RESTOCK 决策，附推荐供应商与建议单价 */
  app.get('/api/stock-alerts/restock-suggestions', (ctx) => {
    const m = ctx.requireMerchant();
    const products = db.state.products.filter((x) => x.merchantId === m.id);
    const suggestions = [];
    for (const p of products) {
      if (p.status !== 1) continue;
      const a = computeRestockAdvice(p, products);
      if (a.decision !== 'RESTOCK' || !(a.suggestQty > 0)) continue;
      // 供应商沿用：该商品最近一张有供应商的采购单
      const last = db.state.purchases
        .filter((x) => x.productId === p.id && x.supplierId)
        .sort((x, y) => y.id - x.id)[0];
      suggestions.push({
        ...a,
        unitPrice: p.costPrice != null ? p.costPrice : null,
        supplierId: last ? last.supplierId : null,
        supplierName: last ? last.supplier : '待选供应商'
      });
    }
    suggestions.sort((x, y) => (x.daysToStockout || 999) - (y.daysToStockout || 999));
    ctx.ok(suggestions.slice(0, 10));
  });

  /* 按补货建议一键生成采购单（以销定采联动闭环） */
  app.post('/api/stock-alerts/restock-purchase', (ctx) => {
    const m = ctx.requireMerchant();
    const products = db.state.products.filter((x) => x.merchantId === m.id);
    const p = products.find((x) => x.id === Number(ctx.body.productId));
    if (!p) throw biz('商品不存在或无权访问');
    const advice = computeRestockAdvice(p, products);
    let qty = U.toInt(ctx.body.quantity, 0);
    if (qty < 1) qty = advice.suggestQty > 0 ? advice.suggestQty : Math.max(1, (p.alertThreshold || 10) - (p.stock || 0));
    if (qty > 99999) throw biz('采购数量过大，请人工核对后再下单');
    const last = db.state.purchases
      .filter((x) => x.productId === p.id && x.supplierId)
      .sort((x, y) => y.id - x.id)[0];
    const supplierId = last ? last.supplierId : null;
    const supplierName = last ? last.supplier : '待选供应商';
    const remark = `智能补货建议生成：${advice.decisionText}；${String(advice.reason || '').slice(0, 180)}`;
    const now = U.fmt(Date.now());
    const purchase = {
      id: db.nextId('purchases'), purchaseNo: `CG${Date.now()}${U.randCode(4)}`,
      merchantId: m.id, productId: p.id, quantity: qty,
      supplierId, supplier: supplierName, unitPrice: p.costPrice != null ? p.costPrice : null,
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

  /* ================= 内部告警分发（X-Alert-Token，须外部注入强令牌，缺省禁用） ================= */
  app.post('/api/internal/alerts/dispatch', (ctx) => {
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
    // 邮件通道（演示环境为 mock provider，记录日志）
    if (!channels || channels.includes('email')) {
      console.log(`[alert][email-mock] ${title} -> ${targets.map((u) => u.email).join(', ') || '(无接收人)'}`);
    }
    console.log(`[alert] 已分发内部告警 ${dispatched} 条，eventKey=${eventKey || '(无)'}，操作方=${ctx.req.headers['x-forwarded-for'] || ctx.req.socket.remoteAddress || 'unknown'}`);
    ctx.ok({ eventKey: eventKey || null, dispatched, channels: channels || ['inbox', 'email'] });
  });
};
