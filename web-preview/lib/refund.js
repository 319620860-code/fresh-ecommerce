'use strict';
/**
 * 退款执行内核：商家审核同意 与 平台介入判退 共用同一套资金/库存/积分逻辑，
 * 避免两条审批路径各写一份后逐渐分叉（全额取消订单、部分回补库存、积分回退、结算冲回）。
 */
const db = require('./store');
const U = require('./util');
const D = require('./domain');
const RC = require('./rider-capacity');

function nowStr() {
  return U.fmt(Date.now());
}

/** 取消订单的资产回退（券 / 积分 / 库存 / 活动名额） */
function restoreAssets(order) {
  for (const it of db.state.orderItems.filter((i) => i.orderId === order.id)) {
    const p = D.P(it.productId);
    if (p) D.pushStockLog(p, it.quantity, 'ORDER_CANCEL', order.orderNo, '取消订单回补库存', order.userId);
  }
  if (order.couponIds) {
    for (const cid of String(order.couponIds).split(',').filter(Boolean)) {
      const uc = db.state.userCoupons.find((c) => c.id === Number(cid));
      if (uc && uc.status === 'USED') { uc.status = 'UNUSED'; uc.usedAt = null; uc.orderNo = null; }
    }
  }
  if (order.pointsUsed > 0) {
    const u = db.state.users.find((x) => x.id === order.userId);
    if (u) {
      u.points += order.pointsUsed;
      db.state.pointsLogs.push({
        id: db.nextId('pointsLogs'), userId: u.id, type: 'REFUND', points: order.pointsUsed,
        bizNo: order.orderNo, remark: '订单取消积分回退', expireAt: null, createdAt: nowStr()
      });
    }
  }
  db.state.seckillOrders = db.state.seckillOrders.filter((s) => s.orderId !== order.id);
  db.state.presaleOrders = db.state.presaleOrders.filter((s) => s.orderId !== order.id);
}

function redFlushInvoice(order) {
  for (const inv of db.state.invoices) {
    if (inv.orderId === order.id && inv.status === 'ISSUED') {
      inv.status = 'CANCELLED';
      inv.cancelTime = nowStr();
    }
  }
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
      pay.refundAmount = refund.amount;
      pay.refundTime = now;
    }
    restoreAssets(order);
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
    }
    order.partialRefundAmount = U.round2((order.partialRefundAmount || 0) + refund.amount);
    order.refundStatus = 'PARTIAL_REFUNDED';
    order.refundTime = now;
    order.updatedAt = now;
    // 库存按行回补
    for (const ri of db.state.refundItems.filter((x) => x.refundId === refund.id)) {
      const p = D.P(ri.productId);
      if (p) D.pushStockLog(p, ri.quantity, 'REFUND_PARTIAL', order.orderNo, '部分退款回补库存', order.userId);
    }
    // 积分按比例回退
    if (order.pointsUsed > 0 && order.payAmount > 0) {
      const back = Math.round(order.pointsUsed * (refund.amount / order.payAmount));
      if (back > 0) {
        const u = db.state.users.find((x) => x.id === order.userId);
        if (u) {
          u.points += back;
          db.state.pointsLogs.push({
            id: db.nextId('pointsLogs'), userId: u.id, type: 'REFUND', points: back,
            bizNo: order.orderNo, remark: '部分退款积分回退', expireAt: null, createdAt: now
          });
        }
      }
    }
    // 已结算订单：按比例冲回
    const settled = db.state.settlements.find((s) => s.orderNo === order.orderNo && s.type === 'SETTLE' && !s.refundNo);
    if (settled) {
      const m = db.state.merchants.find((x) => x.id === order.merchantId);
      const rate = (m && m.commissionRate) || 0.05;
      const back = U.round2(refund.amount * (1 - rate));
      if (m) {
        m.fund.balance = U.round2(Math.max(0, (m.fund.balance || 0) - back));
        db.state.settlements.push({
          id: db.nextId('settlements'), merchantId: m.id, orderNo: order.orderNo, type: 'REFUND_BACK',
          refundNo: refund.refundNo, amount: -back, commission: 0, balanceAfter: m.fund.balance,
          remark: `订单部分退款冲回（退款 ¥${refund.amount.toFixed(2)}）`, createdAt: now
        });
      }
    }
    refund.status = 'REFUNDED';
    refund.refundTime = now;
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

/** 订单剩余可退/可赔金额（扣除已部分退款与已赔付） */
function remainingRefundable(order) {
  return U.round2(Math.max(0,
    (order.payAmount || 0) - (order.partialRefundAmount || 0) - (order.compensateAmount || 0)
  ));
}

/**
 * 精准赔付：只向用户退回指定金额，不取消订单、不回补库存、不释放券/积分
 * （与后端 OrderService#compensate 同口径）。
 */
function compensate(order, amount, reason, opts = {}) {
  const now = nowStr();
  const refundNo = `RC${U.fmt(now).replace(/[-: ]/g, '')}${U.randCode(6)}`;
  const pay = db.state.payments.find((p) => p.orderId === order.id && ['SUCCESS', 'PARTIALLY_REFUNDED'].includes(p.status));
  db.state.payments.push({
    id: db.nextId('payments'),
    payNo: `COMP${String(Date.now() % 10000000000)}`,
    orderId: order.id,
    channel: pay ? pay.channel : 'MOCK',
    amount,
    status: 'REFUNDED',
    mock: 1,
    refundNo,
    refundAmount: amount,
    refundTime: now,
    createdAt: now
  });
  order.compensateAmount = U.round2((order.compensateAmount || 0) + amount);
  order.updatedAt = now;
  if (opts.notify !== false) {
    D.pushNotification(order.userId, 'ORDER', opts.title || '平台赔付已到账',
      opts.content || `订单 ${order.orderNo} 赔付 ¥${amount.toFixed(2)}（${reason}）已原路退回。`,
      opts.link || `/order/${order.orderNo}`, opts.bizNo || `COMPENSATE:${refundNo}`);
  }
  return refundNo;
}

module.exports = { restoreAssets, redFlushInvoice, executeApprovedRefund, approveRefund, remainingRefundable, compensate };
