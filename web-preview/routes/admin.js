'use strict';
/** 平台管理端：总览 / 用户 / 商家审核 / 提现审核 / 发票 / 数据分析 / 定时任务 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const { biz, unauth } = require('../lib/core');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const compact = (d = Date.now()) => U.fmt(d).replace(/[-:]/g, '').replace(' ', '');
const PAID_STATUSES = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];
const ROLE_TEXT = { USER: '消费者', MERCHANT: '商家', ADMIN: '平台管理员' };

/* 复购率对比（6c）：会员 vs 普通用户人均月均复购，口径 =（订单数−1）/人数/月数，会员 = memberLevelId > 1 */
function repurchaseCompareMock(windowDays) {
  const since = Date.now() - windowDays * 86400e3;
  const countByUser = new Map();
  for (const o of db.state.orders) {
    if (!o.payTime || parseTime(o.payTime) < since || !o.userId) continue;
    countByUser.set(o.userId, (countByUser.get(o.userId) || 0) + 1);
  }
  const levelByUser = new Map(db.state.users.map((x) => [x.id, x.memberLevelId || 1]));
  let mRep = 0; let mUsers = 0; let nRep = 0; let nUsers = 0;
  for (const [uid, cnt] of countByUser) {
    const rep = Math.max(0, cnt - 1);
    if ((levelByUser.get(uid) || 1) > 1) { mRep += rep; mUsers++; } else { nRep += rep; nUsers++; }
  }
  const months = windowDays / 30;
  const r1 = (v) => Math.round(v * 10) / 10;
  const mAvg = mUsers ? r1(mRep / mUsers / months) : 0;
  const nAvg = nUsers ? r1(nRep / nUsers / months) : 0;
  const ratio = nAvg > 0 ? r1(mAvg / nAvg) : null;
  return {
    windowDays,
    memberMonthlyRepurchase: mAvg,
    normalMonthlyRepurchase: nAvg,
    ratio,
    memberUsers: mUsers,
    normalUsers: nUsers,
    label: (mUsers && nUsers)
      ? `会员月均复购 ${mAvg} 次，是普通用户（${nAvg} 次）的 ${ratio} 倍`
      : `会员月均复购 ${mAvg} 次（普通用户样本不足）`
  };
}

