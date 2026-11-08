'use strict';
/**
 * 退款执行内核：商家审核同意 与 平台介入判退 共用同一套资金/库存/积分逻辑，
 * 避免两条审批路径各写一份后逐渐分叉（全额取消订单、部分回补库存、积分回退、结算冲回）。
 */
const db = require('./store');
const U = require('./util');
const GR = require('./green');
const D = require('./domain');
const RC = require('./rider-capacity');
const ALI = require('./alipay');
const { biz } = require('./core');

/**
 * 真实支付宝出金：本地台账先落，网关受理结果异步回填。
 * 失败不静默——标 gatewayStatus 并给管理员发一条人工核对通知
 * （与 Java 侧 OrderServiceImpl 退款段的 log.error + 退款查询确认同一口径）。
 */
function notifyGatewayReview(order, amount, refundNo, why) {
  const admin = db.state.users.find((u) => u.role === 'ADMIN');
  if (!admin) return;
  D.pushNotification(admin.id, 'SYSTEM', '退款需人工核对',
    `订单 ${order.orderNo} 业务侧已退款 ¥${Number(amount).toFixed(2)}（退款单 ${refundNo}），但支付宝未确认出金：${why}。请到支付宝商户平台核对后手工退款。`,
    '/admin/finance', `REFUND_REVIEW:${refundNo}`);
}

function pushAlipayRefund(order, pay, amount, refundNo, reason) {
  if (!pay || pay.channel !== 'ALIPAY' || !ALI.enabled()) return false;
  pay.gateway = 'ALIPAY';
  pay.gatewayStatus = 'PENDING';
  pay.refundRequestNo = refundNo;
  pay.mock = 0;
  ALI.refund(pay.payNo, amount, refundNo, reason)
    .then((r) => {
      if (r.accepted && r.fundChange === 'Y') {
        pay.gatewayStatus = 'SUCCESS';
        pay.gatewayTradeNo = r.tradeNo || pay.gatewayTradeNo || null;
        pay.gatewayFundChange = r.fundChange;
        pay.gatewayRefundFee = r.refundFee;
      } else if (r.accepted) {
        // 受理但 fund_change 非 Y：必须再查一次退款状态，不能推断成功
        return ALI.refundQuery(pay.payNo, refundNo).then((q) => {
          pay.gatewayStatus = q.refunded ? 'SUCCESS' : 'UNKNOWN';
          pay.gatewayTradeNo = q.tradeNo || pay.gatewayTradeNo || null;
          if (!q.refunded) notifyGatewayReview(order, amount, refundNo, q.subMsg || '资金未确认变化');
        });
      } else {
        pay.gatewayStatus = 'FAILED';
        pay.gatewayError = `${r.subCode || r.code || ''} ${r.subMsg || ''}`.trim() || '网关未受理';
        notifyGatewayReview(order, amount, refundNo, pay.gatewayError);
      }
    })
    .catch((e) => {
      pay.gatewayStatus = 'FAILED';
      pay.gatewayError = e.message;
      notifyGatewayReview(order, amount, refundNo, e.message);
    })
    .finally(() => {
      try { db.save(); } catch (e) { console.warn('[refund] 对账状态落盘失败:', e.message); }
    });
  return true;
}

function nowStr() {
  return U.fmt(Date.now());
}

/** 镜像时间串为「北京时间」文本，转 epoch 毫秒（与 routes/order.js 同口径） */
function parsePayTime(s) {
  const t = new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
  return Number.isNaN(t) ? null : t;
}

/**
 * 退还本单抵扣的积分（对齐真实后端 R-01 增量核算）。
 *
 * 同一订单可能先按比例退一部分、最终再退剩余：以该单已有 REFUND 流水合计为基线，
 * 只补差额，且累计上限恒为本单抵扣量 pointsUsed——否则「部分退款 + 整单退款」
 * 会退两次，凭空增发可再抵扣现金的积分（T15）。
 */
function refundPointsUsed(order, target, remark) {
  const used = order.pointsUsed || 0;
  if (used <= 0 || !(target > 0)) return 0;
  const refunded = db.state.pointsLogs
    .filter((l) => l.bizNo === order.orderNo && l.type === 'REFUND')
    .reduce((s, l) => s + (l.points || 0), 0);
  const delta = Math.min(target, used) - refunded;
  if (delta <= 0) return 0;
  const u = db.state.users.find((x) => x.id === order.userId);
  if (!u) return 0;
  u.points = (u.points || 0) + delta;
  db.state.pointsLogs.push({
    id: db.nextId('pointsLogs'), userId: u.id, type: 'REFUND', points: delta,
    bizNo: order.orderNo, remark, expireAt: null, createdAt: nowStr()
  });
  return delta;
}

