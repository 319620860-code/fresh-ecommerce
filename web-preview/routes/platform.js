'use strict';
/**
 * 平台介入工单：用户侧「联系平台」→ 平台核实 → 先行退款 / 责令商家限时处理 / 驳回。
 *
 * 关键口径：
 * - 退款金额与介入类型由服务端依据订单事实核算，前端传入仅作申请意向；
 * - 同一订单同时只允许一条处理中（PENDING/PROCESSING）工单；
 * - 退款复用 lib/refund 的商家审批同款资金内核，避免两条路径行为分叉。
 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const R = require('../lib/refund');
const { biz } = require('../lib/core');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const compact = (d = Date.now()) => U.fmt(d).replace(/[-:]/g, '').replace(' ', '');
const PAID_STATUSES = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];
const ACTIVE_STATUSES = ['PENDING', 'PROCESSING'];
const SEVERE_DELAY_MINUTES = 60;

const TYPE_TEXT = {
  DELAY: '配送严重超时',
  REFUND_REJECTED: '商家拒绝退款',
  AFTERSALE_REJECTED: '售后被拒',
  OTHER: '其他问题'
};
const STATUS_TEXT = {
  PENDING: '待平台处理',
  PROCESSING: '已责令商家处理',
  RESOLVED_REFUND: '平台已退款',
  REJECTED: '平台驳回',
  CLOSED: '已关闭'
};
const SOURCE_TEXT = {
  USER_APPLY: '用户申请',
  SYSTEM_DETECTED: '系统识别'
};

/** 超时分钟数：在途按当前时间算，已完成按签收时间算 */
function delayMinutesOf(order) {
  if (order.delayMinutes > 0) return order.delayMinutes;
  if (!order.expectedArrivalTime) return 0;
  const eta = parseTime(order.expectedArrivalTime);
  const end = ['DELIVERED', 'COMPLETED'].includes(order.status) && order.receiveTime
    ? parseTime(order.receiveTime)
    : Date.now();
  return Math.max(0, Math.round((end - eta) / 60e3));
}

function latestRejectedRefund(order) {
  return db.state.refunds
    .filter((r) => r.orderId === order.id && r.status === 'REJECTED')
    .sort((a, b) => b.id - a.id)[0] || null;
}

function latestRejectedAftersale(order) {
  return db.state.aftersaleTickets
    .filter((t) => t.orderId === order.id && t.status === 'REJECTED')
    .sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1))[0] || null;
}

/** 系统识别可介入类型（按优先级：已驳回退款 > 售后被拒 > 严重超时 > 其他） */
function detectType(order) {
  if (latestRejectedRefund(order)) return 'REFUND_REJECTED';
  if (latestRejectedAftersale(order)) return 'AFTERSALE_REJECTED';
  if (delayMinutesOf(order) >= SEVERE_DELAY_MINUTES) return 'DELAY';
  return 'OTHER';
}

function activeTicket(orderId) {
  return db.state.platformTickets.find(
    (t) => t.orderId === orderId && ACTIVE_STATUSES.includes(t.status)
  ) || null;
}

function userVO(t) {
  return {
    id: t.id,
    ticketNo: t.ticketNo,
    orderNo: t.orderNo,
    type: t.type,
    typeText: TYPE_TEXT[t.type] || t.type,
    status: t.status,
    statusText: STATUS_TEXT[t.status] || t.status,
    sourceText: SOURCE_TEXT[t.source] || t.source,
    reason: t.reason,
    refundAmount: t.refundAmount,
    refundNo: t.refundNo,
    handleRemark: t.handleRemark,
    delayMinutes: t.delayMinutes,
    slaDeadline: t.slaDeadline,
    createdAt: t.createdAt,
    handledAt: t.handledAt,
    active: ACTIVE_STATUSES.includes(t.status)
  };
}

