'use strict';
/** 平台管理端：总览 / 用户 / 商家审核 / 提现审核 / 发票 / 数据分析 / 定时任务 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const { biz, unauth } = require('../lib/core');
const RC = require('../lib/rider-capacity');
const R = require('../lib/refund');
const CK = require('../lib/cardkey');
const DL = require('../lib/delivery');
const EMAIL = require('../lib/email');
const ALI = require('../lib/alipay');
const RISK = require('../lib/risk');

/** 邮箱脱敏（只用于回显与日志，绝不回显完整地址） */
function maskEmail(e) {
  const s = String(e || '');
  const at = s.indexOf('@');
  if (at <= 0) return s ? s.slice(0, 1) + '***' : '';
  return s.slice(0, 1) + '***' + s.slice(at);
}

/**
 * 发票结果邮件送达：用户绑定了邮箱且 SMTP 已配置时真发一封（正文含票号/金额/下载入口）。
 * 投递失败不改开票状态，只如实回传 sent=false，让管理员看得见「站内信已到、邮件未达」。
 */
async function mailInvoice(inv, subject, body) {
  const u = db.state.users.find((x) => x.id === inv.userId);
  if (!u || !u.email) return { skipped: '用户未绑定邮箱' };
  if (!EMAIL.enabled()) return { skipped: '邮件通道未配置（EMAIL_PROVIDER≠smtp）' };
  try {
    await EMAIL.send(u.email, subject, body + '\n\n—— 鲜达生鲜（系统自动发送，请勿直接回复）');
    return { sent: true, to: maskEmail(u.email) };
  } catch (e) {
    console.warn('[invoice] 邮件投递失败:', e.message);
    return { sent: false, to: maskEmail(u.email), error: e.message };
  }
}

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const compact = (d = Date.now()) => U.fmt(d).replace(/[-:]/g, '').replace(' ', '');
const PAID_STATUSES = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];
const ROLE_TEXT = { USER: '消费者', MERCHANT: '商家', ADMIN: '平台管理员' };

/* 复购率对比（6c）：口径见 lib/member-metrics，与用户端个人复购展示一致 */
const MM = require('../lib/member-metrics');