/** 该单消费赠送的积分发放量（EARN 流水合计） */
function earnOf(order) {
  return db.state.pointsLogs
    .filter((l) => l.bizNo === order.orderNo && l.type === 'EARN')
    .reduce((s, l) => s + (l.points || 0), 0);
}

/**
 * 扣回该单消费赠送的积分（对齐真实后端：发放量从 EARN 流水读，累计扣回不超过发放量）。
 * 未支付即取消的订单没有 EARN 流水，自然不扣。
 */
function revokeEarnedPoints(order, target, remark) {
  const earned = earnOf(order);
  if (earned <= 0 || !(target > 0)) return 0;
  const revoked = db.state.pointsLogs
    .filter((l) => l.bizNo === order.orderNo && l.type === 'DEDUCT')
    .reduce((s, l) => s + Math.abs(l.points || 0), 0);
  const delta = Math.min(target, earned - revoked);
  if (delta <= 0) return 0;
  const u = db.state.users.find((x) => x.id === order.userId);
  if (!u) return 0;
  u.points = Math.max(0, (u.points || 0) - delta);
  db.state.pointsLogs.push({
    id: db.nextId('pointsLogs'), userId: u.id, type: 'DEDUCT', points: -delta,
    bizNo: order.orderNo, remark, expireAt: null, createdAt: nowStr()
  });
  return delta;
}

/**
 * 该订单各明细行「已退数量」（只统计已完成的退款单）。
 * 全额退款/取消回补库存与回退销量时必须减去它，否则先部分退款再整单退会重复回补（R-01）。
 */
function refundedQtyByItem(orderId) {
  const done = new Set(db.state.refunds
    .filter((r) => r.orderId === orderId && r.status === 'REFUNDED')
    .map((r) => r.id));
  const map = {};
  for (const ri of db.state.refundItems) {
    if (!done.has(ri.refundId)) continue;
    map[ri.orderItemId] = (map[ri.orderItemId] || 0) + (ri.quantity || 0);
  }
  return map;
}

/** 取消订单的资产回退（库存 / 销量 / 券 / 积分 / 活动名额）——与 Java executeRefundCore 同口径 */
function restoreAssets(order, stockRemark = '取消订单回补库存') {
  const refundedQty = refundedQtyByItem(order.id);
  // R-04：shipTime 非空 = 货已出仓，生鲜「仅退款不退货」不会回仓，回补即库存虚高 → 超卖
  const canRestock = !order.shipTime;
  // 销量是需求口径：只要真实支付过，退款就不该再算一次成交（R-06 兜底不为负）
  const paidAt = order.payTime ? parsePayTime(order.payTime) : null;
  const statDate = paidAt ? U.fmtDate(paidAt) : null;
  for (const it of db.state.orderItems.filter((i) => i.orderId === order.id)) {
    const remain = (it.quantity || 0) - (refundedQty[it.id] || 0);
    if (remain <= 0) continue;   // 该行已在之前的部分退款中退完
    const p = D.P(it.productId);
    if (!p) continue;
    if (canRestock) D.pushStockLog(p, remain, 'ORDER_CANCEL', order.orderNo, stockRemark, order.userId);
    if (paidAt) {
      p.sales = Math.max(0, (p.sales || 0) - remain);
      const row = db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === statDate);
      if (row) {
        row.qty = Math.max(0, (row.qty || 0) - remain);
        row.amount = U.round2(Math.max(0, (row.amount || 0) - (it.price || 0) * remain));
      }
    }
  }
  if (order.couponIds) {
    for (const cid of String(order.couponIds).split(',').filter(Boolean)) {
      const uc = db.state.userCoupons.find((c) => c.id === Number(cid));
      if (uc && uc.status === 'USED') { uc.status = 'UNUSED'; uc.usedAt = null; uc.orderNo = null; }
    }
  }
  if (order.pointsUsed > 0) {
    refundPointsUsed(order, order.pointsUsed, '订单取消/全额退款积分回退');
  }
  // 赠送积分随退款扣回（T15 同源：镜像此前完全不扣回，退款后积分净增）。
  // 不判断支付单状态：本函数在 FULL 分支里被调用时支付单已置 REFUNDED，门控必然落空；
  // 扣回量以该单 EARN 流水为上限（未支付即取消的单没有 EARN，天然不扣）。
  revokeEarnedPoints(order, earnOf(order), '全额退款扣回赠送积分');
  // 惜食盲盒：整单回退时回补 1 份（幂等标记；此前写在路由包装器里，FULL 退款走 lib 内部回退覆盖不到）
  if (!order._boxStockRestored) {
    const remark = order.remark || '';
    const tag = '[BLIND_BOX:';
    const bs = remark.indexOf(tag);
    const be = bs < 0 ? -1 : remark.indexOf(']', bs);
    if (be > bs) {
      const box = db.state.blindBoxes.find((x) => x.id === Number(remark.slice(bs + tag.length, be)));
      if (box) {
        box.stock = (box.stock || 0) + 1;
        order._boxStockRestored = 1;
      }
    }
  }
  // 秒杀/预售名额：删除参与记录 + 回滚活动已售数（否则整单退款后名额被永久占用）
  for (const s of db.state.seckillOrders.filter((x) => x.orderId === order.id)) {
    const sk = db.state.seckills.find((x) => x.id === s.activityId);
    if (sk && sk.soldCount > 0) sk.soldCount -= 1;
  }
  for (const s of db.state.presaleOrders.filter((x) => x.orderId === order.id)) {
    const ps = db.state.presales.find((x) => x.id === s.activityId);
    if (ps && ps.soldCount > 0) ps.soldCount -= 1;
  }
  db.state.seckillOrders = db.state.seckillOrders.filter((s) => s.orderId !== order.id);
  db.state.presaleOrders = db.state.presaleOrders.filter((s) => s.orderId !== order.id);
}