function adminVO(t) {
  const order = db.state.orders.find((o) => o.id === t.orderId) || null;
  const user = db.state.users.find((u) => u.id === t.userId) || null;
  const merchant = db.state.merchants.find((m) => m.id === t.merchantId) || null;
  const active = ACTIVE_STATUSES.includes(t.status);
  const overdue = active && t.slaDeadline && parseTime(t.slaDeadline) < Date.now();
  return {
    ...userVO(t),
    userId: t.userId,
    userName: user ? (user.nickname || user.username) : '',
    userPhone: user ? U.maskPhone(user.phone) : '',
    merchantId: t.merchantId,
    merchantName: merchant ? merchant.shopName : '',
    orderStatus: order ? order.status : null,
    orderStatusText: order ? (D.STATUS_TEXT[order.status] || order.status) : '',
    orderPayAmount: order ? order.payAmount : null,
    receiverName: order ? U.maskName(order.receiverName) : '',
    receiverPhone: order ? U.maskPhone(order.receiverPhone) : '',
    overdue: !!overdue,
    ageMinutes: Math.max(0, Math.round((Date.now() - parseTime(t.createdAt)) / 60e3)),
    handledBy: t.handledBy
  };
}

function notifyMerchant(order, ticket, title, content, event) {
  const merchant = db.state.merchants.find((m) => m.id === order.merchantId);
  if (!merchant) return;
  // bizNo 按事件区分，否则 pushNotification 的幂等会吞掉后续的责令/结果通知
  D.pushNotification(merchant.userId, 'ORDER', title, content,
    `/merchant/orders?orderNo=${order.orderNo}`, `PLATFORM_TICKET_M:${ticket.ticketNo}:${event}`);
}