module.exports = function register(app) {
  /* ---------- 优惠券模板（平台级会员定向发券：会员体系归平台，全场生效） ---------- */
  app.get('/api/admin/coupons', (ctx) => {
    ctx.requireRole('ADMIN');
    const list = [...db.state.couponTemplates]
      .sort((a, b) => b.id - a.id)
      .map((t) => ({
        id: t.id, templateCode: t.templateCode, name: t.name, type: t.type,
        threshold: t.threshold, amount: t.amount, discountRate: t.discountRate, discountCap: t.discountCap,
        perLimit: t.perLimit, totalCount: t.totalCount, claimedCount: t.claimedCount, validDays: t.validDays,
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
    const perLimit = Math.min(10, Math.max(1, parseInt(b.perLimit, 10) || 1));
    const totalCount = Math.min(99999, Math.max(1, parseInt(b.totalCount, 10) || 1000));
    const validDays = Math.min(365, Math.max(1, parseInt(b.validDays, 10) || 30));
    const now = Date.now();
    db.state.couponTemplates.push({
      id: db.nextId('couponTemplates'),
      templateCode: `ADM-${Date.now() % 100000}`,
      name, type, threshold, amount, discountRate, discountCap,
      scope: 'ALL', perLimit, totalCount, claimedCount: 0, validDays,
      memberLevelId, status: 1,
      startTime: U.fmt(now), endTime: U.fmt(now + 90 * U.DAY)
    });
    db.save();
    ctx.ok(null);
  });

  /* ---------- 平台总览 ---------- */
  app.get('/api/admin/overview', (ctx) => {
    ctx.requireRole('ADMIN');
    const users = db.state.users.filter((u) => u.status === 1);
    const merchants = db.state.merchants;
    const orders = db.state.orders;
    const paid = orders.filter((o) => PAID_STATUSES.includes(o.status));
    const today = U.fmtDate(Date.now());
    const todayOrders = paid.filter((o) => o.payTime && o.payTime.slice(0, 10) === today);
    ctx.ok({
      totalUsers: users.length,
      totalMerchants: merchants.length,
      approvedMerchants: merchants.filter((m) => m.auditStatus === 'APPROVED').length,
      pendingMerchants: merchants.filter((m) => m.auditStatus === 'PENDING').length,
      totalProducts: db.state.products.length,
      totalOrders: orders.length,
      totalSales: U.round2(paid.reduce((s, o) => s + o.payAmount, 0)),
      todayOrders: todayOrders.length,
      todaySales: U.round2(todayOrders.reduce((s, o) => s + o.payAmount, 0))
    });
  });

  /* ---------- 全平台 SLA / 图片巡检 ---------- */
  app.get('/api/admin/stats/repurchase-compare', (ctx) => {
    ctx.requireRole('ADMIN');
    const windowDays = Math.min(365, Math.max(7, U.toInt(ctx.q('windowDays', 90), 90)));
    ctx.ok(repurchaseCompareMock(windowDays));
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
    ctx.ok({
      windowDays: 30, totalOrders: orders.length, onTimeOrders: onTime, lateOrders: late,
      onTimeRate: finished.length ? U.round2((onTime / finished.length) * 100) : 100,
      atRiskOrders: atRisk, coldChainOrders: cold.length,
      coldChainOnTimeRate: coldFinished.length ? U.round2((coldOnTime / coldFinished.length) * 100) : 100,
      avgDelayMinutes: 0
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

  /* ---------- 定时任务手动触发 ---------- */
  app.post('/api/admin/sla-alerts/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    let added = 0;
    for (const o of db.state.orders) {
      if (o.status !== 'SHIPPED' || !o.expectedArrivalTime) continue;
      if (parseTime(o.expectedArrivalTime) >= Date.now()) continue;
      if (db.state.slaAlerts.some((a) => a.orderId === o.id)) continue;
      const overdue = Math.round((Date.now() - parseTime(o.expectedArrivalTime)) / 60e3);
      db.state.slaAlerts.push({
        id: db.nextId('slaAlerts'), orderId: o.id, orderNo: o.orderNo, merchantId: o.merchantId,
        expectedArrivalTime: o.expectedArrivalTime, overdueMinutes: overdue, status: 'PENDING',
        createdAt: Date.now(), handledAt: null
      });
      const m = db.state.merchants.find((x) => x.id === o.merchantId);
      if (m) {
        D.pushNotification(m.userId, 'SLA_ALERT', '订单履约超时提醒',
          `订单 ${o.orderNo} 已超预计送达 ${overdue} 分钟，请及时跟进配送`, `/merchant/orders?orderNo=${o.orderNo}`, `SLA_ALERT:${o.id}`);
      }
      added++;
    }
    db.save();
    ctx.ok(added);
  });

  app.post('/api/admin/refund-audit/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    let reminded = 0;
    let autoApproved = 0;
    const now = Date.now();
    for (const r of db.state.refunds.filter((x) => x.status === 'APPLIED')) {
      const applied = parseTime(r.applyTime);
      if (now - applied > 48 * 3600e3) {
        // 自动同意（复用商家审核同口径）
        const o = db.state.orders.find((x) => x.id === r.orderId);
        if (o && o.refundStatus === 'APPLIED') {
          o.refundStatus = 'APPROVED';
          o.refundAuditRemark = '平台超时自动同意';
          o.updatedAt = U.fmt(now);
          r.status = 'APPROVED';
          r.auditRemark = '平台超时自动同意';
          r.auditTime = U.fmt(now);
          const pay = db.state.payments.find((p) => p.orderId === o.id && ['SUCCESS', 'PARTIALLY_REFUNDED'].includes(p.status));
          if (r.kind === 'FULL') {
            if (pay) { pay.status = 'REFUNDED'; pay.refundNo = r.refundNo; pay.refundAmount = r.amount; pay.refundTime = U.fmt(now); }
            for (const it of db.state.orderItems.filter((i) => i.orderId === o.id)) {
              const p = D.P(it.productId);
              if (p) D.pushStockLog(p, it.quantity, 'ORDER_CANCEL', o.orderNo, '退款回补库存', o.userId);
            }
            if (o.couponIds) {
              for (const cid of String(o.couponIds).split(',').filter(Boolean)) {
                const uc = db.state.userCoupons.find((c) => c.id === Number(cid));
                if (uc && uc.status === 'USED') { uc.status = 'UNUSED'; uc.usedAt = null; uc.orderNo = null; }
              }
            }
            if (o.pointsUsed > 0) {
              const u = db.state.users.find((x) => x.id === o.userId);
              if (u) u.points += o.pointsUsed;
            }
            db.state.seckillOrders = db.state.seckillOrders.filter((s) => s.orderId !== o.id);
            db.state.presaleOrders = db.state.presaleOrders.filter((s) => s.orderId !== o.id);
            o.status = 'CANCELLED';
            o.refundStatus = 'REFUNDED';
            o.refundTime = U.fmt(now);
            r.status = 'REFUNDED';
            r.refundTime = U.fmt(now);
          } else {
            if (pay) {
              pay.status = 'PARTIALLY_REFUNDED';
              pay.refundNo = r.refundNo;
              pay.refundAmount = U.round2((pay.refundAmount || 0) + r.amount);
              pay.refundTime = U.fmt(now);
            }
            o.partialRefundAmount = U.round2((o.partialRefundAmount || 0) + r.amount);
            o.refundStatus = 'PARTIAL_REFUNDED';
            o.refundTime = U.fmt(now);
            for (const ri of db.state.refundItems.filter((x) => x.refundId === r.id)) {
              const p = D.P(ri.productId);
              if (p) D.pushStockLog(p, ri.quantity, 'REFUND_PARTIAL', o.orderNo, '部分退款回补库存', o.userId);
            }
            r.status = 'REFUNDED';
            r.refundTime = U.fmt(now);
          }
          autoApproved++;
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
    db.save();
    ctx.ok({ reminded, autoApproved });
  });

  app.post('/api/admin/auto-receive/scan', (ctx) => {
    ctx.requireRole('ADMIN');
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
        m.fund.balance = U.round2((m.fund.balance || 0) + amount);
        m.fund.totalSettled = U.round2((m.fund.totalSettled || 0) + net);
        m.fund.totalCommission = U.round2((m.fund.totalCommission || 0) + commission);
        db.state.settlements.push({
          id: db.nextId('settlements'), merchantId: m.id, orderNo: o.orderNo, type: 'SETTLE', refundNo: '',
          amount, commission, balanceAfter: m.fund.balance,
          remark: `订单自动确认收货结算（实付 ¥${o.payAmount.toFixed(2)}，佣金 ${Math.round((m.commissionRate || 0.05) * 100)}%）`,
          createdAt: U.fmt(now)
        });
      }
      count++;
    }
    db.save();
    ctx.ok(count);
  });

  app.post('/api/admin/points/expire-scan', (ctx) => {
    ctx.requireRole('ADMIN');
    let total = 0;
    const now = Date.now();
    for (const log of db.state.pointsLogs) {
      if (log.type !== 'EARN' || !log.expireAt || log.expired) continue;
      if (parseTime(log.expireAt) >= now) continue;
      const u = db.state.users.find((x) => x.id === log.userId);
      if (u && u.points > 0) {
        const deduct = Math.min(u.points, log.points);
        u.points -= deduct;
        total += deduct;
      }
      log.expired = true;
    }
    db.save();
    ctx.ok(total);
  });

  app.post('/api/admin/member-level/review', (ctx) => {
    ctx.requireRole('ADMIN');
    let changed = 0;
    const levels = [...db.state.memberLevels].sort((a, b) => b.growthMin - a.growthMin);
    for (const u of db.state.users) {
      const target = levels.find((l) => u.growth >= l.growthMin);
      if (target && target.id !== u.memberLevelId) {
        u.memberLevelId = target.id;
        changed++;
      }
    }
    db.save();
    ctx.ok(changed);
  });

  /* ---------- SLA 告警 ---------- */
  app.get('/api/admin/sla-alerts', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.slaAlerts];
    if (ctx.q('status')) list = list.filter((a) => a.status === ctx.q('status'));
    list.sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1)).slice(0, 200);
    ctx.ok(list.map((a) => ({ ...a })));
  });

  app.put('/api/admin/sla-alerts/:id/handle', (ctx) => {
    ctx.requireRole('ADMIN');
    const a = db.state.slaAlerts.find((x) => x.id === Number(ctx.params.id));
    if (!a) throw biz('告警不存在');
    if (a.status !== 'PENDING') throw biz('该告警已处理');
    a.status = 'HANDLED';
    a.handledAt = U.fmt(Date.now());
    db.save();
    ctx.ok(null);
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

    ctx.ok({ productRank, categorySales, merchantRank, userRank, dailyTrend, reviewStat });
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

  /* ---------- 提现审核 ---------- */
  app.get('/api/admin/withdrawals', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.withdrawals];
    if (ctx.q('status')) list = list.filter((w) => w.status === ctx.q('status'));
    list.sort((a, b) => b.id - a.id).slice(0, 200);
    ctx.ok(list.map((w) => ({ ...w })));
  });

  app.post('/api/admin/withdrawals/:id/audit', (ctx) => {
    ctx.requireRole('ADMIN');
    const w = db.state.withdrawals.find((x) => x.id === Number(ctx.params.id));
    if (!w) throw biz('提现单不存在');
    if (w.status !== 'APPLIED') throw biz('该提现单已审核，请勿重复操作');
    const approve = U.toBool(ctx.body.approve);
    const remark = ctx.body.remark || (approve ? '审核通过，已打款' : '审核驳回');
    const m = db.state.merchants.find((x) => x.id === w.merchantId);
    const now = U.fmt(Date.now());
    w.status = approve ? 'PAID' : 'REJECTED';
    w.auditRemark = remark;
    w.auditTime = now;
    if (m) {
      if (approve) {
        m.fund.frozenBalance = U.round2(Math.max(0, (m.fund.frozenBalance || 0) - w.amount));
        m.fund.totalWithdrawn = U.round2((m.fund.totalWithdrawn || 0) + w.amount);
      } else {
        m.fund.frozenBalance = U.round2(Math.max(0, (m.fund.frozenBalance || 0) - w.amount));
        m.fund.balance = U.round2((m.fund.balance || 0) + w.amount);
      }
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

  app.post('/api/admin/invoices/:id/issue', (ctx) => {
    ctx.requireRole('ADMIN');
    const inv = db.state.invoices.find((x) => x.id === Number(ctx.params.id));
    if (!inv) throw biz('发票不存在');
    if (inv.status !== 'APPLIED') throw biz('仅待开票状态的发票可开具');
    inv.status = 'ISSUED';
    inv.invoiceNo = `FP${compact()}${U.randCode(6)}`;
    inv.issueTime = U.fmt(Date.now());
    // 通知用户：发票已开具，可到我的发票查看/下载
    D.pushNotification(inv.userId, 'INVOICE', '发票已开具',
      `您的电子发票已开好（号码 ${inv.invoiceNo}，金额 ¥${Number(inv.amount).toFixed(2)}），前往「我的发票」查看下载`,
      '/invoices', `INV_ISSUED:${inv.id}`);
    db.save();
    ctx.ok({ ...inv });
  });

  app.post('/api/admin/invoices/:id/cancel', (ctx) => {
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
    db.save();
    ctx.ok(null);
  });
};