function redFlushInvoice(order) {
  // 待开（APPLIED）也要作废：只红冲 ISSUED，会让「先申请开票、后退款/赔付」的票按原实付开出（T14）
  for (const inv of db.state.invoices) {
    if (inv.orderId === order.id && ['APPLIED', 'ISSUED'].includes(inv.status)) {
      inv.status = 'CANCELLED';
      inv.cancelTime = nowStr();
      inv.remark = inv.remark || '订单退款/赔付后作废，请按净支付额重新申请';
    }
  }
}

/**
 * 已结算订单退款 → 冲回商家结算款（对齐 Java MerchantFundServiceImpl#reverseOnRefund）。
 *
 * 未结算（未确认收货）的单钱还在平台担保中，不产生冲回流水；已结算的单必须按同比例
 * 把货款从商家可提现余额里扣回。此前本逻辑只内联在 PARTIAL 分支一份，FULL 分支整单退款
 * 完全不扣——用户拿到全额退款、商家账面还留着货款可继续提现，平台一单两头出血（T32）。
 * 幂等靠 (orderNo, type='REFUND_BACK', refundNo)，与 Java 的唯一键同语义。
 */
function reverseSettlementOnRefund(order, refundAmount, refundNo) {
  if (!(refundAmount > 0)) return 0;
  const settled = db.state.settlements.some((s) => s.orderNo === order.orderNo && s.type === 'SETTLE');
  if (!settled) return 0;
  const dup = db.state.settlements.some((s) => s.orderNo === order.orderNo
    && s.type === 'REFUND_BACK' && (s.refundNo || '') === (refundNo || ''));
  if (dup) return 0;
  const m = db.state.merchants.find((x) => x.id === order.merchantId);
  if (!m) return 0;
  const rate = m.commissionRate || 0.05;
  const back = U.round2(refundAmount * (1 - rate));
  if (back <= 0) return 0;
  const fund = D.fundOf(m);
  fund.balance = U.round2(Math.max(0, (fund.balance || 0) - back));
  fund.totalSettled = U.round2((fund.totalSettled || 0) - back);
  db.state.settlements.push({
    id: db.nextId('settlements'), merchantId: m.id, orderNo: order.orderNo, type: 'REFUND_BACK',
    refundNo: refundNo || order.orderNo, amount: -back, commission: 0, balanceAfter: fund.balance,
    remark: `退款冲回（退款 ¥${U.round2(refundAmount).toFixed(2)}，按同比例扣减结算款）`, createdAt: nowStr()
  });
  return back;
}

/**
 * 执行一张已审批（APPROVED/REJECTED 待翻转）的退款单。
 * @param {object} order 订单
 * @param {object} refund order_refund 记录
 * @param {string} remark 审批备注
 * @param {{notify?: boolean, link?: string}} opts notify=false 时由调用方统一发平台介入通知
 */