module.exports = function register(app) {
  /* ---------- 用户：发起平台介入 ---------- */
  app.post('/api/platform-tickets', (ctx) => {
    const u = ctx.requireUser();
    const body = ctx.body || {};
    const order = db.state.orders.find((o) => o.orderNo === body.orderNo && o.userId === u.id);
    if (!order) throw biz('订单不存在');
    if (!PAID_STATUSES.includes(order.status)) {
      throw biz('仅已支付订单可申请平台介入，未支付订单请直接取消');
    }
    const running = activeTicket(order.id);
    if (running) throw biz(`该订单已有处理中的平台工单（${running.ticketNo}），请勿重复提交`);

    const reason = String(body.reason || '').trim();
    if (reason.length < 10) throw biz('请补充问题描述（至少 10 个字），便于平台核实');
    if (body.contactPhone && !/^1\d{10}$/.test(String(body.contactPhone))) {
      throw biz('联系电话格式不正确');
    }

    const detected = detectType(order);
    const requested = body.type ? String(body.type) : '';
    if (requested && !TYPE_TEXT[requested]) throw biz('无效的介入类型');
    const type = requested || detected;
    // 服务端按订单事实校验申请类型，金额一律由服务端核算
    if (type === 'DELAY' && delayMinutesOf(order) < SEVERE_DELAY_MINUTES) {
      throw biz(`当前订单未达到严重超时（≥${SEVERE_DELAY_MINUTES} 分钟）标准，如有其他问题请选择「其他问题」`);
    }
    if (type === 'REFUND_REJECTED' && (!latestRejectedRefund(order) || order.refundStatus !== 'REJECTED')) {
      throw biz('当前订单没有处于「商家已驳回」状态的退款申请（如已重新申请，请等待商家审核）');
    }
    if (type === 'AFTERSALE_REJECTED' && !latestRejectedAftersale(order)) {
      throw biz('当前订单没有已被商家拒绝的售后工单');
    }

    let refundAmount = 0;
    if (type === 'REFUND_REJECTED') {
      const refund = latestRejectedRefund(order);
      refundAmount = Math.min(R.remainingRefundable(order), U.round2(refund.amount || 0));
    } else if (type === 'AFTERSALE_REJECTED') {
      const ticket = latestRejectedAftersale(order);
      const wanted = ticket.refundDiff != null ? ticket.refundDiff : ticket.applyAmount;
      refundAmount = Math.min(R.remainingRefundable(order), U.round2(wanted || 0));
    } else if (type === 'DELAY') {
      const freight = order.freightAmount || 0;
      refundAmount = Math.min(R.remainingRefundable(order), U.round2(Math.max(freight, 5)));
    }

    const now = Date.now();
    const ticket = {
      id: db.nextId('platformTickets'),
      ticketNo: `PT${compact()}${U.randCode(4)}`,
      orderId: order.id,
      orderNo: order.orderNo,
      userId: u.id,
      merchantId: order.merchantId,
      type,
      source: requested ? 'USER_APPLY' : 'SYSTEM_DETECTED',
      userRequestedType: requested || null,
      reason,
      contactPhone: body.contactPhone ? String(body.contactPhone) : order.receiverPhone || null,
      status: 'PENDING',
      refundAmount,
      refundNo: null,
      handleRemark: null,
      handledBy: null,
      delayMinutes: delayMinutesOf(order),
      slaDeadline: U.fmt(now + 24 * 3600e3),
      createdAt: U.fmt(now),
      handledAt: null,
      urgedAt: null
    };
    db.state.platformTickets.push(ticket);
    D.pushNotification(u.id, 'ORDER', '平台已受理你的介入申请',
      `订单 ${order.orderNo} 的「${TYPE_TEXT[type]}」介入工单 ${ticket.ticketNo} 已受理，平台将在 24 小时内核实处理，结果会在此通知。`,
      `/order/${order.orderNo}`, `PLATFORM_TICKET:${ticket.ticketNo}`);
    notifyMerchant(order, ticket, '平台介入提醒',
      `订单 ${order.orderNo} 用户申请平台介入（${TYPE_TEXT[type]}）：${reason}。请配合平台核实，平台最长 24 小时内会作出处理。`, 'CREATE');
    db.save();
    ctx.ok(userVO(ticket));
  });

  /* ---------- 用户：我的平台介入工单 ---------- */
  app.get('/api/platform-tickets', (ctx) => {
    const u = ctx.requireUser();
    let list = db.state.platformTickets.filter((t) => t.userId === u.id);
    if (ctx.q('orderNo')) list = list.filter((t) => t.orderNo === ctx.q('orderNo'));
    list = [...list].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    ctx.ok(list.map(userVO));
  });

  /* ---------- 平台：工单列表 ---------- */
  app.get('/api/admin/platform-tickets', (ctx) => {
    ctx.requireRole('ADMIN');
    let list = [...db.state.platformTickets];
    const status = ctx.q('status');
    if (status === 'ACTIVE') list = list.filter((t) => ACTIVE_STATUSES.includes(t.status));
    else if (status) list = list.filter((t) => t.status === status);
    if (ctx.q('orderNo')) list = list.filter((t) => t.orderNo === ctx.q('orderNo'));
    list.sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    ctx.ok(list.slice(0, 200).map(adminVO));
  });

  /* ---------- 平台：处理工单 ---------- */
  app.post('/api/admin/platform-tickets/:ticketNo/handle', (ctx) => {
    const admin = ctx.requireRole('ADMIN');
    const t = db.state.platformTickets.find((x) => x.ticketNo === ctx.params.ticketNo);
    if (!t) throw biz('工单不存在');
    if (!ACTIVE_STATUSES.includes(t.status)) throw biz('该工单已处理完成，请勿重复操作');
    const body = ctx.body || {};
    const action = String(body.action || '').toUpperCase();
    const remark = String(body.remark || '').trim();
    const order = db.state.orders.find((o) => o.id === t.orderId);
    if (!order) throw biz('关联订单不存在');
    const now = Date.now();
    const nowText = U.fmt(now);
    const opName = admin.nickname || admin.username || `管理员${admin.id}`;

    if (action === 'URGE') {
      if (remark.length < 2) throw biz('请填写责令商家处理的说明');
      t.status = 'PROCESSING';
      t.handleRemark = remark;
      t.handledBy = opName;
      t.urgedAt = nowText;
      t.slaDeadline = U.fmt(now + 24 * 3600e3);
      D.pushNotification(t.userId, 'ORDER', '平台已责令商家限时处理',
        `订单 ${order.orderNo} 的介入工单 ${t.ticketNo}：平台已责令商家在 24 小时内处理，逾期平台将直接介入。`,
        `/order/${order.orderNo}`, `PLATFORM_URGE:${t.ticketNo}`);
      notifyMerchant(order, t, '平台责令限时处理',
        `订单 ${order.orderNo} 的介入工单 ${t.ticketNo} 已被平台责令处理：${remark}。请在 24 小时内联系用户并给出处理结果，逾期平台将直接判退。`, 'URGE');
      db.save();
      ctx.ok(adminVO(t));
      return;
    }

    if (action === 'REJECT') {
      if (remark.length < 4) throw biz('驳回介入必须填写理由（至少 4 个字）');
      t.status = 'REJECTED';
      t.handleRemark = remark;
      t.handledBy = opName;
      t.handledAt = nowText;
      D.pushNotification(t.userId, 'ORDER', '平台介入结果：未支持本次申请',
        `订单 ${order.orderNo} 的介入工单 ${t.ticketNo} 经平台核实：${remark}。如仍有异议，可补充证据后再次联系我们。`,
        `/order/${order.orderNo}`, `PLATFORM_RESULT:${t.ticketNo}`);
      db.save();
      ctx.ok(adminVO(t));
      return;
    }

    if (action !== 'REFUND') throw biz('无效的处理动作');

    let refundNo = null;
    if (t.type === 'REFUND_REJECTED') {
      if (order.refundStatus !== 'REJECTED') {
        throw biz('订单退款状态已变化（用户可能已重新申请），请刷新后重新核实');
      }
      const refund = latestRejectedRefund(order);
      if (!refund) throw biz('原退款单已不存在或状态已变更，无法执行退款');
      const remaining = R.remainingRefundable(order);
      if (remaining <= 0) throw biz('该订单已无可退金额');
      // 超额不能静默缩额赔付：用户拿到不足额、工单却已标办结，没有复核入口
      // （DELAY/OTHER 分支一直是抛错拦下的，这两条漏了；与 Java 同口径改为拒赔并指路）。
      if (U.round2(refund.amount || 0) > remaining) {
        throw biz(`该退款金额已超出剩余可退额度（¥${remaining.toFixed(2)}），请改为责令商家处理`);
      }
      R.approveRefund(order, refund, remark || '平台介入判定商家退款', {
        notify: false,
        link: `/order/${order.orderNo}`
      });
      refundNo = refund.refundNo;
      t.refundAmount = U.round2(refund.amount);
    } else if (t.type === 'AFTERSALE_REJECTED') {
      const ticket = latestRejectedAftersale(order);
      const remaining = R.remainingRefundable(order);
      const wanted = ticket ? U.round2((ticket.refundDiff != null ? ticket.refundDiff : ticket.applyAmount) || 0) : 0;
      const amount = Math.min(remaining, wanted || U.round2(body.refundAmount || 0));
      if (amount <= 0) throw biz('该售后工单未核算出可退金额，请驳回并引导用户补充凭证');
      refundNo = R.compensate(order, amount, remark || '平台介入判定售后赔付', {
        notify: false,
        link: `/order/${order.orderNo}`
      });
      if (ticket) {
        ticket.status = 'REFUNDED';
        ticket.refundNo = refundNo;
        ticket.handleRemark = `平台介入：${remark || '商家处理不当，平台判定退款'}`;
        ticket.handledAt = nowText;
      }
      t.refundAmount = amount;
    } else {
      // DELAY / OTHER：按工单核算金额赔付；OTHER 未核算时允许处理人填写
      const remaining = R.remainingRefundable(order);
      let amount = t.refundAmount > 0 ? t.refundAmount : U.round2(body.refundAmount || 0);
      if (amount <= 0) throw biz('该工单未核算出可退金额，请填写本次退款金额');
      if (amount > remaining) throw biz(`退款金额超出剩余可退额度（¥${remaining.toFixed(2)}）`);
      amount = U.round2(amount);
      refundNo = R.compensate(order, amount, remark || '平台介入判定赔付', {
        notify: false,
        link: `/order/${order.orderNo}`
      });
      t.refundAmount = amount;
    }

    t.status = 'RESOLVED_REFUND';
    t.refundNo = refundNo;
    t.handleRemark = remark || '平台介入后已退款';
    t.handledBy = opName;
    t.handledAt = nowText;
    D.pushNotification(t.userId, 'ORDER', '平台介入处理完成：已退款',
      `订单 ${order.orderNo} 的介入工单 ${t.ticketNo} 已由平台处理，退款 ¥${Number(t.refundAmount).toFixed(2)} 已原路退回（退款单号 ${refundNo}）。`,
      `/order/${order.orderNo}`, `PLATFORM_RESULT:${t.ticketNo}`);
    notifyMerchant(order, t, '平台介入处理完成',
      `订单 ${order.orderNo} 的介入工单 ${t.ticketNo} 平台已判定退款 ¥${Number(t.refundAmount).toFixed(2)}，处理说明：${t.handleRemark}。`, 'RESULT');
    db.save();
    ctx.ok(adminVO(t));
  });
};