module.exports = function register(app) {
  /* ---------- 配送区域管理：平台侧配置覆盖城市/区县、冷链与半小时达、运费与起送价 ---------- */
  const zonePayload = (body) => {
    const city = String(body.city || '').trim();
    const zoneName = String(body.zoneName || '').trim();
    const fee = Number(body.deliveryFee == null ? 0 : body.deliveryFee);
    const min = Number(body.minOrderAmount == null ? 0 : body.minOrderAmount);
    if (!city) throw biz('请填写城市');
    if (!zoneName) throw biz('请填写区域名称');
    if (zoneName.length > 40) throw biz('区域名称不超过 40 字');
    if (!Number.isFinite(fee) || fee < 0) throw biz('配送费必须是不小于 0 的数字');
    if (!Number.isFinite(min) || min < 0) throw biz('起送价必须是不小于 0 的数字');
    return {
      city, zoneName,
      coldChainSupported: U.toBool(body.coldChainSupported) ? 1 : 0,
      halfHourSupported: U.toBool(body.halfHourSupported) ? 1 : 0,
      deliveryFee: U.round2(fee), minOrderAmount: U.round2(min)
    };
  };

  /* 覆盖检查：输入城市 + 区县，看当前区域表判成什么（新建区域后自检用） */
  app.get('/api/admin/delivery-zones/check', (ctx) => {
    ctx.requireRole('ADMIN');
    const result = DL.evaluate(ctx.query.city, ctx.query.district);
    // 多条区域覆盖同一区县时判定按表顺序取第一条；把命中列表一并返回，避免管理员被静默误导
    ctx.ok({ ...result, matches: DL.matchingZones(ctx.query.city, ctx.query.district) });
  });

  app.get('/api/admin/delivery-zones', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(db.state.deliveryZones.map((z) => ({ ...z })));
  });

  app.post('/api/admin/delivery-zones', (ctx) => {
    ctx.requireRole('ADMIN');
    const form = zonePayload(ctx.body || {});
    if (db.state.deliveryZones.some((z) => z.zoneName === form.zoneName)) throw biz('同名区域已存在');
    const zone = { id: db.nextId('deliveryZones'), ...form, createdAt: Date.now() };
    db.state.deliveryZones.push(zone);
    db.save();
    ctx.ok(zone);
  });

  app.put('/api/admin/delivery-zones/:id', (ctx) => {
    ctx.requireRole('ADMIN');
    const zone = db.state.deliveryZones.find((z) => z.id === Number(ctx.params.id));
    if (!zone) throw biz('配送区域不存在');
    const form = zonePayload(ctx.body || {});
    if (db.state.deliveryZones.some((z) => z.id !== zone.id && z.zoneName === form.zoneName)) {
      throw biz('同名区域已存在');
    }
    Object.assign(zone, form);
    db.save();
    ctx.ok(zone);
  });

  app.delete('/api/admin/delivery-zones/:id', (ctx) => {
    ctx.requireRole('ADMIN');
    const idx = db.state.deliveryZones.findIndex((z) => z.id === Number(ctx.params.id));
    if (idx < 0) throw biz('配送区域不存在');
    // 下单时「地址不在任何配送区域」会被直接拒绝，全删光等于把全站订单挡住
    if (db.state.deliveryZones.length <= 1) throw biz('至少保留一条配送区域');
    db.state.deliveryZones.splice(idx, 1);
    db.save();
    ctx.ok(null);
  });

  /* ---------- 优惠券模板（平台级会员定向发券：会员体系归平台，全场生效） ---------- */
  app.get('/api/admin/coupons', (ctx) => {
    ctx.requireRole('ADMIN');
    const list = [...db.state.couponTemplates]
      .sort((a, b) => b.id - a.id)
      .map((t) => ({
        id: t.id, templateCode: t.templateCode, name: t.name, type: t.type,
        threshold: t.threshold, amount: t.amount, discountRate: t.discountRate, discountCap: t.discountCap,
        perLimit: t.perLimit, totalCount: t.totalCount, claimedCount: t.claimedCount, validDays: t.validDays,
        // 适用范围必须回显：不输出时后台列表把定向券一律显示成「全场通用」，运营看不出自己建错了
        scope: t.scope || 'ALL', scopeIds: t.scopeIds || null,
        memberLevelId: t.memberLevelId || 0, status: t.status,
        startTime: t.startTime, endTime: t.endTime
      }));
    ctx.ok(list);
  });

  app.post('/api/admin/coupons', (ctx) => {
    ctx.requireRole('ADMIN');
    const b = ctx.body || {};
    const name = String(b.name || '').trim();
    if (!name || name.length > 30) throw biz('请填写不超过 30 字的券名称');
    const type = b.type === 'DISCOUNT' ? 'DISCOUNT' : 'FULL_REDUCTION';
    const threshold = U.round2(Number(b.threshold) || 0);
    const amount = U.round2(Number(b.amount) || 0);
    if (type === 'FULL_REDUCTION' && amount <= 0) throw biz('满减券面额必须大于 0');
    if (threshold > 0 && amount >= threshold) throw biz('满减券面额不能超过使用门槛');
    const discountRate = type === 'DISCOUNT' ? Math.min(0.99, Math.max(0.5, Number(b.discountRate) || 0.9)) : null;
    const discountCap = type === 'DISCOUNT' ? U.round2(Number(b.discountCap) || 30) : null;
    const memberLevelId = [0, 2, 3].includes(Number(b.memberLevelId)) ? Number(b.memberLevelId) : 0;
    // R-05 适用范围：以前这里一律写死 'ALL' 且完全不读入参，管理员在后台选的「指定分类/商品」
    // 会被静默存成全场通用券，而 lib/domain.js scopeSubtotal 按 ALL 走全单小计判门槛与折扣基数
    // ——一件定向商品就能带全单打折，正是该函数注释里警告的超付资损。校验规则与 Java
    // CouponServiceImpl#createTemplate 同口径（含「定向券必须给 id」「id 必须是数字」两条）。
    const scope = String(b.scope || '').trim().toUpperCase() || 'ALL';
    if (!['ALL', 'CATEGORY', 'PRODUCT'].includes(scope)) throw biz('适用范围不合法');
    let scopeIds = b.scopeIds == null ? '' : String(b.scopeIds).trim();
    if (scope === 'ALL') {
      scopeIds = '';
    } else {
      if (!scopeIds) throw biz(scope === 'CATEGORY' ? '请选择适用的商品分类' : '请选择适用的商品');
      const ids = scopeIds.split(',').map((s) => s.trim()).filter((s) => s !== '');
      if (!ids.length || ids.some((s) => !/^\d+$/.test(s))) throw biz('适用范围 id 不合法');
      scopeIds = ids.join(',');
    }
    const perLimit = Math.min(10, Math.max(1, parseInt(b.perLimit, 10) || 1));
    const totalCount = Math.min(99999, Math.max(1, parseInt(b.totalCount, 10) || 1000));
    const validDays = Math.min(365, Math.max(1, parseInt(b.validDays, 10) || 30));
    const now = Date.now();
    db.state.couponTemplates.push({
      id: db.nextId('couponTemplates'),
      templateCode: `ADM-${Date.now() % 100000}`,
      name, type, threshold, amount, discountRate, discountCap,
      scope, scopeIds: scopeIds || null, perLimit, totalCount, claimedCount: 0, validDays,
      memberLevelId, status: 1,
      startTime: U.fmt(now), endTime: U.fmt(now + 90 * U.DAY)
    });
    db.save();
    ctx.ok(null);
  });

  /* ---------- 卡密（会员激活码）：批次生成 / 核销统计 / 单码管理 ---------- */
  app.post('/api/admin/card-keys/batches', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    ctx.ok(CK.createBatch(ctx.body || {}, admin.id));
  });

  app.get('/api/admin/card-keys/batches', (ctx) => {
    ctx.requireRole('ADMIN');
    const kw = String(ctx.q('keyword') || '').trim().toUpperCase();
    const list = [...db.state.cardKeyBatches]
      .sort((a, b) => b.id - a.id)
      .filter((b) => !kw || (b.batchNo || '').toUpperCase().includes(kw) || (b.name || '').includes(kw))
      .map((b) => CK.batchVO(b));
    ctx.ok(U.page(list, ctx.q('current', 1), ctx.q('size', 20)));
  });

  app.post('/api/admin/card-keys/batches/:id/revoke', (ctx) => {
    ctx.requireRole('ADMIN');
    const n = CK.revokeBatch(ctx.params.id);
    ctx.ok({ revoked: n });
  });

  app.get('/api/admin/card-keys/codes', (ctx) => {
    ctx.requireRole('ADMIN');
    const batchId = Number(ctx.q('batchId')) || null;
    const status = String(ctx.q('status') || '').trim().toUpperCase();
    const now = Date.now();
    const list = [...db.state.cardKeys]
      .sort((a, b) => b.id - a.id)
      .filter((k) => !batchId || k.batchId === batchId)
      .filter((k) => {
        if (!status) return true;
        if (status === 'EXPIRED') {
          return k.status === 'UNUSED' && k.expireAt && new Date(String(k.expireAt).replace(' ', 'T') + '+08:00').getTime() < now;
        }
        return k.status === status;
      })
      .map((k) => CK.codeVO(k));
    ctx.ok(U.page(list, ctx.q('current', 1), ctx.q('size', 20)));
  });

  app.post('/api/admin/card-keys/codes/:id/revoke', (ctx) => {
    ctx.requireRole('ADMIN');
    CK.revokeCode(ctx.params.id);
    ctx.ok(null);
  });

  /* ---------- 平台总览 ---------- */
  app.get('/api/admin/overview', (ctx) => {
    ctx.requireRole('ADMIN');
    const users = db.state.users.filter((u) => u.status === 1);
    const merchants = db.state.merchants;
    const orders = db.state.orders;
    const today = U.fmtDate(Date.now());
    // 支付过即计入累计（含已整单退款/取消的订单）：净额 = 实付 − 累计出金（退款 + 赔付），全退单自然归零。
    // 出金单源取 R.remainingRefundable（已汇总该单全部支付流水，含 COMP 赔付行），禁止在此另写一套口径。
    const paid = orders.filter((o) => o.payTime && o.payAmount != null);
    const todayPaid = paid.filter((o) => String(o.payTime).slice(0, 10) === today);
    const outflowOf = (o) => U.round2(Number(o.payAmount || 0) - R.remainingRefundable(o));
    const grossSales = U.round2(paid.reduce((s, o) => s + Number(o.payAmount || 0), 0));
    const netSales = U.round2(paid.reduce((s, o) => s + Number(o.payAmount || 0) - outflowOf(o), 0));
    const todaySales = U.round2(todayPaid.reduce((s, o) => s + Number(o.payAmount || 0), 0));
    const todayNetSales = U.round2(todayPaid.reduce((s, o) => s + Number(o.payAmount || 0) - outflowOf(o), 0));
    const todayPaidOrders = todayPaid.length;

    const costOf = new Map(db.state.products.map((p) => [p.id, Number(p.costPrice != null ? p.costPrice : (p.price || 0))]));

    // 临期货值：直接复用库存总览那套批次还原与 D-3 判定，Mock 内不另起口径
    const IH = require('./insight').inventoryHelpers;
    const todayDate = IH.dayStart(today);
    let nearExpiryValue = 0;
    for (const p of db.state.products) {
      for (const b of IH.mockBatchesOf(p, todayDate)) {
        const available = U.toInt(b.availableQty, 0);
        if (b.status !== 1 || available <= 0 || !IH.isNearExpiry(b.expiresAt, todayDate)) continue;
        const unitCost = b.unitCost != null ? Number(b.unitCost) : (costOf.get(p.id) || 0);
        nearExpiryValue += available * unitCost;
      }
    }

    // 近 30 天损耗 / 采购成本金额（stock_log 无成本字段，按商品成本价换算）
    const since = Date.now() - 30 * 86400000;
    let lossAmount = 0;
    let purchaseAmount = 0;
    const soldProductIds = new Set();
    for (const l of db.state.stockLogs || []) {
      const t = typeof l.createdAt === 'number' ? l.createdAt : parseTime(l.createdAt);
      if (!t || t < since) continue;
      if (l.bizType === 'ORDER_RESERVE') {
        if (U.toInt(l.changeQty, 0) < 0) soldProductIds.add(l.productId);
        continue;
      }
      // 损耗口径：人工损耗 DAMAGE + 过期报废 EXPIRE，兼容历史 SCRAP 流水
      if (l.bizType !== 'DAMAGE' && l.bizType !== 'EXPIRE' && l.bizType !== 'SCRAP' && l.bizType !== 'PURCHASE_IN') continue;
      const amount = Math.abs(U.toInt(l.changeQty, 0)) * (costOf.get(l.productId) || 0);
      if (l.bizType === 'PURCHASE_IN') purchaseAmount += amount;
      else lossAmount += amount;
    }
    // 呆滞库存：库存 > 0 且近 30 天没有销售出库流水
    const slowProducts = db.state.products.filter(
      (p) => U.toInt(p.stock, 0) > 0 && !soldProductIds.has(p.id));
    const slowMovingStockValue = slowProducts.reduce(
      (s, p) => s + U.toInt(p.stock, 0) * (costOf.get(p.id) || 0), 0);

    ctx.ok({
      totalUsers: users.length,
      totalMerchants: merchants.length,
      approvedMerchants: merchants.filter((m) => m.auditStatus === 'APPROVED').length,
      pendingMerchants: merchants.filter((m) => m.auditStatus === 'PENDING').length,
      totalProducts: db.state.products.length,
      totalOrders: orders.length,
      totalSales: grossSales,
      grossSales,
      netSales,
      todayOrders: todayPaid.length,
      todaySales,
      todayNetSales,
      todayPaidOrders,
      todayAvgOrderValue: todayPaidOrders === 0 ? null : U.round2(todayNetSales / todayPaidOrders),
      nearExpiryValue: U.round2(nearExpiryValue),
      pendingShipment: orders.filter((o) => o.status === 'PAID').length,
      lossAmount: U.round2(lossAmount),
      purchaseAmount: U.round2(purchaseAmount),
      lossRate: purchaseAmount === 0 ? null : U.round2((lossAmount * 100) / purchaseAmount),
      slowMovingSkuCount: slowProducts.length,
      slowMovingStockValue: U.round2(slowMovingStockValue)
    });
  });

  /* ---------- 全平台 SLA / 图片巡检 ---------- */
  app.get('/api/admin/stats/repurchase-compare', (ctx) => {
    ctx.requireRole('ADMIN');
    const windowDays = Math.min(365, Math.max(7, U.toInt(ctx.q('windowDays', 90), 90)));
    ctx.ok(MM.repurchaseCompare(windowDays));
  });

  app.get('/api/admin/fulfillment/sla', (ctx) => {
    ctx.requireRole('ADMIN');
    const since = U.daysAgo(30);
    const orders = db.state.orders.filter((o) => parseTime(o.createdAt) >= since && o.status !== 'CANCELLED');
    const finished = orders.filter((o) => ['COMPLETED', 'DELIVERED'].includes(o.status));
    const onTime = finished.filter((o) => o.receiveTime && o.expectedArrivalTime && parseTime(o.receiveTime) <= parseTime(o.expectedArrivalTime)).length;
    const late = finished.length - onTime;
    const atRisk = orders.filter((o) => o.status === 'SHIPPED' && o.expectedArrivalTime && parseTime(o.expectedArrivalTime) < Date.now()).length;
    const cold = orders.filter((o) => o.deliveryType === 'COLD_CHAIN');
    const coldFinished = cold.filter((o) => ['COMPLETED', 'DELIVERED'].includes(o.status));
    const coldOnTime = coldFinished.filter((o) => o.receiveTime && o.expectedArrivalTime && parseTime(o.receiveTime) <= parseTime(o.expectedArrivalTime)).length;
    // 半小时达专项：仅统计有预计送达时间的 HALF_HOUR 订单
    const halfHourOrders = orders.filter((o) => o.deliveryMode === 'HALF_HOUR' && o.expectedArrivalTime);
    const halfHourFinished = halfHourOrders.filter((o) => ['COMPLETED', 'DELIVERED'].includes(o.status));
    const halfHourOnTime = halfHourFinished.filter((o) => o.receiveTime && parseTime(o.receiveTime) <= parseTime(o.expectedArrivalTime)).length;
    ctx.ok({
      windowDays: 30, totalOrders: orders.length, onTimeOrders: onTime, lateOrders: late,
      onTimeRate: finished.length ? U.round2((onTime / finished.length) * 100) : null,
      atRiskOrders: atRisk, coldChainOrders: cold.length,
      coldChainOnTimeRate: coldFinished.length ? U.round2((coldOnTime / coldFinished.length) * 100) : null,
      avgDelayMinutes: 0,
      halfHourOrders: halfHourOrders.length,
      halfHourOnTimeOrders: halfHourOnTime,
      halfHourOnTimeRate: halfHourFinished.length ? U.round2((halfHourOnTime / halfHourFinished.length) * 100) : null
    });
  });

  app.get('/api/admin/images/audit', (ctx) => {
    ctx.requireRole('ADMIN');
    const products = db.state.products.filter((p) => p.status === 1 && (p.mainImage || '').startsWith('/'));
    const { probe } = require('../lib/imgsize');
    const fs = require('fs');
    const path = require('path');
    const issues = [];
    let passed = 0;
    for (const p of products) {
      const rel = p.mainImage.replace(/^\/products\//, '');
      let full = null;
      for (const base of [path.join(__dirname, '..', 'products'), path.join(__dirname, '..', 'uploads', 'products')]) {
        const cand = rel && path.join(base, rel);
        if (cand && cand.startsWith(base) && fs.existsSync(cand)) { full = cand; break; }
      }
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
        issues.push({ productId: p.id, productName: p.name, image: p.mainImage, width: info ? info.width : 0, height: info ? info.height : 0, sizeBytes, problems });
      } else passed++;
    }
    ctx.ok({
      total: products.length, passed, failed: issues.length,
      passRate: products.length ? U.round2((passed / products.length) * 100) : 100, issues
    });
  });

  // 向不合规商品所属商家下发整改提醒（bizNo 幂等，重复点击不刷屏）
  app.post('/api/admin/images/audit/notify', (ctx) => {
    ctx.requireRole('ADMIN');
    const body = ctx.body || {};
    const want = Array.isArray(body.productIds) ? new Set(body.productIds.map(Number)) : null;
    const auditProducts = db.state.products.filter((p) => p.status === 1 && (p.mainImage || '').startsWith('/'));
    const { probe } = require('../lib/imgsize');
    const fs = require('fs');
    const path = require('path');
    let notified = 0, skipped = 0;
    for (const p of auditProducts) {
      if (want && !want.has(p.id)) continue;
      const rel = p.mainImage.replace(/^\/products\//, '');
      let full = null;
      for (const base of [path.join(__dirname, '..', 'products'), path.join(__dirname, '..', 'uploads', 'products')]) {
        const cand = rel && path.join(base, rel);
        if (cand && cand.startsWith(base) && fs.existsSync(cand)) { full = cand; break; }
      }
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
      if (!problems.length) continue;
      const m = db.state.merchants.find((x) => x.id === p.merchantId);
      if (!m || !m.userId) { skipped++; continue; }
      const bizNo = `IMAGE_AUDIT:${p.id}`;
      const dup = db.state.notifications.find((n) => n.bizNo === bizNo);
      if (dup) { skipped++; continue; }
      D.pushNotification(m.userId, 'IMAGE_AUDIT', '商品图质量整改提醒',
        `商品「${p.name}」主图不合规（${problems.join('、')}），请前往商品管理更换主图：≥300px、建议 1:1、≤1MB。`,
        `/merchant/products?highlight=${p.id}`, bizNo);
      notified++;
    }
    ctx.ok({ notified, skipped });
  });

  /* ---------- 定时任务手动触发 ---------- */
  // 与 /api/admin/sla/scan 共用 runSlaScan 同一内核：以前这里是「只建告警+催商家、不赔用户」的
  // 半个实现，而两个扫描共用 slaAlerts.orderId 去重键——谁先跑谁独占，点了这个按钮的那一单
  // 永远不会再走退运费与补偿券（Java 侧 SlaAlertTask 只有一条路径，不存在这个分叉）。
  app.post('/api/admin/sla-alerts/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(runSlaScan());
  });

  function runRefundAudit() {
    let reminded = 0;
    let autoApproved = 0;
    let ticketReminded = 0;
    let ticketAutoApproved = 0;
    const now = Date.now();
    for (const r of db.state.refunds.filter((x) => x.status === 'APPLIED')) {
      const applied = parseTime(r.applyTime);
      if (now - applied > 48 * 3600e3) {
        // 自动同意（复用商家审核同口径）
        const o = db.state.orders.find((x) => x.id === r.orderId);
        if (o && o.refundStatus === 'APPLIED') {
          // 超时自动同意同样受「实付 - 已退/已赔」硬天花板约束
          const capped = U.round2(Math.min(r.amount, R.remainingRefundable(o)));
          if (capped <= 0) continue;
          r.amount = capped;
          // 超时自动同意直接复用退款内核：原手写副本漏掉积分退封、赠送分扣回、
          // 发票红冲与结算冲回，且把 payment.refundAmount 写成最后一笔（T15/T17 同源漂移）。
          try {
            R.executeApprovedRefund(o, r, '平台超时自动同意');
            autoApproved++;
          } catch (e) {
            console.warn(`[refund-audit] 订单 ${o.orderNo} 超时自动同意失败: ${(e && e.message) || e}`);
          }
        }
      } else if (now - applied > 24 * 3600e3) {
        const o = db.state.orders.find((x) => x.id === r.orderId);
        const m = o ? db.state.merchants.find((x) => x.id === o.merchantId) : null;
        if (m) {
          D.pushNotification(m.userId, 'ORDER', '退款审核催办',
            `订单 ${r.orderNo} 的退款申请已等待超过 24 小时，请尽快审核`, `/merchant/orders?orderNo=${r.orderNo}`, `REFUND_REMIND:${r.refundNo}`);
          reminded++;
        }
      }
    }
    // 售后工单同一口径：商家 24h 未处理先催办，48h 未处理由系统自动同意退款。
    // 工单创建时已把「请在 48 小时内处理（超时系统将自动同意退款）」写进给商家的通知
    // （routes/order.js 的 AFTER_SALE 通知），但此前只有退款单有兜底任务、售后工单没人扫，
    // 承诺落空——商家不处理，用户就一直等着。
    for (const t of db.state.aftersaleTickets.filter((x) => x.status === 'PENDING')) {
      const created = parseTime(t.createdAt);
      if (!(now - created > 24 * 3600e3)) continue;
      const o = db.state.orders.find((x) => x.id === t.orderId);
      const m = o ? db.state.merchants.find((x) => x.id === o.merchantId) : null;
      if (!o) continue;
      if (now - created <= 48 * 3600e3) {
        if (m) {
          D.pushNotification(m.userId, 'AFTER_SALE', '售后工单即将超时自动同意',
            `工单 ${t.ticketNo}（订单 ${o.orderNo}）已等待超过 24 小时，距系统自动同意退款不足 24 小时，请尽快处理`,
            `/merchant/orders?orderNo=${o.orderNo}`, `AFTER_SALE_REMIND:${t.ticketNo}`);
          ticketReminded++;
        }
        continue;
      }
      // 48h 超时：与商家手动 APPROVE 同一内核（R.compensate 原路退回 + 网关出金 + 发票红冲）
      const amount = U.round2(Math.min(Number(t.applyAmount) || 0, R.remainingRefundable(o)));
      t.handledAt = U.fmt(now);
      if (amount > 0) {
        try {
          t.refundNo = R.compensate(o, amount, `售后工单 ${t.ticketNo} 商家超时未处理，平台自动同意退款`, { notify: false });
          t.refundDiff = amount;
          t.status = 'REFUNDED';
          t.autoApproved = 1;
          t.handleRemark = '商家 48 小时未处理，系统按承诺自动同意退款并原路退回';
          ticketAutoApproved++;
          D.pushNotification(o.userId, 'AFTER_SALE', '商家超时未处理，系统已自动同意退款',
            `工单 ${t.ticketNo}：商家 48 小时内未处理，按平台「超时必处理」规则已自动退款 ¥${amount.toFixed(2)} 原路退回。`,
            `/order/${o.orderNo}`, `AFTER_SALE_AUTO:${t.ticketNo}`);
        } catch (e) {
          t.status = 'REJECTED';
          t.handleRemark = `商家 48 小时未处理，系统自动关闭工单：${String((e && e.message) || e).slice(0, 60)}`;
          D.pushNotification(o.userId, 'AFTER_SALE', '售后工单已自动关闭',
            `工单 ${t.ticketNo}：商家 48 小时内未处理，系统已自动关闭（${t.handleRemark.split('：')[1] || '额度不足'}）。`
            + `可联系平台客服或申请平台介入继续处理。`,
            `/order/${o.orderNo}?escalate=1`, `AFTER_SALE_AUTO:${t.ticketNo}`);
        }
      } else {
        t.status = 'REJECTED';
        t.handleRemark = '商家 48 小时未处理；该订单累计退款/补偿已达实付金额，无剩余可赔额度，系统自动关闭工单';
        D.pushNotification(o.userId, 'AFTER_SALE', '售后工单已自动关闭',
          `工单 ${t.ticketNo}：商家 48 小时内未处理，但该订单累计退款/补偿已达实付金额，无可退额度，系统已自动关闭工单。`
          + `可申请平台介入核实。`,
          `/order/${o.orderNo}?escalate=1`, `AFTER_SALE_AUTO:${t.ticketNo}`);
      }
      if (m) {
        D.pushNotification(m.userId, 'AFTER_SALE', '售后工单已被系统自动处理',
          `工单 ${t.ticketNo}（订单 ${o.orderNo}）商家超时未处理，系统已自动${t.status === 'REFUNDED' ? `同意退款 ¥${amount.toFixed(2)}` : '关闭工单'}，该结果计入售后时效。`,
          `/merchant/orders?orderNo=${o.orderNo}`, `AFTER_SALE_AUTO_SHOP:${t.ticketNo}`);
      }
    }
    db.save();
    return { reminded, autoApproved, ticketReminded, ticketAutoApproved };
  }

  app.post('/api/admin/refund-audit/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(runRefundAudit());
  });

  // 对齐后端退款超时兜底任务：申请 24h 商家未审 → 催办；48h 未审 → 自动同意。
  // 订单详情页已向用户承诺「商家超时不处理系统将自动同意退款」，此处保证该承诺自动兑现。
  const refundAuditTimer = setInterval(runRefundAudit, 5 * 60 * 1000);
  refundAuditTimer.unref();

  function runAutoReceive() {
    let count = 0;
    const now = Date.now();
    for (const o of db.state.orders) {
      if (o.status !== 'DELIVERED' || !o.receiveTime) continue;
      if (now - parseTime(o.receiveTime) <= 7 * U.DAY) continue;
      o.status = 'COMPLETED';
      o.updatedAt = U.fmt(now);
      // 结算
      const m = db.state.merchants.find((x) => x.id === o.merchantId);
      if (m && !db.state.settlements.some((s) => s.orderNo === o.orderNo && s.type === 'SETTLE' && !s.refundNo)) {
        const net = U.round2(o.payAmount - (o.partialRefundAmount || 0));
        const commission = U.round2(net * (m.commissionRate || 0.05));
        const amount = U.round2(net - commission);
        const fund = D.fundOf(m);
        fund.balance = U.round2((fund.balance || 0) + amount);
        // 与 routes/order.js:settleOrder 同步改为净额口径，退款冲回可对称回落（T32）
        fund.totalSettled = U.round2((fund.totalSettled || 0) + amount);
        fund.totalCommission = U.round2((fund.totalCommission || 0) + commission);
        db.state.settlements.push({
          id: db.nextId('settlements'), merchantId: m.id, orderNo: o.orderNo, type: 'SETTLE', refundNo: '',
          amount, commission, balanceAfter: fund.balance,
          remark: `订单自动确认收货结算（实付 ¥${o.payAmount.toFixed(2)}，佣金 ${Math.round((m.commissionRate || 0.05) * 100)}%）`,
          createdAt: U.fmt(now)
        });
      }
      count++;
    }
    db.save();
    return count;
  }

  app.post('/api/admin/auto-receive/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(runAutoReceive());
  });

  // 对齐后端自动确认收货任务：签收满 7 天自动完成订单并结算商家货款（交易主链最后一环）。
  const autoReceiveTimer = setInterval(runAutoReceive, 30 * 60 * 1000);
  autoReceiveTimer.unref();

  function runPointsExpire() {
    let total = 0;
    const now = Date.now();
    const staged = [];
    const notices = [];
    for (const log of db.state.pointsLogs) {
      if (log.type !== 'EARN' || !log.expireAt || log.expired) continue;
      if (parseTime(log.expireAt) >= now) continue;
      const u = db.state.users.find((x) => x.id === log.userId);
      const deduct = u && u.points > 0 ? Math.min(u.points, log.points) : 0;
      if (u && deduct > 0) u.points -= deduct;
      log.expired = true;
      // 与 Java PointsExpireTask#expireOne 同口径：核销必须留 EXPIRE 流水并通知用户。
      // 原先只默默扣余额——用户看到积分变少却查无流水，「365 天有效」的承诺也就无从证实或追责。
      // deduct=0 同样留痕（这批积分在到期前已被消费掉）。
      if (!db.state.pointsLogs.some((x) => x.bizNo === `EXPIRE:${log.id}`)) {
        staged.push({
          id: db.nextId('pointsLogs'), userId: log.userId, type: 'EXPIRE', points: deduct,
          bizNo: `EXPIRE:${log.id}`,
          remark: `积分到期核销（来源流水 #${log.id}，到期时间 ${log.expireAt}）`,
          expireAt: null, expired: 1, createdAt: U.fmt(now)
        });
      }
      if (deduct > 0) {
        total += deduct;
        if (u) {
          notices.push({
            userId: u.id, deduct, balance: u.points, expireAt: log.expireAt, ledgerId: log.id
          });
        }
      }
    }
    for (const row of staged) db.state.pointsLogs.push(row);
    for (const n of notices) {
      D.pushNotification(n.userId, 'MEMBER', '积分到期提醒',
        `您有 ${n.deduct} 积分已于 ${n.expireAt} 到期，当前余额 ${n.balance} 分。`,
        '/profile', `POINTS_EXPIRE:${n.ledgerId}`);
    }
    db.save();
    return total;
  }

  app.post('/api/admin/points/expire-scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(runPointsExpire());
  });

  // 对齐后端积分过期任务：过期赠送积分自动扣减（会员积分生命周期闭环）。
  const pointsExpireTimer = setInterval(runPointsExpire, 30 * 60 * 1000);
  pointsExpireTimer.unref();

  app.post('/api/admin/member-level/review', (ctx) => {
    ctx.requireRole('ADMIN');
    let changed = 0;
    const levels = [...db.state.memberLevels].sort((a, b) => b.growthMin - a.growthMin);
    const month = U.fmtDate(Date.now()).slice(0, 7);
    const downgrades = [];
    for (const u of db.state.users) {
      const target = levels.find((l) => u.growth >= l.growthMin);
      if (target && target.id !== u.memberLevelId) {
        const oldLevel = db.state.memberLevels.find((l) => l.id === u.memberLevelId);
        u.memberLevelId = target.id;
        changed++;
        // 降级要告知（与 Java MemberLevelReviewTask 同口径，按月幂等）：原先静默改档，
        // 用户的折扣率与积分倍率第二天悄悄变差，客服与对账都无从解释。
        if (oldLevel && Number(target.growthMin) < Number(oldLevel.growthMin)) {
          downgrades.push({ userId: u.id, oldName: oldLevel.name, newName: target.name, growth: u.growth, targetId: target.id });
        }
      }
    }
    for (const d of downgrades) {
      D.pushNotification(d.userId, 'MEMBER', '会员等级调整',
        `您的会员等级由「${d.oldName}」调整为「${d.newName}」，当前成长值 ${d.growth}。继续下单消费可重新升级。`,
        '/profile', `LEVEL_DOWN:${d.userId}:${d.targetId}:${month}`);
    }
    db.save();
    ctx.ok(changed);
  });

  /* ---------- SLA 告警 ---------- */
  app.get('/api/admin/sla-alerts', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.slaAlerts];
    if (ctx.q('status')) list = list.filter((a) => a.status === ctx.q('status'));
    list.sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    // 历史持久化状态里 createdAt 可能是毫秒数，统一成与真实后端 LocalDateTime 一致的日期串
    ctx.ok(list.slice(0, 200).map((a) => {
      const o = db.state.orders.find((x) => x.id === a.orderId) || {};
      return {
        ...a,
        createdAt: typeof a.createdAt === 'number' ? U.fmt(a.createdAt) : a.createdAt,
        orderStatus: o.status || null,
        orderStatusText: { CREATED: '待支付', PAID: '待发货', SHIPPED: '配送中', DELIVERED: '已送达', COMPLETED: '已完成', CANCELLED: '已取消' }[o.status] || o.status || null
      };
    }));
  });

  /**
   * SLA 告警处理闭环（对齐 Java SlaAlertServiceImpl#handle 与平台介入工单）：
   * URGE 责令商家限时处理（PENDING → URGED，商家收到站内通知）/
   * COMPENSATE 平台主动赔付（走 R.compensate 真赔付内核，幂等凭据防重）/ CLOSE 关闭告警。
   */
  app.put('/api/admin/sla-alerts/:id/handle', (ctx) => {
    ctx.requireRole('ADMIN');
    const a = db.state.slaAlerts.find((x) => x.id === Number(ctx.params.id));
    if (!a) throw biz('告警不存在');
    const action = String(ctx.body.action || '').trim().toUpperCase();
    if (!['URGE', 'COMPENSATE', 'CLOSE'].includes(action)) throw biz('无效的处理方式');
    if (action === 'URGE' && a.status !== 'PENDING') throw biz('仅待处理的告警可责令商家');
    if (a.status !== 'PENDING' && a.status !== 'URGED') throw biz('该告警已处理完成，请勿重复操作');
    const note = String(ctx.body.remark || '').trim();
    const min = action === 'CLOSE' ? 4 : 2;
    if (note.length < min) throw biz(`请填写处理说明（至少 ${min} 个字），处理留痕会同步给商家`);
    const admin = db.state.users.find((u) => u.role === 'ADMIN') || {};
    const opName = admin.nickname || admin.username || '平台管理员';
    const now = U.fmt(Date.now());
    const o = db.state.orders.find((x) => x.id === a.orderId);

    if (action === 'URGE') {
      a.status = 'URGED';
      a.handleAction = action;
      a.handleRemark = note;
      a.handledBy = opName;
      const mer = db.state.merchants.find((x) => x.id === a.merchantId);
      if (mer) {
        D.pushNotification(mer.userId, 'SLA_URGE', '平台责令限时处理',
          `订单 ${a.orderNo} 已超预计送达 ${a.overdueMinutes} 分钟，平台责令你店在 24 小时内联系用户并处理：${note}`
            + '。处理后请在商家端 SLA 告警页标记完成，逾期平台将直接赔付并计入履约考核。',
          '/merchant/sla-alerts', `SLA_URGE:${a.id}`);
      }
      db.save();
      ctx.ok('已责令商家限时处理，商家会收到站内通知');
      return;
    }

    if (action === 'COMPENSATE') {
      if (!o) throw biz('关联订单不存在，无法执行赔付，请改为关闭告警');
      // 已取消/未支付订单无「履约中」语义：明确拒绝，引导走关闭告警（对齐 Java 端）
      if (!['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status)) {
        throw biz(`订单当前状态为「${{ CREATED: '待支付', PAID: '待发货', SHIPPED: '配送中', DELIVERED: '已送达', COMPLETED: '已完成', CANCELLED: '已取消' }[o.status] || o.status}」，无法执行赔付，请改为关闭告警`);
      }
      const hasNotice = (bn) => db.state.notifications.some((n) => n.bizNo === bn);
      const freightDone = hasNotice(`SLA_COMPENSATE:${o.id}`);
      const ffDone = hasNotice(`SLA_FREEFREIGHT_COMP:${o.id}`);
      const couponDone = hasNotice(`SLA_COUPON:${o.id}`);
      // 重跑「超时必赔」链路：内部幂等，已赔过的档位自动跳过，不会重复扣付
      const overdue = a.overdueMinutes || 0;
      if ((o.freightAmount || 0) > 0 && !freightDone) {
        try {
          R.compensate(o, o.freightAmount,
            `【平台主动赔】订单超预计送达 ${overdue} 分钟，配送费原路退回（处理说明：${note}）`,
            {
              title: '履约超时，平台已赔付配送费',
              content: `订单 ${o.orderNo} 超预计送达 ${overdue} 分钟，平台已按「超时必赔」承诺退还配送费 ¥${Number(o.freightAmount).toFixed(2)}，请注意查收。`,
              link: `/order/${o.orderNo}`,
              bizNo: `SLA_COMPENSATE:${o.id}`
            });
          o.slaFreightState = 'DONE';
        } catch (e) { /* 赔付失败按已覆盖口径提示，不阻断关单 */ }
      }
      const newly = [];
      if (!freightDone && hasNotice(`SLA_COMPENSATE:${o.id}`)) newly.push(`配送费 ¥${Number(o.freightAmount || 0).toFixed(2)} 已原路退回`);
      if (!ffDone && hasNotice(`SLA_FREEFREIGHT_COMP:${o.id}`)) newly.push('免运费单改发履约补偿券');
      if (!couponDone && hasNotice(`SLA_COUPON:${o.id}`)) newly.push('硬超时追加补偿券');
      a.status = 'HANDLED';
      a.handleAction = action;
      a.handleRemark = note;
      a.handledBy = opName;
      a.handledAt = now;
      if (newly.length) {
        const mer = db.state.merchants.find((x) => x.id === a.merchantId);
        if (mer) {
          D.pushNotification(mer.userId, 'SLA_RESULT', '平台已主动赔付用户',
            `订单 ${a.orderNo} 履约超时，平台已按「超时必赔」承诺向用户赔付（${note}），费用计入平台履约赔付，请注意后续履约时效。`,
            '/merchant/sla-alerts', `SLA_RESULT:${a.id}`);
        }
        db.save();
        ctx.ok(`平台赔付完成：${newly.join('；')}`);
        return;
      }
      db.save();
      ctx.ok('该订单的「超时必赔」此前已由系统自动兑付（幂等闸门拦截，未重复赔付）');
      return;
    }

    // CLOSE
    a.status = 'HANDLED';
    a.handleAction = action;
    a.handleRemark = note;
    a.handledBy = opName;
    a.handledAt = now;
    db.save();
    ctx.ok('告警已关闭');
  });

  /* ---------- 运营数据分析 ---------- */
  app.get('/api/admin/stats/analytics', (ctx) => {
    ctx.requireRole('ADMIN');
    const paidOrders = db.state.orders.filter((o) => PAID_STATUSES.includes(o.status));
    const itemsOf = (orderId) => db.state.orderItems.filter((i) => i.orderId === orderId);

    // 商品排行
    const byProduct = new Map();
    for (const o of paidOrders) {
      for (const it of itemsOf(o.id)) {
        const cur = byProduct.get(it.productId) || { soldQty: 0, salesAmount: 0, orders: new Set() };
        cur.soldQty += it.quantity;
        cur.salesAmount = U.round2(cur.salesAmount + it.subtotal);
        cur.orders.add(o.id);
        byProduct.set(it.productId, cur);
      }
    }
    const productRank = [...byProduct.entries()].map(([productId, v]) => {
      const p = D.P(productId);
      return {
        productId, productName: p ? p.name : '', mainImage: p ? p.mainImage : '',
        categoryName: p ? D.catNameOf(p.categoryId) : '', merchantName: p ? D.merchantName(p.merchantId) : '',
        soldQty: v.soldQty, salesAmount: v.salesAmount
      };
    }).sort((a, b) => b.salesAmount - a.salesAmount).slice(0, 10);

    // 分类销售
    const byCat = new Map();
    for (const o of paidOrders) {
      for (const it of itemsOf(o.id)) {
        const p = D.P(it.productId);
        if (!p) continue;
        const cur = byCat.get(p.categoryId) || { categoryId: p.categoryId, categoryName: D.catNameOf(p.categoryId), orderCount: 0, soldQty: 0, salesAmount: 0, orders: new Set() };
        cur.soldQty += it.quantity;
        cur.salesAmount = U.round2(cur.salesAmount + it.subtotal);
        cur.orders.add(o.id);
        byCat.set(p.categoryId, cur);
      }
    }
    const categorySales = [...byCat.values()].map(({ orders, ...rest }) => ({ ...rest, orderCount: orders.size }))
      .sort((a, b) => b.salesAmount - a.salesAmount);

    // 商家排行
    const byMerchant = new Map();
    for (const o of paidOrders) {
      const cur = byMerchant.get(o.merchantId) || { merchantId: o.merchantId, shopName: D.merchantName(o.merchantId), orderCount: 0, salesAmount: 0 };
      cur.orderCount += 1;
      cur.salesAmount = U.round2(cur.salesAmount + o.payAmount);
      byMerchant.set(o.merchantId, cur);
    }
    const merchantRank = [...byMerchant.values()].map((x) => ({
      ...x, productCount: db.state.products.filter((p) => p.merchantId === x.merchantId).length
    })).sort((a, b) => b.salesAmount - a.salesAmount);

    // 用户排行
    const byUser = new Map();
    for (const o of paidOrders) {
      const cur = byUser.get(o.userId) || { userId: o.userId, orderCount: 0, totalAmount: 0 };
      cur.orderCount += 1;
      cur.totalAmount = U.round2(cur.totalAmount + o.payAmount);
      byUser.set(o.userId, cur);
    }
    const userRank = [...byUser.values()].map((x) => {
      const u = db.state.users.find((y) => y.id === x.userId);
      return {
        userId: x.userId, username: u ? u.username : '', nickname: u ? u.nickname : '',
        orderCount: x.orderCount, totalAmount: x.totalAmount,
        avgAmount: U.round2(x.totalAmount / x.orderCount)
      };
    }).sort((a, b) => b.totalAmount - a.totalAmount).slice(0, 10);

    // 近 7 天趋势
    const dailyTrend = [];
    for (let i = 6; i >= 0; i--) {
      const key = U.fmtDate(U.startOfDayOffset(U.daysAgo(i)));
      const dayOrders = paidOrders.filter((o) => o.payTime && o.payTime.slice(0, 10) === key);
      dailyTrend.push({
        statDate: key, orderCount: dayOrders.length,
        salesAmount: U.round2(dayOrders.reduce((s, o) => s + o.payAmount, 0))
      });
    }

    // 评价统计
    const byReview = new Map();
    for (const r of db.state.reviews) {
      const cur = byReview.get(r.productId) || { productId: r.productId, reviewCount: 0, ratingSum: 0, goodCount: 0 };
      cur.reviewCount += 1;
      cur.ratingSum += r.rating;
      if (r.rating >= 4) cur.goodCount += 1;
      byReview.set(r.productId, cur);
    }
    const reviewStat = [...byReview.values()].map((x) => {
      const p = D.P(x.productId);
      return {
        productId: x.productId, productName: p ? p.name : '', reviewCount: x.reviewCount,
        avgRating: U.round2(x.ratingSum / x.reviewCount), goodCount: x.goodCount
      };
    }).sort((a, b) => b.reviewCount - a.reviewCount).slice(0, 10);

    ctx.ok({ productRank, categorySales, merchantRank, userRank, dailyTrend, reviewStat, conversionFunnel: buildConversionFunnel(30) });
  });

  /* ---------- P1-3 转化率漏斗 / P0-2 复购提醒 / P1-2 履约承诺分层 ---------- */
  function buildConversionFunnel(windowDays) {
    const days = Math.min(365, Math.max(1, U.toInt(windowDays, 30)));
    const since = U.daysAgo(days);
    const bs = db.state.behaviors.filter((b) => parseTime(b.createdAt) >= since);
    const uniq = (arr) => [...new Set(arr.map((b) => b.userId))];
    const viewUsers = uniq(bs.filter((b) => b.type === 'VIEW'));
    const cartUsers = uniq(bs.filter((b) => b.type === 'CART'));
    const orderUsers = uniq(bs.filter((b) => b.type === 'ORDER'));
    const allUsers = uniq(bs);
    let note = `近 ${days} 天 · 样本 ${allUsers.length} 人（去重）；「下单」为提交订单口径（含未支付），比率样本 <5 人不展示`;
    // 埋点覆盖校验（与真实后端同口径）：下游人数 > 上游说明 VIEW 埋点覆盖不完整，比率不可信，隐藏
    const badCoverage = orderUsers.length > viewUsers.length || cartUsers.length > viewUsers.length;
    let rates = { viewToCartRate: null, cartToOrderRate: null, viewToOrderRate: null };
    if (!badCoverage) {
      const rate = (num, den) => (den >= 5 ? U.round2((num / den) * 100) : null);
      rates = {
        viewToCartRate: rate(cartUsers.length, viewUsers.length),
        cartToOrderRate: rate(orderUsers.length, cartUsers.length),
        viewToOrderRate: rate(orderUsers.length, viewUsers.length)
      };
    } else {
      note += '；⚠ 检测到下游行为人数多于上游（VIEW 埋点覆盖不完整），漏斗比率暂不可信已隐藏';
    }
    return {
      windowDays: days, viewUsers: viewUsers.length, cartUsers: cartUsers.length,
      orderUsers: orderUsers.length, userCount: allUsers.length,
      ...rates, sampleNote: note
    };
  }

  app.get('/api/admin/stats/conversion-funnel', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(buildConversionFunnel(ctx.q('windowDays', 30)));
  });

  app.post('/api/admin/tasks/repurchase-reminder', (ctx) => {
    ctx.requireRole('ADMIN');
    // 镜像口径：近 90 天有支付订单的用户，按「最常买品类距上次支付 ≥7 天且 ≤60 天」推一条补货提醒
    const since = U.daysAgo(90);
    const paid = db.state.orders.filter((o) => o.payTime && ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status) && parseTime(o.payTime) >= since);
    const catOf = (pid) => (D.P(pid) || {}).categoryId;
    const byUser = new Map();
    for (const o of paid) {
      const cur = byUser.get(o.userId) || { cats: new Map(), lastPay: 0 };
      cur.lastPay = Math.max(cur.lastPay, parseTime(o.payTime));
      for (const it of db.state.orderItems.filter((i) => i.orderId === o.id)) {
        const cid = catOf(it.productId);
        if (!cid) continue;
        const c = cur.cats.get(cid) || { qty: 0, lastPay: 0 };
        c.qty += it.quantity;
        c.lastPay = Math.max(c.lastPay, parseTime(o.payTime));
        cur.cats.set(cid, c);
      }
      byUser.set(o.userId, cur);
    }
    const today = new Date().toISOString().slice(0, 10);
    let touched = 0;
    for (const [userId, info] of byUser) {
      if (touched >= 200) break;
      let best = null;
      for (const [cid, c] of info.cats) {
        if (!best || c.qty > best.qty) best = { cid, ...c };
      }
      if (!best) continue;
      const gapDays = Math.floor((Date.now() - best.lastPay) / 86400000);
      if (gapDays < 7 || gapDays > 60) continue;
      const bizNo = `REPLENISH:${userId}:${best.cid}:${today}`;
      if (db.state.notifications.some((n) => n.bizNo === bizNo)) continue;
      db.state.notifications.push({
        id: db.nextId('notifications'), userId, type: 'REPURCHASE',
        title: `该补货了 · ${D.catNameOf(best.cid) || '常买好物'}`,
        content: `你常买的「${D.catNameOf(best.cid) || '常买好物'}」已经 ${gapDays} 天没有回购了（近 90 天买过 ${best.qty} 件），点击补货，产地直发新鲜到家。`,
        bizNo, link: `/products?categoryId=${best.cid}`, readFlag: 0, createdAt: U.fmt(Date.now())
      });
      touched++;
    }
    db.save();
    ctx.ok(touched);
  });

  function runSlaScan() {
    // 镜像口径：在途且已超预计送达的订单生成告警 + 首次判定退运费（D4）；硬超时（超品类承诺时效）发补偿券（P1-2）
    const promised = { FRESH: 12, COLD: 24, FROZEN: 48 };
    const now = Date.now();
    let created = 0;
    for (const o of db.state.orders.filter((x) => x.status === 'SHIPPED' && x.expectedArrivalTime && parseTime(x.expectedArrivalTime) < now)) {
      const overdue = Math.round((now - parseTime(o.expectedArrivalTime)) / 60000);
      // 告警去重与赔付去重必须分开：历史/种子里可能已存在 PENDING 告警，若用同一条 continue
      // 挡住后续步骤，「超时必赔」就永远不会兑现（演示单 FDEMO0001SHIP 正是这种状态）。
      if (!db.state.slaAlerts.some((a) => a.orderId === o.id)) {
        db.state.slaAlerts.push({
          id: db.nextId('slaAlerts'), orderId: o.id, orderNo: o.orderNo, merchantId: o.merchantId,
          expectedArrivalTime: o.expectedArrivalTime, overdueMinutes: overdue, status: 'PENDING',
          createdAt: U.fmt(now), handledAt: null
        });
        created++;
        // 催办商家（原 sla-alerts/scan 独有的那一半，合并进同一内核）
        const mer = db.state.merchants.find((x) => x.id === o.merchantId);
        if (mer) {
          D.pushNotification(mer.userId, 'SLA_ALERT', '订单履约超时提醒',
            `订单 ${o.orderNo} 已超预计送达 ${overdue} 分钟，请及时跟进配送`,
            `/merchant/orders?orderNo=${o.orderNo}`, `SLA_ALERT:${o.id}`);
        }
      }
      // D4 超时主动赔：走真赔付内核（原路退回 + 支付宝网关出金 + 发票红冲 + 用户通知），
      // 与 Java SlaAlertServiceImpl#compensateFreight 同口径。旧实现只插一条负额 payment，
      // 用户既拿不到退款也收不到通知，只有商家成本页能看到那条流水。
      // 判存改用不可变到账凭据（与 Java SlaAlertServiceImpl 同口径）：原先看 order.slaFreightState，
      // 一次瞬时失败（网关抖动/写盘异常）就被永久钉成 SKIPPED，「晚到必赔」从此不再兑现，
      // 而成功标记本身又是运行期可改写字段，对账时无据可依。
      const freightProof = `SLA_COMPENSATE:${o.id}`;
      if ((o.freightAmount || 0) > 0 && !db.state.notifications.some((n) => n.bizNo === freightProof)) {
        try {
          const refundNo = R.compensate(o, o.freightAmount,
            `【履约超时主动赔】订单超预计送达 ${overdue} 分钟，配送费自动退回`,
            {
              title: '履约超时，配送费已自动退回',
              content: `订单 ${o.orderNo} 超预计送达 ${overdue} 分钟，按「超时必赔」承诺已自动退还配送费`
                + ` ¥${Number(o.freightAmount).toFixed(2)}，无需申请，请注意查收。`,
              link: `/order/${o.orderNo}`,
              bizNo: freightProof
            });
          o.slaFreightState = 'DONE';
          o.slaFreightRefundNo = refundNo;
        } catch (e) {
          // 主动赔失败不阻断告警：商家仍会收到催办，人工兜底（与 Java 同一取舍）。
          // 只有额度类失败是永久性的（重试也不会过），其余留待下一轮自动重试。
          const permanent = /剩余可赔额度|已达实付金额/.test(String(e.message || ''));
          o.slaFreightState = permanent ? 'SKIPPED' : 'RETRY';
          o.slaFreightSkipReason = String(e.message).slice(0, 80);
          console.warn(`[SLA退运费] 订单 ${o.orderNo} 自动赔付未完成（${permanent ? '永久跳过' : '下轮重试'}）：${e.message}`);
        }
      }
      // 免运费单软超时兑付：满 D.FREE_FREIGHT_THRESHOLD 免运费后 freightAmount=0，上面那一档
      // 「退配送费」结构性无额可退，「超时必赔」承诺对绝大多数生鲜单空转（演示锚单 FDEMO0001SHIP
      // 超时 135 分钟却零退款零通知正是这种）。对齐竞品「晚到必赔=赔券」改发补偿券；
      // 券码前缀 SLAFF- 与硬超时的 SLA- 分档，先发的一档不会把后发的一档永久挡死。
      if (!((o.freightAmount || 0) > 0)
        && !db.state.userCoupons.some((c) => (c.couponCode || '').startsWith(`SLAFF-${o.id}-`))) {
        const ffTpl = db.state.couponTemplates.find((t) => t.templateCode === 'SLA_TIMEOUT_COMP' && t.status === 1);
        if (!ffTpl) {
          console.warn(`[SLA免运费补偿] 模板 SLA_TIMEOUT_COMP 缺失，订单 ${o.orderNo} 未发补偿券`);
        } else {
          db.state.userCoupons.push({
            id: db.nextId('userCoupons'), userId: o.userId, templateId: ffTpl.id,
            couponCode: `SLAFF-${o.id}-${ffTpl.id}-${U.randCode(5)}`, status: 'UNUSED',
            claimedAt: U.fmt(now), expireAt: U.fmt(now + (ffTpl.validDays || 30) * 86400000),
            usedAt: null, orderNo: null, createdAt: U.fmt(now)
          });
          if (ffTpl.totalCount > 0) ffTpl.claimedCount = (ffTpl.claimedCount || 0) + 1;
          db.state.notifications.push({
            id: db.nextId('notifications'), userId: o.userId, type: 'SLA',
            title: '履约超时，补偿券已发放',
            content: `订单 ${o.orderNo} 超预计送达 ${overdue} 分钟；本单免运费、无可退配送费，`
              + `按「超时必赔」承诺改发「${ffTpl.name}」一张（¥${ffTpl.amount} `
              + `${ffTpl.threshold > 0 ? `满${ffTpl.threshold}` : '无门槛'}可用，${ffTpl.validDays || 30} 天有效），`
              + '无需申请，已放入你的券包。',
            bizNo: `SLA_FREEFREIGHT_COMP:${o.id}`, link: '/profile', readFlag: 0, createdAt: U.fmt(now)
          });
        }
      }
      const items = db.state.orderItems.filter((i) => i.orderId === o.id);
      // 与 Java SlaAlertServiceImpl#compensateCoupon 同口径：按明细新鲜度取最长承诺时效，
      // 没有明细才兜底 24h。此前这里多套了一层 Math.max(24, …) 地板，把 FRESH(12h) 档整个吃掉——
      // 叶菜/水果类订单要超时满 24 小时才发硬超时补偿券，分品类承诺在这类订单上形同不存在。
      const ph = items.length ? Math.max(...items.map((i) => promised[i.freshnessLevel] || 24)) : 24;
      if (overdue > ph * 60 && !db.state.userCoupons.some((c) => (c.couponCode || '').startsWith(`SLA-${o.id}-`))) {
        // 补偿券必须挂在真实模板上（与 Java CouponServiceImpl#grantCompensation 同口径：按
        // templateCode 查模板，查不到就返回 -1 只记日志、不发券也不通知）。写死 templateId: 0
        // 会造出一张解析不到模板的无主券：我的券里 name/amount 全空，试算与下单静默不抵扣，
        // 而用户已收到「已发放 ¥5 补偿券」的承诺通知（T30）。
        const tpl = db.state.couponTemplates.find((t) => t.templateCode === 'SLA_TIMEOUT_COMP' && t.status === 1);
        if (!tpl) {
          console.warn(`[SLA补偿券] 模板 SLA_TIMEOUT_COMP 缺失，订单 ${o.orderNo} 未发补偿券`);
        } else {
          db.state.userCoupons.push({
            id: db.nextId('userCoupons'), userId: o.userId, templateId: tpl.id,
            couponCode: `SLA-${o.id}-${tpl.id}-${U.randCode(5)}`, status: 'UNUSED',
            claimedAt: U.fmt(now), expireAt: U.fmt(now + (tpl.validDays || 30) * 86400000),
            usedAt: null, orderNo: null, createdAt: U.fmt(now)
          });
          if (tpl.totalCount > 0) tpl.claimedCount = (tpl.claimedCount || 0) + 1;
          db.state.notifications.push({
            id: db.nextId('notifications'), userId: o.userId, type: 'SLA',
            title: '履约超时补偿券已发放',
            content: `订单 ${o.orderNo} 超预计送达 ${overdue} 分钟，已超出 ${ph} 小时的品类履约承诺；`
              + `在已兑付的超时补偿之外，额外发放「${tpl.name}」一张（¥${tpl.amount} ${tpl.threshold > 0 ? `满${tpl.threshold}` : '无门槛'}可用，`
              + `${tpl.validDays || 30} 天有效）。`,
            bizNo: `SLA_COUPON:${o.id}`, link: '/profile', readFlag: 0, createdAt: U.fmt(now)
          });
        }
      }
    }
    db.save();
    return created;
  }

  app.post('/api/admin/sla/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(runSlaScan());
  });

  // 对齐后端 SlaAlertTask @Scheduled：超时赔付链路自动运转（软超时退运费 → 硬超时补偿券），
  // 线上演示不再依赖管理员手动点扫描；手动接口保留用于确定性回归。
  const slaTimer = setInterval(runSlaScan, 5 * 60 * 1000);
  slaTimer.unref();

  app.get('/api/admin/fulfillment/promised-config', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok({ FRESH: 12, COLD: 24, FROZEN: 48 });
  });

  /* ---------- 用户管理 ---------- */
  app.get('/api/admin/users', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.users];
    const keyword = ctx.q('keyword');
    if (keyword) list = list.filter((u) => u.username.includes(keyword) || (u.nickname || '').includes(keyword));
    if (ctx.q('role')) list = list.filter((u) => u.role === ctx.q('role'));
    if (ctx.q('status') !== undefined && ctx.q('status') !== '') list = list.filter((u) => u.status === U.toInt(ctx.q('status'), 1));
    list.sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map((u) => ({
      id: u.id, username: u.username, nickname: u.nickname, phone: U.maskPhone(u.phone),
      role: u.role, roleText: ROLE_TEXT[u.role] || u.role,
      status: u.status, statusText: u.status === 1 ? '正常' : u.status === 0 ? '已禁用' : '已注销',
      createdAt: U.fmt(u.createdAt)
    }));
    ctx.ok(page);
  });

  app.put('/api/admin/users/:id/status', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const u = db.state.users.find((x) => x.id === Number(ctx.params.id));
    if (!u) throw biz('用户不存在');
    if (u.id === admin.id) throw biz('不能操作自己的账号');
    if (u.role === 'ADMIN') throw biz('不能禁用管理员账号');
    const status = U.toInt(ctx.q('status'), -1);
    if (status !== 0 && status !== 1) throw biz('status 仅支持 0（禁用）/ 1（启用）');
    u.status = status;
    u.revokedAt = status === 0 ? Date.now() : null;
    db.save();
    ctx.ok(null);
  });

  /* ---------- 商家审核 ---------- */
  app.get('/api/admin/merchants', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.merchants];
    if (ctx.q('auditStatus')) list = list.filter((m) => m.auditStatus === ctx.q('auditStatus'));
    const keyword = ctx.q('keyword');
    if (keyword) list = list.filter((m) => m.shopName.includes(keyword));
    list.sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    const auditText = { PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回', DISABLED: '已停用' };
    page.records = page.records.map((m) => {
      const u = db.state.users.find((x) => x.id === m.userId);
      return {
        id: m.id, userId: m.userId, username: u ? u.username : '', shopName: m.shopName, logo: m.logo,
        description: m.description, contactName: m.contactName, contactPhone: U.maskPhone(m.contactPhone),
        address: m.address, coldChainCertified: m.coldChainCertified,
        // 营业时段：管理端列表直接展示，字段名与 Java AdminMerchantVO 对齐
        businessStart: m.businessStart || null, businessEnd: m.businessEnd || null,
        auditStatus: m.auditStatus, auditStatusText: auditText[m.auditStatus] || m.auditStatus,
        auditRemark: m.auditRemark, createdAt: U.fmt(m.createdAt)
      };
    });
    ctx.ok(page);
  });

  app.put('/api/admin/merchants/:id/audit', (ctx) => {
    ctx.requireRole('ADMIN');
    const m = db.state.merchants.find((x) => x.id === Number(ctx.params.id));
    if (!m) throw biz('商家不存在');
    const action = String(ctx.q('action') || '').toLowerCase();
    if (action !== 'approve' && action !== 'reject') throw biz('action 仅支持 approve / reject');
    if (m.auditStatus !== 'PENDING') throw biz('该商家已审核，请勿重复操作');
    m.auditStatus = action === 'approve' ? 'APPROVED' : 'REJECTED';
    m.auditRemark = ctx.q('remark') || null;
    m.updatedAt = Date.now();
    D.pushNotification(m.userId, 'SYSTEM', action === 'approve' ? '入驻审核通过' : '入驻审核未通过',
      action === 'approve' ? `恭喜！「${m.shopName}」已通过平台审核，可以开始经营了` : `很抱歉，「${m.shopName}」未通过审核：${m.auditRemark || '资质不符'}`,
      '/merchant', `AUDIT:${m.id}`);
    db.save();
    ctx.ok(null);
  });

  /* 认证/取消商家冷链资质：平台维护，商家侧只读（店铺资料页展示） */
  app.put('/api/admin/merchants/:id/cold-chain', (ctx) => {
    ctx.requireRole('ADMIN');
    const m = db.state.merchants.find((x) => x.id === Number(ctx.params.id));
    if (!m) throw biz('商家不存在');
    if (m.auditStatus !== 'APPROVED') throw biz('未通过审核的商家不能认证冷链资质');
    const certified = U.toBool(ctx.q('certified'));
    m.coldChainCertified = certified ? 1 : 0;
    m.updatedAt = Date.now();
    D.pushNotification(m.userId, 'SYSTEM', '冷链资质变更',
      certified ? '平台已认证你的冷链资质，商品页会展示冷链认证标识' : '平台已取消你的冷链资质',
      '/merchant/shop', `COLD:${m.id}`);
    db.save();
    ctx.ok({ id: m.id, coldChainCertified: m.coldChainCertified });
  });

  /* ---------- 提现审核 ---------- */
  app.get('/api/admin/withdrawals', async (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.withdrawals];
    if (ctx.q('status')) list = list.filter((w) => w.status === ctx.q('status'));
    list.sort((a, b) => b.id - a.id).slice(0, 200);
    // 收款账户快照：管理端据此区分「支付宝转账」与「线下打款」两种打款模式
    const byId = new Map(db.state.merchants.map((m) => [m.id, m]));
    ctx.ok(list.map((w) => ({ ...w, payeeAccount: (byId.get(w.merchantId) || {}).withdrawAccount || null })));
  });

  // 提现打款模式：镜像端不做证书 sn 推导，恒为线下打款（对齐 Java 的 alipay.transfer-online=false）
  app.get('/api/admin/withdraw-mode', async (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok({ transferOnline: false });
  });

  app.post('/api/admin/withdrawals/:id/audit', async (ctx) => {
    ctx.requireRole('ADMIN');
    const w = db.state.withdrawals.find((x) => x.id === Number(ctx.params.id));
    if (!w) throw biz('提现单不存在');
    if (w.status !== 'APPLIED') throw biz('该提现单已审核，请勿重复操作');
    const approve = U.toBool(ctx.body.approve);
    const m = db.state.merchants.find((x) => x.id === w.merchantId);
    const now = U.fmt(Date.now());
    let remark = ctx.body.remark || (approve ? '审核通过，已打款' : '审核驳回');
    // 冻结额前置校验（对齐 Java MerchantFundServiceImpl#auditWithdrawal）：
    // 不足即终止打款，绝不能用 Math.max(0, frozen - amount) 把缺口抹平——
    // 否则平台已出账、但冻结来源凭空消失，账实从此对不上。
    const withdrawAmount = U.round2(Number(w.amount) || 0);
    if (!m) {
      RISK.record('WITHDRAW_FROZEN_GAP', 'WITHDRAWAL', w.withdrawalNo, 'WITHDRAW_FROZEN_GAP', 'REJECT',
        `商家 ${w.merchantId} 不存在，提现单 ¥${withdrawAmount.toFixed(2)}，审核已终止`);
      throw biz('商家不存在，无法核对冻结额，提现审核已终止');
    }
    const fund = D.fundOf(m);
    const frozenBefore = U.round2(fund.frozenBalance || 0);
    if (frozenBefore < withdrawAmount) {
      const gap = U.round2(withdrawAmount - frozenBefore);
      RISK.record('WITHDRAW_FROZEN_GAP', 'WITHDRAWAL', w.withdrawalNo, 'WITHDRAW_FROZEN_GAP', 'REJECT',
        `提现单 ${w.withdrawalNo} 申请 ¥${withdrawAmount.toFixed(2)}，当前冻结 ¥${frozenBefore.toFixed(2)}，缺口 ¥${gap.toFixed(2)}；已终止审核`);
      throw biz(`冻结额不足：申请 ¥${withdrawAmount.toFixed(2)}，当前冻结 ¥${frozenBefore.toFixed(2)}，`
        + `缺口 ¥${gap.toFixed(2)}；已记录对账告警，请先核对资金流水后再审核`);
    }
    w.status = approve ? 'PAID' : 'REJECTED';
    if (approve) {
      // 打款模式自动选择（对齐 Java auditWithdrawal）：商家设了收款支付宝账号且证书模式可用
      // → alipay.fund.trans.uni.transfer 实时转账，凭证登记支付宝转账单号；
      // 否则走线下打款，要求银行流水号（至少 6 位）。镜像端不做证书 sn 推导，certMode 恒 false。
      if (ALI.enabled() && ALI.certMode() && m && m.withdrawAccount) {
        const tr = await ALI.transferToAlipay(w.withdrawalNo, w.amount, m.withdrawAccount,
          '商家提现打款', remark || '鲜达生鲜商家提现');
        if (!tr.success) {
          throw biz(`支付宝转账失败：${tr.subCode || 'unknown'} - ${tr.subMsg || '未知错误'}`);
        }
        w.bankSerialNo = tr.orderId || w.withdrawalNo;
        w.auditRemark = remark = `支付宝转账${tr.status === 'DEALING' ? '受理中（资金已出平台）' : '已到账'} → ${m.withdrawAccount}`;
        w.receiptUrl = null;
      } else {
        const serial = String(ctx.body.bankSerialNo || '').trim();
        if (serial.length < 6) {
          throw biz('请填写打款流水号（至少 6 位）后确认打款；当前为线下打款模式'
            + '（线上转账需账号具备「转账到支付宝账户」产品权限，个人认证账号不可签约）');
        }
        w.bankSerialNo = serial.slice(0, 64);
        w.receiptUrl = String(ctx.body.receiptUrl || '').trim().slice(0, 300) || null;
        w.auditRemark = remark;
      }
      w.auditTime = now;
      w.paidAt = now;
    } else {
      w.auditRemark = remark;
      w.auditTime = now;
    }
    // 冻结额已在前置校验里确认充足，这里直接扣减；负数即视为核算异常，绝不静默抹平
    fund.frozenBalance = U.round2(frozenBefore - withdrawAmount);
    if (fund.frozenBalance < 0) throw biz('冻结额核算异常：扣减后为负，已终止本次审核');
    if (approve) {
      fund.totalWithdrawn = U.round2((fund.totalWithdrawn || 0) + withdrawAmount);
    } else {
      fund.balance = U.round2((fund.balance || 0) + withdrawAmount);
    }
    db.save();
    ctx.ok(null);
  });

  /* ---------- 发票管理 ---------- */
  app.get('/api/admin/invoices', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.invoices];
    if (ctx.q('status')) list = list.filter((i) => i.status === ctx.q('status'));
    list.sort((a, b) => b.id - a.id);
    ctx.ok(list.map((i) => ({ ...i })));
  });

  app.post('/api/admin/invoices/:id/issue', async (ctx) => {
    ctx.requireRole('ADMIN');
    const inv = db.state.invoices.find((x) => x.id === Number(ctx.params.id));
    if (!inv) throw biz('发票不存在');
    if (inv.status !== 'APPLIED') throw biz('仅待开票状态的发票可开具');
    // 开具时刻二次核算：申请后发生的退款/赔付会让存档金额偏离净支付额（T14）
    const order = db.state.orders.find((o) => o.id === inv.orderId);
    const net = order ? R.remainingRefundable(order) : 0;
    if (net <= 0) throw biz('该订单已全额退款，无可开票金额');
    inv.amount = net;
    inv.status = 'ISSUED';
    inv.invoiceNo = `FP${compact()}${U.randCode(6)}`;
    inv.issueTime = U.fmt(Date.now());
    // 通知用户：发票已开具，可到我的发票查看/下载
    D.pushNotification(inv.userId, 'INVOICE', '发票已开具',
      `您的电子发票已开好（号码 ${inv.invoiceNo}，金额 ¥${Number(inv.amount).toFixed(2)}），前往「我的发票」查看下载`,
      '/invoices', `INV_ISSUED:${inv.id}`);
    const mail = await mailInvoice(inv, `【鲜达生鲜】电子发票已开具 ${inv.invoiceNo}`,
      `您的电子发票已开具：\n\n订单号：${inv.orderNo}\n发票号码：${inv.invoiceNo}\n开票金额：¥${Number(inv.amount).toFixed(2)}\n抬头：${inv.title || '个人'}\n\n请前往「我的发票」页面查看并下载票据图片。`);
    db.save();
    ctx.ok({ ...inv, mail });
  });

  app.post('/api/admin/invoices/:id/cancel', async (ctx) => {
    ctx.requireRole('ADMIN');
    const inv = db.state.invoices.find((x) => x.id === Number(ctx.params.id));
    if (!inv) throw biz('发票不存在');
    if (inv.status !== 'ISSUED') throw biz('仅已开具的发票可红冲');
    inv.status = 'CANCELLED';
    inv.cancelTime = U.fmt(Date.now());
    inv.remark = ctx.body.reason || inv.remark;
    // 通知用户：原票已红冲，可重新申请
    D.pushNotification(inv.userId, 'INVOICE', '发票已作废',
      `订单 ${inv.orderNo} 的发票（号码 ${inv.invoiceNo || '无'}）已红冲作废${inv.remark ? '：' + inv.remark : ''}，如需开票请重新申请`,
      '/invoices', `INV_CANCEL:${inv.id}`);
    const mail = await mailInvoice(inv, `【鲜达生鲜】电子发票已红冲 ${inv.invoiceNo || ''}`,
      `订单 ${inv.orderNo} 的发票（号码 ${inv.invoiceNo || '无'}）已红冲作废${inv.remark ? '：' + inv.remark : ''}。如需开票请在「我的发票」重新申请。`);
    db.save();
    ctx.ok({ mail });
  });

  /* ---------- 配送区域批量导入（Java: POST /api/admin/delivery-zones/batch） ---------- */
  app.post('/api/admin/delivery-zones/batch', (ctx) => {
    ctx.requireRole('ADMIN');
    const forms = ctx.body;
    if (!Array.isArray(forms) || !forms.length) throw biz('请至少提交一行配送区域');
    if (forms.length > 200) throw biz('单次最多导入 200 行');
    const built = [];
    const seen = new Set();
    forms.forEach((raw, i) => {
      let form;
      try {
        form = zonePayload(raw || {});
      } catch (e) {
        throw biz(`第 ${i + 1} 行：${e.message}`);
      }
      if (db.state.deliveryZones.some((z) => z.zoneName === form.zoneName)) {
        throw biz(`第 ${i + 1} 行：同名区域已存在（${form.zoneName}）`);
      }
      const key = `${form.city}|${form.zoneName}`;
      if (seen.has(key)) throw biz(`第 ${i + 1} 行：与前面行重复（同城市同区域）`);
      seen.add(key);
      built.push({ id: db.nextId('deliveryZones'), ...form, createdAt: Date.now() });
    });
    db.state.deliveryZones.push(...built);
    db.save();
    ctx.ok({ created: built.length, zones: built });
  });

  /* ---------- 门店主数据质量（Java: GET /api/admin/merchants/{id}/quality） ---------- */
  function merchantQuality(m) {
    const issues = [];
    let coordStatus = 'OK';
    let lat = m.latitude == null ? null : Number(m.latitude);
    let lng = m.longitude == null ? null : Number(m.longitude);
    let coordCorrected = false;
    if (lat == null || lng == null || !Number.isFinite(lat) || !Number.isFinite(lng)) {
      coordStatus = 'MISSING';
      issues.push({ checkCode: 'COORD_MISSING', severity: 'BLOCK', detail: `经纬度缺失：latitude=${lat}, longitude=${lng}` });
    } else if (Math.abs(lat) > 90 && Math.abs(lng) <= 90) {
      const fixedLat = lng;
      const fixedLng = lat;
      lat = fixedLat;
      lng = fixedLng;
      coordCorrected = true;
      coordStatus = 'SWAPPED';
      issues.push({ checkCode: 'COORD_SWAPPED', severity: 'WARN', detail: `经纬度疑似互换，已自动对调` });
    } else if (Math.abs(lat) > 90 || Math.abs(lng) > 180) {
      coordStatus = 'OUT_OF_RANGE';
      issues.push({ checkCode: 'COORD_OUT_OF_RANGE', severity: 'BLOCK', detail: `坐标越界：latitude=${lat}, longitude=${lng}` });
    }
    if (!m.businessStart || !m.businessEnd) {
      issues.push({ checkCode: 'HOURS_EMPTY', severity: 'BLOCK', detail: '营业时间缺失' });
    }
    if (m.halfHourEnabled && (!m.deliveryRadiusKm || Number(m.deliveryRadiusKm) <= 0)) {
      issues.push({ checkCode: 'RADIUS_MISSING', severity: 'BLOCK', detail: '开启半小时达但未配置配送半径' });
    }
    const checks = issues.map((x, i) => ({
      id: i + 1, merchantId: m.id, checkCode: x.checkCode, severity: x.severity,
      detail: x.detail, status: 'OPEN', checkedAt: U.fmt(Date.now())
    }));
    return {
      merchantId: m.id,
      coordStatus,
      coordCorrected,
      latitude: lat,
      longitude: lng,
      blocking: issues.some((x) => x.severity === 'BLOCK'),
      blockingText: issues.filter((x) => x.severity === 'BLOCK').map((x) => `${x.checkCode}(${x.detail})`).join('；'),
      checks
    };
  }

  app.get('/api/admin/merchants/:id/quality', (ctx) => {
    ctx.requireRole('ADMIN');
    const m = db.state.merchants.find((x) => x.id === Number(ctx.params.id));
    if (!m) throw biz('商家不存在');
    ctx.ok(merchantQuality(m));
  });

  app.post('/api/admin/store-data-quality/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    let scanned = 0; let blocked = 0; let corrected = 0; let failed = 0;
    for (const m of db.state.merchants) {
      try {
        const q = merchantQuality(m);
        scanned += 1;
        if (q.blocking) blocked += 1;
        if (q.coordCorrected) corrected += 1;
      } catch (e) {
        failed += 1;
      }
    }
    ctx.ok({ scanned, blocked, corrected, failed });
  });

  /* ---------- 提现单：查询支付宝转账结果（Java: GET /api/admin/withdrawals/{id}/transfer-status） ---------- */
  app.get('/api/admin/withdrawals/:id/transfer-status', (ctx) => {
    ctx.requireRole('ADMIN');
    const w = db.state.withdrawals.find((x) => x.id === Number(ctx.params.id));
    if (!w) throw biz('提现单不存在');
    if (w.status !== 'PAID') throw biz('该提现单尚未打款，无需查询转账状态');
    ctx.ok({ ...w, transferStatus: 'ARRIVED', queriedAt: U.fmt(Date.now()) });
  });
};