function executeApprovedRefund(order, refund, remark, opts = {}) {
  if (!refund) throw new Error('退款单不存在');
  // 审批时二次封顶：申请后订单可能又发生补偿/部分退款，实退额不得超过剩余可退额度
  const remaining = remainingRefundable(order);
  if (refund.amount > remaining) refund.amount = remaining;
  if (refund.amount <= 0) throw biz('该订单累计退款/补偿已达实付金额，无法继续退款');
  const now = nowStr();
  const notify = opts.notify !== false;
  const link = opts.link || `/orders?orderNo=${order.orderNo}`;
  refund.status = 'APPROVED';
  refund.auditRemark = remark;
  refund.auditTime = now;
  const pay = db.state.payments.find((p) => p.orderId === order.id && ['SUCCESS', 'PARTIALLY_REFUNDED'].includes(p.status));
  if (refund.kind === 'FULL') {
    if (pay) {
      pay.status = 'REFUNDED';
      pay.refundNo = refund.refundNo;
      // 累计而非覆盖：先部分退款再整单退款时，覆盖会把退款总额写成最后一笔（T16）
      pay.refundAmount = U.round2((pay.refundAmount || 0) + refund.amount);
      pay.refundTime = now;
      pushAlipayRefund(order, pay, refund.amount, refund.refundNo, remark || '整单退款');
    }
    restoreAssets(order);
    // 绿账本：整单退款回收绿积分与减碳记录（与路由取消路径共用实现）
    GR.revokeForOrder(order);
    reverseSettlementOnRefund(order, refund.amount, refund.refundNo);
    order.status = 'CANCELLED';
    order.refundStatus = 'REFUNDED';
    order.refundTime = now;
    order.updatedAt = now;
    refund.status = 'REFUNDED';
    refund.refundTime = now;
    redFlushInvoice(order);
    RC.release(order.riderId);
    if (notify) {
      D.pushNotification(order.userId, 'ORDER', '退款成功',
        `订单 ${order.orderNo} 全额退款 ¥${refund.amount.toFixed(2)} 已原路退回`,
        link, `REFUND:${refund.refundNo}`);
    }
  } else {
    // 部分退款：订单状态不变，累计部分退款额
    if (pay) {
      pay.status = 'PARTIALLY_REFUNDED';
      pay.refundNo = refund.refundNo;
      pay.refundAmount = U.round2((pay.refundAmount || 0) + refund.amount);
      pay.refundTime = now;
      pushAlipayRefund(order, pay, refund.amount, refund.refundNo, remark || '部分退款');
    }
    order.partialRefundAmount = U.round2((order.partialRefundAmount || 0) + refund.amount);
    order.refundStatus = 'PARTIAL_REFUNDED';
    order.refundTime = now;
    order.updatedAt = now;
    // 库存/销量逆向两条独立口径：货已出仓（shipTime 非空）不回仓（R-04），
    // 但销量与日销汇总恒定回退（R-06），且必须命中「支付当日」那一行（T21 同口径）
    const statDate = order.payTime ? U.fmtDate(parsePayTime(order.payTime)) : null;
    for (const ri of db.state.refundItems.filter((x) => x.refundId === refund.id)) {
      const p = D.P(ri.productId);
      if (!p) continue;
      if (!order.shipTime) {
        D.pushStockLog(p, ri.quantity, 'REFUND_PARTIAL', order.orderNo, '部分退款回补库存', order.userId);
      }
      p.sales = Math.max(0, (p.sales || 0) - (ri.quantity || 0));
      const row = statDate
        ? db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === statDate)
        : null;
      if (row) {
        row.qty = Math.max(0, (row.qty || 0) - (ri.quantity || 0));
        row.amount = U.round2(Math.max(0, (row.amount || 0) - (ri.amount || 0)));
      }
    }
    // 积分按比例回退（增量封顶）与赠送积分按比例扣回
    if (order.pointsUsed > 0 && order.payAmount > 0) {
      // 向下取整（Java OrderServiceImpl:1414 同口径）：Math.round 会让按比例回退的积分
      // 比参考实现多发 1 分，多次部分退款累计还能超过当初发放的总额。
      refundPointsUsed(order, Math.floor(order.pointsUsed * (refund.amount / order.payAmount)), '部分退款积分回退');
    }
    if (order.payAmount > 0) {
      revokeEarnedPoints(order, Math.floor(earnOf(order) * (refund.amount / order.payAmount)), '部分退款按比例扣回赠送积分');
    }
    // 已结算订单：按比例冲回（收敛到 reverseSettlementOnRefund 单一实现，与 FULL 分支共用）
    reverseSettlementOnRefund(order, refund.amount, refund.refundNo);
    refund.status = 'REFUNDED';
    refund.refundTime = now;
    redFlushInvoice(order);
    if (notify) {
      D.pushNotification(order.userId, 'ORDER', '部分退款成功',
        `订单 ${order.orderNo} 部分退款 ¥${refund.amount.toFixed(2)} 已原路退回`,
        link, `REFUND:${refund.refundNo}`);
    }
  }
  return refund;
}

/**
 * 审批通过并执行退款（商家审核 / 平台介入共用）。
 * 平台介入时调用方先把 refund.status 从 REJECTED 传入，本函数负责翻转并执行。
 */
function approveRefund(order, refund, remark, opts = {}) {
  order.refundStatus = 'APPROVED';
  order.refundAuditRemark = remark;
  executeApprovedRefund(order, refund, remark, opts);
  return refund;
}

/**
 * 订单剩余可退/可赔金额：实付 - 该订单全部支付流水的已退累计（排除 DUP 重复支付冲销）。
 * 单源取流水（与 Java RefundService#outflowOf / compensableRemaining 同口径）。
 * 旧实现只减 order.partialRefundAmount + order.compensateAmount，而整单退款既不写这两个字段、
 * 只写 pay.refundAmount 与 order.refundAmount，于是「先开售后工单、再整单退款、最后商家处理工单」
 * 这条路能在全额退款之后又赔一笔（累计退款超出实付）。
 */
function remainingRefundable(order) {
  const refunded = (db.state.payments || [])
    .filter((p) => p.orderId === order.id && !String(p.refundNo || '').startsWith('DUP'))
    .reduce((s, p) => s + (Number(p.refundAmount) || 0), 0);
  return U.round2(Math.max(0, Number(order.payAmount || 0) - refunded));
}

/**
 * 精准赔付：只向用户退回指定金额，不取消订单、不回补库存、不释放券/积分
 * （与后端 OrderService#compensate 同口径）。
 */
function compensate(order, amount, reason, opts = {}) {
  const amt = U.round2(Number(amount) || 0);
  // 硬天花板：所有赔付出口（售后自动/人工、平台介入）共用，防止累计赔付超过实付（T5.1）
  const remaining = remainingRefundable(order);
  if (amt <= 0) throw biz('赔付金额必须大于 0');
  if (amt > remaining) {
    throw biz(`赔付金额超过订单剩余可赔额度 ¥${remaining.toFixed(2)}`);
  }
  const now = nowStr();
  // now 已是 U.fmt() 出来的字符串，再套一次 U.fmt 会解析成 NaN，
  // 赔付单号就变成 RCNaNNaNNaNNaNNaNNaNxxxxxx（对账与客服无从引用）
  const refundNo = `RC${String(now).replace(/[-: ]/g, '')}${U.randCode(6)}`;
  const pay = db.state.payments.find((p) => p.orderId === order.id && ['SUCCESS', 'PARTIALLY_REFUNDED'].includes(p.status));
  const realAlipay = !!pay && pay.channel === 'ALIPAY' && ALI.enabled();
  db.state.payments.push({
    id: db.nextId('payments'),
    // 纯时间戳单号并发必撞（同毫秒两笔赔付合成一条流水，对账无从拆分）
    payNo: `COMP${String(Date.now() % 10000000000)}${U.randCode(6)}`,
    orderId: order.id,
    channel: pay ? pay.channel : 'MOCK',
    amount: amt,
    status: 'REFUNDED',
    mock: realAlipay ? 0 : 1,
    refundNo,
    refundAmount: amt,
    refundTime: now,
    createdAt: now
  });
  pushAlipayRefund(order, pay, amt, refundNo, reason || '平台赔付');
  order.compensateAmount = U.round2((order.compensateAmount || 0) + amt);
  order.updatedAt = now;
  // 赔付同样减少商家应得：已结算订单按同比例冲回商家可提现余额。
  // 少了这一步，用户拿到赔付、商家账上货款不动，平台一单两头出血；幂等键沿用本次赔付单号。
  reverseSettlementOnRefund(order, amt, refundNo);
  // 赔付改变净支付额，待开/已开发票金额失真，作废后按新净额重开（T14）
  redFlushInvoice(order);
  if (opts.notify !== false) {
    D.pushNotification(order.userId, 'ORDER', opts.title || '平台赔付已到账',
      opts.content || `订单 ${order.orderNo} 赔付 ¥${amt.toFixed(2)}（${reason}）已原路退回。`,
      opts.link || `/order/${order.orderNo}`, opts.bizNo || `COMPENSATE:${refundNo}`);
  }
  return refundNo;
}

module.exports = {
  restoreAssets, redFlushInvoice, executeApprovedRefund, approveRefund, remainingRefundable, compensate,
  refundPointsUsed, revokeEarnedPoints, earnOf, reverseSettlementOnRefund, refundedQtyByItem
};
