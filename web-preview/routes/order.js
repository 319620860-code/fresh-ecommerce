'use strict';
/** 交易核心：订单状态机 / 支付 / 促销试算 */
const fs = require('fs');
const path = require('path');
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const TS = require('../lib/traffic-source');
const RC = require('../lib/rider-capacity');
const R = require('../lib/refund');
const SA = require('../lib/storage-advice');
const RCP = require('../lib/recipes');
const GR = require('../lib/green');
const IVN = require('../lib/invite');
const AM = require('../lib/amap');
const ALI = require('../lib/alipay');
const DL = require('../lib/delivery');
const JWT = require('../lib/jwt');
const { biz } = require('../lib/core');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const compact = (d = Date.now()) => U.fmt(d).replace(/[-:]/g, '').replace(' ', '');

// 冷链温区合规范围（与 ops.js 的 ZONE_RANGE 保持一致），用于判定轨迹/上报温度是否超温
const COLD_ZONE_RANGE = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] };

function paymentVO(p) {
  const order = db.state.orders.find((o) => o.id === p.orderId);
  const channel = p.channel || 'MOCK';
  return {
    id: p.id, payNo: p.payNo, orderId: p.orderId, orderNo: order ? order.orderNo : null,
    channel, amount: p.amount, status: p.status, mock: p.mock == null ? 1 : p.mock,
    transactionId: p.transactionId,
    codeUrl: p.status === 'PENDING'
      ? (p.codeUrl || (channel === 'ALIPAY' ? null : `mockpay://pay/${p.payNo}?channel=${channel}`))
      : null,
    paymentHtml: p.status === 'PENDING' && channel === 'ALIPAY' ? (p.paymentHtml || null) : null,
    createdAt: p.createdAt, paidAt: p.paidAt, refundNo: p.refundNo, refundAmount: p.refundAmount, refundTime: p.refundTime
  };
}

/**
 * 入账收尾（模拟确认与真实支付宝查询共用，避免长出两套支付状态机）：
 * 状态推进 + 温控复查 + 销量日报 + 积分成长值 + 半小时达拣货 + 绿色账本 + 邀请奖励。
 * 调用方负责 db.save()。商品失效复查留在模拟确认入口——真实单的钱已在网关侧扣定，
 * 此处拒绝对已扣款订单入账只会造成「已付款无记录」。
 */
function settlePaid(pay, o, u, transactionId) {
  const now = U.fmt(Date.now());
  pay.status = 'SUCCESS';
  // 真实支付宝单要保留网关返回的 trade_no；只有演示渠道才生成本地模拟流水号
  pay.transactionId = transactionId || (String(pay.channel || 'DEMO') + U.randCode(16));
  pay.paidAt = now;
  o.status = 'PAID';
  o.payTime = now;
  o.updatedAt = now;
  // 支付后温控复查：异常时立刻告知「暂缓发货 + 可无责退款」，而不是等商家点发货才暴露
  const paidItems = db.state.orderItems.filter((i) => i.orderId === o.id);
  const coldHold = D.coldChainIssue(paidItems.map((i) => i.productId));
  if (coldHold) {
    D.pushNotification(o.userId, 'ORDER', '温控异常，暂缓发货',
      `订单 ${o.orderNo} 因温控异常暂缓发货（「${coldHold.productName}」当前 ${coldHold.temp}℃，合规 ${coldHold.zoneMin}~${coldHold.zoneMax}℃），商家正在复检；超时可无责取消退款。`,
      `/order/${o.orderNo}`, `COLDHOLD:${o.orderNo}`);
  }
  // 累加销量与销量日报
  for (const it of db.state.orderItems.filter((i) => i.orderId === o.id)) {
    const p = D.P(it.productId);
    if (!p) continue;
    p.sales += it.quantity;
    const row = db.state.salesDaily.find((r) => r.productId === p.id && r.statDate === U.fmtDate(Date.now()));
    if (row) { row.qty += it.quantity; row.amount = U.round2(row.amount + it.price * it.quantity); }
    else {
      db.state.salesDaily.push({
        id: db.nextId('salesDaily'), productId: p.id, merchantId: p.merchantId, statDate: U.fmtDate(Date.now()),
        qty: it.quantity, amount: U.round2(it.price * it.quantity)
      });
    }
  }
  // 积分 / 成长值（会员日每周三积分双倍，与真实后端口径一致；成长值不翻倍）
  const level = D.memberLevel(u);
  const isMemberDay = new Date(Date.now() + 8 * 3600e3).getUTCDay() === 3;
  const earnBase = Math.floor(o.payAmount * level.pointsRate);
  const earn = isMemberDay && earnBase > 0 ? earnBase * 2 : earnBase;
  if (earn > 0) {
    u.points += earn;
    db.state.pointsLogs.push({
      id: db.nextId('pointsLogs'), userId: u.id, type: 'EARN', points: earn, bizNo: o.orderNo,
      remark: isMemberDay
        ? `订单消费赠送（${level.name} ${level.pointsRate} 倍，会员日双倍）`
        : `订单消费赠送（${level.name} ${level.pointsRate} 倍）`,
      expireAt: U.fmt(U.daysAfter(365)), createdAt: now
    });
  }
  // 成长值增量向下取整（Java MemberServiceImpl#grantOrderPoints 的 growthAdd 同口径）。
  // 原先对「累加后的总额」做 Math.round，除首单多发 1 点外，还会让成长值提前跨档——
  // 折扣与积分倍率随之提前升级，是可正向累积的套利。
  u.growth = (u.growth || 0) + Math.floor(o.payAmount);
  D.checkMemberUpgrade(u);
  D.pushNotification(u.id, 'ORDER', '支付成功', `订单 ${o.orderNo} 支付成功 ¥${o.payAmount.toFixed(2)}，获得 ${earn} 积分`, `/orders?orderNo=${o.orderNo}`, `PAID:${o.orderNo}`);
  // 半小时达：支付即自动拣货。
  // R-07 对齐（与 Java OrderServiceImpl 一致）：资格仅在下单时判定过，支付可能已跨过营业时段
  // （21:59 下单、22:30 支付），此处复判一次；不再满足（超时段/商家关闭/区域变更）则降级
  // 标准配送并通知用户，避免超时段仍自动拣货、承诺 30 分钟送达却必然违约。
  if (o.deliveryMode === 'HALF_HOUR' && o.status === 'PAID') {
    const m2 = db.state.merchants.find((x) => x.id === o.merchantId);
    const addr2 = db.state.addresses.find((a) => a.id === o.addressId);
    const zone2 = addr2 ? (db.state.deliveryZones || []).find((z) => z.city
      && (addr2.city.includes(z.city) || z.city.includes(addr2.city))) : null;
    const stillEligible = m2 && m2.halfHourEnabled === 1 && zone2
      && zone2.halfHourSupported === 1 && inBusinessHours(m2);
    if (stillEligible) {
      if (!o.pickingStarted) {
        o.pickingStarted = 1;
        o.packed = 1; // 与手动「完成拣货」幂等口径一致，避免后续重复追加「已打包」
        const cold = o.deliveryType === 'COLD_CHAIN' ? 3.5 : null;
        addTrace(o, '拣货中', '半小时达订单自动进入拣货', null, cold);
        addTrace(o, '已打包', '商品已完成分拣打包', null, o.deliveryType === 'COLD_CHAIN' ? 3.2 : null);
      }
    } else {
      o.deliveryMode = 'STANDARD';
      o.expectedArrivalTime = null;
      o.etaMinutes = null;
      D.pushNotification(o.userId, 'ORDER', '配送方式调整',
        `订单 ${o.orderNo} 因超出半小时达服务时段，已为您调整为标准配送，我们会尽快为您发货。`,
        `/order/${o.orderNo}`, `DELIVERY_DOWNGRADE:${o.orderNo}`);
    }
  }
  // 绿色账本：临期折扣成交的减碳记录与绿积分（订单号幂等）
  GR.awardForOrder(o);
  // 邀请奖励：好友首单支付后发放双向积分（幂等）
  IVN.rewardOnFirstPaid(o.userId);
}

/** 支付宝商品标题：取首件商品名 + 件数 + 订单号 */
function alipaySubject(o) {
  const items = db.state.orderItems.filter((i) => i.orderId === o.id);
  const first = items.length ? (D.P(items[0].productId) || {}).name : '';
  return `鲜达生鲜 ${first || '订单'}${items.length > 1 ? ' 等' + items.length + '件' : ''} ${o.orderNo}`.slice(0, 90);
}

/** 真实支付宝：向网关主动查询，验签通过且金额/单号相符才入账 */
async function syncAlipayPaid(pay, o, u) {
  const r = await ALI.query(pay.payNo, pay.amount);
  pay.lastQueryAt = Date.now();
  if (r.paid) {
    settlePaid(pay, o, u, r.tradeNo);
    db.save();
  }
  return r;
}

function inBusinessHours(m) {
  if (!m || !m.businessStart || !m.businessEnd) return false;
  const nowClock = U.fmtClock(Date.now());
  return nowClock >= m.businessStart && nowClock <= m.businessEnd;
}

function refundStatusText(status) {
  if (status === 'APPLIED') return '等待商家审核';
  if (status === 'APPROVED') return '审核通过，退款处理中';
  if (status === 'REFUNDED') return '退款已完成';
  if (status === 'REJECTED') return '商家已驳回';
  return status;
}

function ticketStatusText(status) {
  if (status === 'PENDING') return '平台已受理，等待处理';
  if (status === 'PROCESSING') return '平台处理中';
  if (status === 'RESOLVED_REFUND') return '平台已判定退款';
  if (status === 'REJECTED') return '平台未支持本次申请';
  return status || '处理中';
}

/**
 * 冷链覆盖判定（对齐 Java）：由城市 + 区县对照配送区域表算出，不再采信地址上的 inColdZone。
 * 旧实现只校验「用户勾了 + 城市在表里」，于是「成都市近郊（双流/温江/郫都）」这种
 * coldChainSupported=0 的区域照样能下冷链单；区县未命中任何区域也按不覆盖处理。
 */
function coldChainCovered(addr) {
  if (!addr) return false;
  return DL.evaluate(addr.city, addr.district).covered;
}

/**
 * 线上站在 sharecode 分享网关后：换设备/换 IP 打开不带 sharecode 的外链会被网关判「链接不完整」403，
 * 所以发给骑手的外链必须自带 sharecode。取值优先 PUBLIC_SHARE_CODE，否则复用 ALIPAY_RETURN_URL 里那一份。
 */
function siteShareCode() {
  const direct = String(process.env.PUBLIC_SHARE_CODE || '').trim();
  if (direct) return direct;
  const m = String(process.env.ALIPAY_RETURN_URL || '').match(/[?&]sharecode=([^&]+)/);
  return m ? decodeURIComponent(m[1]) : '';
}

function pendingAlipayOf(order) {
  if (!ALI.enabled()) return null;
  return db.state.payments.find(
    (p) => p.orderId === order.id && p.channel === 'ALIPAY' && p.status === 'PENDING'
  ) || null;
}

function cancelExpiredOrder(o, now) {
  o.status = 'CANCELLED';
  o.cancelReason = '支付超时自动取消';
  o.updatedAt = U.fmt(now);
  RC.release(o.riderId);
  // 与手动取消同一套资产回退：券、积分、库存流水、秒杀/预售参与名额。
  // 旧实现只回补库存，超时单会把券/积分/活动名额永久吃掉，与 Java 侧 systemCancel 不一致。
  restoreOrderAssets(o, '支付超时回补库存');
  for (const pay of db.state.payments) {
    if (pay.orderId === o.id && pay.status === 'PENDING') pay.status = 'FAILED';
  }
}

/** 配送节点流（商家「推进配送」与骑手端上报共用同一份定义，避免两套状态机） */
function deliveryFlow(o) {
  return o.deliveryMode === 'HALF_HOUR'
    ? [['配送中', '骑手正在为您配送'], ['已送达', '订单已送达，请确认收货']]
    : [['运输中', '冷链运输中，车厢温度正常'], ['已到达配送站', '包裹已到达配送站'],
       ['派送中', '骑手正在为您派送'], ['已签收', '订单已签收']];
}

/**
 * 推进配送节点：toLast=true 一路推到终态（骑手点「已送达」）。
 * source 记在轨迹里没有意义，只用于返回体区分是谁推的。
 */
function advanceDelivery(o, { toLast = false, source = 'SIMULATE' } = {}) {
  if (o.status !== 'SHIPPED') throw biz('订单未发货，暂无法推进配送');
  const flow = deliveryFlow(o);
  const done = new Set(db.state.traces.filter((t) => t.orderId === o.id).map((t) => t.node));
  const pending = flow.filter(([node]) => !done.has(node));
  if (!pending.length) throw biz('配送流程已完结');
  const targets = toLast ? [pending[pending.length - 1]] : [pending[0]];
  const cold = o.deliveryType === 'COLD_CHAIN' ? 2.8 : null;
  const now = U.fmt(Date.now());
  let last = null;
  for (const [node, detail] of targets) {
    addTrace(o, node, detail, node === '已签收' || node === '已送达' ? o.receiverAddress : null, cold);
    last = node;
  }
  const terminal = last === flow[flow.length - 1][0];
  if (terminal) {
    o.status = 'DELIVERED';
    o.receiveTime = now;
    o.slaStatus = o.expectedArrivalTime && now > o.expectedArrivalTime ? 'LATE' : 'ON_TIME';
    o.delayMinutes = o.expectedArrivalTime && now > o.expectedArrivalTime
      ? Math.round((parseTime(now) - parseTime(o.expectedArrivalTime)) / 60e3) : 0;
    o.updatedAt = now;
    D.pushNotification(o.userId, 'ORDER', o.deliveryMode === 'HALF_HOUR' ? '订单已送达' : '订单已签收',
      `订单 ${o.orderNo} 已${o.deliveryMode === 'HALF_HOUR' ? '送达' : '签收'}，请确认收货`,
      `/orders?orderNo=${o.orderNo}`, `DELIVERED:${o.orderNo}`);
  }
  db.save();
  return { node: last, terminal, source };
}

/** 骑手位置：有真实路径时按「已发货时长 ÷ 预计时长」沿路径插值，没有路径才回落到种子坐标 */
function liveRiderPosition(o, route, rider) {
  const seed = { latitude: rider.latitude, longitude: rider.longitude, progress: 0, positionSource: 'seed' };
  const line = route && Array.isArray(route.polyline) ? route.polyline : null;
  if (!line || !line.length || !o.shipTime) return seed;
  const eta = Math.max(1, Number(o.etaMinutes) || Number(route.durationMinutes) || 30);
  const ratio = Math.max(0, Math.min(1, (Date.now() - parseTime(o.shipTime)) / 60000 / eta));
  const p = AM.interpolate(line, ratio);
  if (!p) return seed;
  return { latitude: p.latitude, longitude: p.longitude, progress: Math.round(ratio * 100) / 100, positionSource: 'route' };
}

/**
 * 平台运力骑手名（mock 达达）：按订单 id 取模得到稳定的骑手，便于复现与排查。
 * 仅用于演示「平台运力」通道的展示与自动流转，不参与真实计费。
 * 骑手池统一挂「达达」前缀——演示站只接入达达快送一家平台，避免骑手名与供应商矛盾。
 */
function platformRiderFor(orderId) {
  const names = ['达达-王师傅', '达达-李师傅', '达达-张师傅', '达达-刘师傅', '达达-赵师傅'];
  const i = Math.abs(Number(orderId) || 0) % names.length;
  // 与 Java PlatformDeliveryServiceImpl 同口径：给完整可拨打的隐私保护号，
  // 不再下发 138****0012 这类掩码（用户拿着掩码根本联系不上骑手）
  return `${names[i]} ${D.platformRiderPhone(orderId)}`;
}

/**
 * 平台运力自动流转（对齐后端 PlatformShipment/PlatformDeliveryTask）：
 * 发单即 DISPATCHED（已发单·等待骑手接单）→ PICKED_UP（平台骑手到店取货，订单 PAID→SHIPPED）
 * → DELIVERED（平台骑手送达）。状态与时间戳挂在订单上（platformStatus 等），
 * 订单列表/详情直接透传给商家端展示「哪家平台 + 发单没有 + 骑手接没接」。
 * 仅处理 deliveryChannel==='PLATFORM' 的订单，其余（SELF/历史单）不受影响。
 */
function advancePlatformOrders() {
  let n = 0;
  const now = U.fmt(Date.now());
  for (const o of db.state.orders) {
    if (o.deliveryChannel !== 'PLATFORM') continue;
    if (o.status === 'PAID' && (o.platformStatus || 'DISPATCHED') === 'DISPATCHED') {
      o.platformRider = o.platformRider || platformRiderFor(o.id);
      o.riderName = o.platformRider;
      o.platformStatus = 'PICKED_UP';
      o.platformPickedAt = now;
      o.status = 'SHIPPED';
      // SHIPPED 语义必备发货时间（与商家手动 ship 对齐），否则依赖 shipTime 的契约断言会漏
      o.shipTime = o.shipTime || now;
      o.updatedAt = now;
      addTrace(o, 'PICKED_UP', `平台骑手 ${String(o.platformRider).split(' ')[0]} 已到店取货，开始配送（达达快送）`);
      n++;
    } else if (o.status === 'SHIPPED' && o.platformStatus === 'PICKED_UP') {
      o.platformStatus = 'DELIVERED';
      o.platformDeliveredAt = now;
      o.status = 'DELIVERED';
      o.updatedAt = now;
      addTrace(o, 'DELIVERED', `平台骑手已送达（达达快送运单 ${o.platformShipNo || ''}）`);
      n++;
    }
  }
  if (n) db.save();
  return n;
}

/**
 * 自有运力自动补派（智能调度闭环）：下单瞬间调度未命中（骑手满载/离线/超半径/赶不上承诺）
 * 的订单，运力恢复后由系统每分钟自动重跑调度引擎，无需商家手动「重新派单」。
 * 手动重派保留——商家可对急单立即触发，不等下一轮扫描。
 * 复用 RC.attach 同一套四硬门槛+就近逻辑：半小时达单若已赶不上 30 分钟承诺，claim 自然拒绝，不会硬塞。
 * 仅处理 SELF/历史单（deliveryChannel!=='PLATFORM'）且未挂骑手、待支付/待发货的订单。
 */
function retrySelfDispatch() {
  let n = 0;
  const now = U.fmt(Date.now());
  for (const o of db.state.orders) {
    if (o.deliveryChannel === 'PLATFORM' || o.riderId) continue;
    if (o.status !== 'CREATED' && o.status !== 'PAID') continue;
    const addr = db.state.addresses.find((a) => a.id === o.addressId);
    if (!addr) continue;
    const rider = RC.attach(o, addr.latitude, addr.longitude, {
      merchantId: o.merchantId,
      etaMinutes: RC.resolveEta(o, addr),
      promiseMinutes: o.deliveryMode === 'HALF_HOUR' ? 30 : 0
    });
    if (rider) {
      o.updatedAt = now;
      addTrace(o, '骑手已接单', `运力恢复，系统自动补派骑手 ${o.riderName}（无需人工重派）`);
      n++;
    }
  }
  if (n) db.save();
  return n;
}

/** 支付超时（30 分钟）懒取消 */
function expireOrders() {
  const now = Date.now();
  let expired = 0;
  for (const o of db.state.orders) {
    if (o.status !== 'CREATED') continue;
    // FDEMO 前缀是剧本化演示单，与 Java 侧 OrderTimeoutTask 同一放行口径：
    // 种子按固定单号判存，被懒取消吃掉后「待支付/去支付」这屏就长期空白。
    if (String(o.orderNo || '').startsWith('FDEMO')) continue;
    if (now - parseTime(o.createdAt) <= 30 * 60e3) continue;
    // 真实支付宝单：先让对账扫描查过网关再决定取消，否则「钱已扣、单被取消」无人兜底
    if (pendingAlipayOf(o) && !o.reconcileCheckedAt) continue;
    cancelExpiredOrder(o, now);
    expired += 1;
  }
  if (expired) db.save();
  return expired;
}

/**
 * 支付宝待支付单对账（真实通道专属）：查网关 → 已支付就入账，未支付打对账时间戳；
 * 超 30 分钟仍未支付的走与懒取消同一套回退。线上在 sharecode 网关后收不到异步通知，
 * 「用户付完直接关页面」只能靠这里兜住，否则就是钱扣了、单被超时取消、库存回补。
 */
async function reconcileAlipayPending() {
  const now = Date.now();
  const out = { enabled: ALI.enabled(), checked: 0, settled: 0, cancelled: 0 };
  if (!out.enabled) return out;
  for (const o of db.state.orders) {
    if (o.status !== 'CREATED') continue;
    const pay = pendingAlipayOf(o);
    if (!pay) continue;
    const u = db.state.users.find((x) => x.id === o.userId);
    if (!u) continue;
    const r = await syncAlipayPaid(pay, o, u);
    out.checked += 1;
    if (r && r.paid) {
      out.settled += 1;
      continue;
    }
    o.reconcileCheckedAt = U.fmt(now);
    if (now - parseTime(o.createdAt) > 30 * 60e3) {
      cancelExpiredOrder(o, now);
      out.cancelled += 1;
    }
  }
  if (out.checked) db.save();
  return out;
}

/**
 * 取消订单的资产回退——单一实现收敛到退款内核（T15/T18/T20 同源：本函数与
 * lib/refund.js:restoreAssets 曾各写一份，路由版漏掉发货门控与已退数量过滤）。
 */
const restoreOrderAssets = (order, stockRemark = '取消订单回补库存') => {
  R.restoreAssets(order, stockRemark);
  // 盲盒份数回补与绿账本回收均已收敛到 lib/refund.js / lib/green.js 的单一实现：
  // 取消/超时走本包装器→R.restoreAssets；FULL 退款走 lib 内部回退→同一 restoreAssets，不再在此重复。
  GR.revokeForOrder(order);
};

/** 订单确认收货 → 商家结算入账 */
function settleOrder(order) {
  const m = db.state.merchants.find((x) => x.id === order.merchantId);
  if (!m) return;
  const dup = db.state.settlements.find((s) => s.orderNo === order.orderNo && s.type === 'SETTLE' && !s.refundNo);
  if (dup) return;
  const net = U.round2(order.payAmount - (order.partialRefundAmount || 0));
  const commission = U.round2(net * (m.commissionRate || 0.05));
  const amount = U.round2(net - commission);
  const fund = D.fundOf(m);
  fund.balance = U.round2((fund.balance || 0) + amount);
  // 累计结算按「入账净额」记（与流水 amount 列、Java overview 的流水求和同口径），
  // 退款冲回时同步回落；此前记毛额导致同名字段在演示站与真实后端含义不同（T32）
  fund.totalSettled = U.round2((fund.totalSettled || 0) + amount);
  fund.totalCommission = U.round2((fund.totalCommission || 0) + commission);
  db.state.settlements.push({
    id: db.nextId('settlements'), merchantId: m.id, orderNo: order.orderNo, type: 'SETTLE', refundNo: '',
    amount, commission, balanceAfter: fund.balance,
    remark: `订单确认收货结算（实付 ¥${order.payAmount.toFixed(2)}，佣金 ${Math.round((m.commissionRate || 0.05) * 100)}%）`,
    createdAt: U.fmt(Date.now())
  });
  db.save();
}

/** 发票红冲（复用 lib/refund 单一实现：本地副本只认 ISSUED，会漏掉待开票——T14） */
const redFlushInvoice = R.redFlushInvoice;

function addTrace(order, node, description, location, coldTemp) {
  db.state.traces.push({
    id: db.nextId('traces'), orderId: order.id, node, description,
    location: location || null, coldTemp: coldTemp == null ? null : coldTemp, traceTime: U.fmt(Date.now())
  });
}

/**
 * 占用骑手运力：在线 + 有并单余量 + 服务半径内 + 赶得上承诺时间者里就近取一人。
 * 未命中返回 null（订单不因此失败，商家运力页会给出原因）。
 * 半小时达的硬承诺是 30 分钟；标准配送的送达时间由 ETA 推导，不额外设约束。
 */
function assignRider(order, lat, lng) {
  return RC.attach(order, lat, lng, {
    merchantId: order.merchantId,
    etaMinutes: Number(order.etaMinutes) || 0,
    promiseMinutes: order.deliveryMode === 'HALF_HOUR' ? 30 : 0
  });
}

module.exports = function register(app) {
  /* ---------- 创建订单 ---------- */
  app.post('/api/orders', (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    const { addressId, cartItemIds, productId, quantity, remark, deliveryDate, deliverySlot, couponId, couponIds, usePoints } = ctx.body;
    if (U.isFractionalNumber(quantity)) throw biz('数量必须为整数');
    const qty = Math.max(1, U.toInt(quantity, 1));

    // 用户级下单频控：10 秒 1 单；仅当上一单仍待支付时提示去支付（已支付/已取消不占窗口）
    const lastOrder = db.state.orders.filter((o) => o.userId === u.id).sort((a, b) => b.id - a.id)[0];
    if (lastOrder && lastOrder.status === 'CREATED' && Date.now() - parseTime(lastOrder.createdAt) < 10000) {
      throw biz(`你刚刚已提交成功，订单 ${lastOrder.orderNo} 待支付；请完成支付或等待订单关闭后再下单`);
    }

    const addr = db.state.addresses.find((a) => a.id === Number(addressId) && a.userId === u.id);
    if (!addr) throw biz('收货地址不存在');

    let lines = [];
    let anyDropship = false;
    if (productId) {
      const p = D.P(productId);
      if (!p || p.status !== 1) throw biz('商品不存在或已下架');
      if (D.activePresaleOf(p.id)) throw biz('该商品正在预售中，请前往「产地预售」频道预约');
      // P0-1 产地直发：库存管理上移到供应商产能，跳过平台现货校验
      if (p.fulfillmentMode !== 'DROPSHIP' && p.stock < qty) throw biz(`库存不足，仅剩 ${p.stock} 件`);
      anyDropship = p.fulfillmentMode === 'DROPSHIP';
      lines = [{ p, quantity: qty }];
    } else {
      let items;
      if (Array.isArray(cartItemIds) && cartItemIds.length) {
        items = db.state.cartItems.filter((c) => cartItemIds.includes(c.id) && c.userId === u.id && c.checked === 1);
      } else {
        items = db.state.cartItems.filter((c) => c.userId === u.id && c.checked === 1);
      }
      if (!items.length) throw biz('请选择要结算的商品');
      for (const c of items) {
        const p = D.P(c.productId);
        if (!p || p.status !== 1) throw biz('购物车中包含已下架商品，请清理后重试');
        if (D.activePresaleOf(p.id)) throw biz(`「${p.name}」正在预售中，请前往预售频道预约`);
        if (p.fulfillmentMode !== 'DROPSHIP' && p.stock < c.quantity) throw biz(`「${p.name}」库存不足，仅剩 ${p.stock} 件`);
        if (p.fulfillmentMode === 'DROPSHIP') anyDropship = true;
        lines.push({ p, quantity: c.quantity, cartId: c.id });
      }
    }

    // 冷链配送区域校验
    if (lines.some((l) => l.p.coldChainRequired === 1) && !coldChainCovered(addr)) {
      throw biz('收货地址不在冷链配送区域，请更换支持冷链的地址');
    }
    // 冷链温控前置拦截：下单即拦，避免用户付完款才发现门店发不了货
    const coldIssue = D.coldChainIssue(lines.map((l) => l.p.id));
    if (coldIssue) {
      throw biz(`冷链温控异常：「${coldIssue.productName}」当前 ${coldIssue.temp}℃，合规区间 ${coldIssue.zoneMin}~${coldIssue.zoneMax}℃，门店复检中；请稍后重试或移除该商品`);
    }
    // 地理围栏
    const merchant = db.state.merchants.find((m) => m.id === lines[0].p.merchantId);
    if (merchant && merchant.latitude != null && addr.latitude != null) {
      const dist = U.distanceKm(merchant.latitude, merchant.longitude, addr.latitude, addr.longitude);
      if (dist > merchant.deliveryRadiusKm) throw biz('收货地址超出商家配送范围，请更换地址');
    }

    // 原子预占库存（P0-1：直发商品跳过——供应商产能预占由直发采购单承接）
    for (const l of lines) {
      if (l.p.fulfillmentMode !== 'DROPSHIP') {
        D.pushStockLog(l.p, -l.quantity, 'ORDER_RESERVE', null, '下单预占', u.id);
      }
    }

    // 促销试算（会员价 → 券 → 积分）
    const ids = Array.isArray(couponIds) && couponIds.length ? couponIds.map(Number) : (couponId ? [Number(couponId)] : []);
    let promo;
    try {
      promo = D.computePromotion(u, lines.map((l) => ({ productId: l.p.id, quantity: l.quantity })), ids, U.toBool(usePoints));
    } catch (e) {
      for (const l of lines) D.pushStockLog(l.p, l.quantity, 'ORDER_CANCEL', null, '下单失败回补库存', u.id);
      throw biz(e.message);
    }

    // 起送价校验 + 运费
    let zone = null;
    try {
      zone = D.zoneFor(addr.city, promo.productTotal);
    } catch (e) {
      for (const l of lines) D.pushStockLog(l.p, l.quantity, 'ORDER_CANCEL', null, '下单失败回补库存', u.id);
      throw e.biz ? biz(e.message) : e;
    }
    const freight = D.freightFor(zone, promo.productTotal);
    // 地址城市不落在任何配送区域时必须拒绝：此前 zone=null 被静默当成免运费+免起送价，
    // 覆盖范围之外的地址可零运费下单（与 Java calcFreight 同款修复）。
    if (!zone) {
      for (const l of lines) {
        if (l.p.fulfillmentMode !== 'DROPSHIP') {
          D.pushStockLog(l.p, l.quantity, 'ORDER_CANCEL', null, '下单失败回补库存', u.id);
        }
      }
      throw biz('当前收货地址不在配送范围内，请更换地址后再下单');
    }
    const payAmount = U.round2(promo.payable + freight);

    // 半小时达判定（P0-1 分层：产地直发跨省市 1-3 天，物理上不可能 30 分钟达，必须排除）
    const halfHour = !anyDropship && merchant && merchant.halfHourEnabled === 1 && zone && zone.halfHourSupported === 1 && inBusinessHours(merchant);
    const now = Date.now();
    const dist = merchant && merchant.latitude != null && addr.latitude != null
      ? U.distanceKm(merchant.latitude, merchant.longitude, addr.latitude, addr.longitude) : 3.5;
    const etaMinutes = halfHour ? 30 : Math.min(90, Math.max(20, Math.round(dist / 20 * 60) + 15));
    // R-14 营业时段顺延（与 Java OrderServiceImpl 一致）：商家打烊时标准单不能按「即时拣配」
    // 承诺——非营业时段下单，基准点顺延到下一营业开始（早于开始→当日 start，晚于结束→次日 start），
    // 否则 SLA/D4 会在商家次日发货后按绝对 expectedArrivalTime 立即判超时自动赔付。
    let etaBaseMs = now;
    if (!halfHour) {
      const openStart = (merchant && merchant.businessStart) || '08:00';
      const openEnd = (merchant && merchant.businessEnd) || '22:00';
      const nowClock = U.fmtClock(now);
      const clockMs = (dayOffset) => {
        const d = new Date(now);
        d.setDate(d.getDate() + dayOffset);
        const [hh, mm] = openStart.split(':').map(Number);
        d.setHours(hh, mm, 0, 0);
        return d.getTime();
      };
      if (nowClock < openStart) etaBaseMs = clockMs(0);
      else if (nowClock > openEnd) etaBaseMs = clockMs(1);
    }

    const orderNo = `F${compact(now)}${U.randCode(6)}`;
    const orderId = db.nextId('orders');
    const coldChain = lines.some((l) => l.p.coldChainRequired === 1);
    const order = {
      id: orderId, orderNo, userId: u.id, merchantId: lines[0].p.merchantId, addressId: addr.id,
      totalAmount: promo.productTotal, freightAmount: freight, payAmount, status: 'CREATED',
      orderType: 'NORMAL', expectedDeliveryTime: null,
      deliveryType: coldChain ? 'COLD_CHAIN' : 'NORMAL', deliveryMode: halfHour ? 'HALF_HOUR' : 'STANDARD',
      fulfillmentMode: anyDropship ? 'DROPSHIP' : 'HOLD',
      expectedArrivalTime: U.fmt(etaBaseMs + etaMinutes * 60e3), deliveryDistanceKm: U.round2(dist), etaMinutes,
      riderId: null, riderName: null,
      receiverName: addr.receiver, receiverPhone: addr.phone,
      receiverAddress: `${addr.province}${addr.city}${addr.district}${addr.detail}`,
      remark: remark || null, deliveryDate: deliveryDate || null, deliverySlot: deliverySlot || null,
      // 站外渠道标记：?src= 由前端随请求头带回，与 Java 建单同一处落点口径
      trafficSource: TS.fromCtx(ctx),
      couponId: promo.usedCoupons[0]?.id || null,
      couponIds: promo.usedCoupons.length ? promo.usedCoupons.map((c) => c.id).join(',') : null,
      couponDiscount: promo.couponDiscount, memberDiscount: promo.memberDiscount,
      pointsDiscount: promo.pointsDiscount, discountAmount: U.round2(promo.memberDiscount + promo.couponDiscount + promo.pointsDiscount),
      pointsUsed: promo.pointsUsed,
      payTime: null, shipTime: null, receiveTime: null, createdAt: U.fmt(now), cancelReason: null,
      refundStatus: 'NONE', refundNo: null, refundReason: null, refundAmount: null, partialRefundAmount: null,
      refundTime: null, refundAuditRemark: null, refundApplyTime: null,
      slaStatus: 'NORMAL', delayMinutes: 0, pickingStarted: 0, updatedAt: U.fmt(now)
    };
    // 配送运力通道：商家设为平台运力 → 走第三方配送平台发单（mock 达达，自动流转）；否则自有骑手兜底
    const ch = merchant && merchant.deliveryChannel === 'PLATFORM' ? 'PLATFORM' : 'SELF';
    order.deliveryChannel = ch;
    order.platformRider = ch === 'PLATFORM' ? platformRiderFor(order.id) : null;
    if (ch === 'PLATFORM') {
      // 发单流水（对齐真实后端 PlatformShipment）：运单号 + 已发单状态 + 时间戳，商家端据此展示「已发单·待接单」
      order.platformShipNo = `DD${orderNo}`;
      order.platformStatus = 'DISPATCHED';
      order.platformDispatchedAt = U.fmt(now);
      order.platformPickedAt = null;
      order.platformDeliveredAt = null;
    }
    db.state.orders.push(order);
    if (ch === 'PLATFORM') {
      addTrace(order, '已发单', `已向达达快送发单（运单 ${order.platformShipNo}），等待平台骑手接单`);
    }
    // P0-1 产地直发：向供应商下发采购单（现采现发；供应商沿用最近采购记录，无效则待补选）
    for (const l of lines.filter((x) => x.p.fulfillmentMode === 'DROPSHIP')) {
      const last = [...db.state.purchases]
        .filter((po) => po.merchantId === l.p.merchantId && po.productId === l.p.id && po.supplierId)
        .sort((a, b) => b.id - a.id)[0];
      db.state.purchases.push({
        id: db.nextId('purchases'),
        purchaseNo: `CG${compact(now)}${U.randCode(4)}`,
        merchantId: l.p.merchantId, productId: l.p.id, quantity: l.quantity,
        supplierId: last ? last.supplierId : null,
        supplier: last ? last.supplier : '产地直发供应商（待补选）',
        unitPrice: l.p.costPrice || null, status: 'PENDING',
        batchNo: null, producedAt: null, expiresAt: null,
        remark: `产地直发订单 ${orderNo} 自动下发（P0-1 现采现发，跳过平台库存）`,
        createdAt: U.fmt(now), stockedAt: null
      });
    }
    for (const l of lines) {
      db.state.orderItems.push({
        id: db.nextId('orderItems'), orderId, productId: l.p.id, productName: l.p.name,
        productImage: l.p.mainImage, price: promo.perItemPrice[l.p.id], quantity: l.quantity,
        subtotal: U.round2(promo.perItemPrice[l.p.id] * l.quantity), freshnessLevel: l.p.freshnessLevel,
        createdAt: U.fmt(now)
      });
    }
    // 核销优惠券
    for (const c of promo.usedCoupons) {
      const uc = db.state.userCoupons.find((x) => x.id === c.id);
      if (uc) { uc.status = 'USED'; uc.usedAt = U.fmt(now); uc.orderNo = orderNo; }
    }
    // 扣减积分
    if (promo.pointsUsed > 0) {
      u.points -= promo.pointsUsed;
      db.state.pointsLogs.push({
        id: db.nextId('pointsLogs'), userId: u.id, type: 'USE', points: -promo.pointsUsed,
        bizNo: orderNo, remark: '下单积分抵扣', expireAt: null, createdAt: U.fmt(now)
      });
    }
    // 清理已结算购物车条目
    if (!productId) {
      const settled = Array.isArray(cartItemIds) && cartItemIds.length
        ? db.state.cartItems.filter((c) => cartItemIds.includes(c.id) && c.userId === u.id)
        : db.state.cartItems.filter((c) => c.userId === u.id && c.checked === 1);
      db.state.cartItems = db.state.cartItems.filter((c) => !settled.includes(c));
    }
    assignRider(order, addr.latitude, addr.longitude);
    db.save();
    ctx.ok(D.orderVO(order));
  });

  /* ---------- 我的订单 ---------- */
  app.get('/api/orders', (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    let list = db.state.orders.filter((o) => o.userId === u.id);
    if (ctx.q('status')) list = list.filter((o) => o.status === ctx.q('status'));
    if (ctx.q('orderNo')) list = list.filter((o) => o.orderNo === ctx.q('orderNo'));
    list = [...list].sort((a, b) => b.id - a.id);
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 10));
    page.records = page.records.map(D.orderVO);
    ctx.ok(page);
  });

  /* ---------- 订单详情 ---------- */
  app.get('/api/orders/:orderNo', (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    ctx.ok(D.orderVO(o));
  });

  /* ---------- 保鲜与食用建议（订单本人，只读） ---------- */
  app.get('/api/orders/:orderNo/storage-advice', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    ctx.ok(SA.adviceForOrder(o));
  });

  /* ---------- 保鲜提醒（订单本人，幂等站内信；联动菜谱推荐） ---------- */
  app.post('/api/orders/:orderNo/storage-reminder', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const advice = SA.adviceForOrder(o);
    const first = advice.items[0];
    let recipeName = null;
    try {
      const rec = RCP.recommend(u, o.orderNo, null, 1);
      if (rec.recipes.length) recipeName = rec.recipes[0].name;
    } catch (e) {
      // 菜谱推荐失败不影响提醒本身
    }
    const title = `保鲜提醒：建议优先食用「${first.productName}」`;
    let content = `订单 ${o.orderNo} 中「${first.productName}」保质期最短（${first.shelfLifeDays} 天），建议优先食用。`;
    if (recipeName) content += `试试「${recipeName}」，缺的食材可直接加购。`;
    content += '完整先吃顺序见订单详情页「保鲜与食用建议」。';
    const bizNo = `STORAGE_REMINDER:${o.orderNo}`;
    const existed = db.state.notifications.find((n) => n.bizNo === bizNo && n.userId === u.id);
    if (!existed) D.pushNotification(u.id, 'ORDER', title, content, `/order/${o.orderNo}`, bizNo);
    ctx.ok({
      created: !existed, duplicate: !!existed, title, content,
      productName: first.productName, recipeName
    });
  });

  /* ---------- 退款进度时间线（与 Java RefundProgressService 逐字对齐） ---------- */
  app.get('/api/orders/:orderNo/refund/progress', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const refund = db.state.refunds
      .filter((r) => r.orderId === o.id)
      .sort((a, b) => b.id - a.id)[0];
    if (!refund) {
      ctx.ok({ orderNo: o.orderNo, hasRefund: false, status: 'NONE', statusText: '无退款申请', timeline: [] });
      return;
    }
    const timeline = [];
    timeline.push({
      key: 'APPLY', title: '提交退款申请', time: refund.applyTime || refund.createdAt || null,
      detail: `${
        refund.kind === 'FULL' ? '整单退款' : '部分退款'
      } ¥${Number(refund.amount || 0).toFixed(2)}${
        refund.reason ? '，原因：' + refund.reason : ''
      }`,
      state: 'DONE'
    });
    const status = refund.status || 'APPLIED';
    if (status === 'APPLIED') {
      timeline.push({ key: 'AUDIT', title: '商家审核', time: null, detail: '等待商家审核，通常 24 小时内处理', state: 'PENDING' });
      timeline.push({ key: 'REFUND', title: '退款到账', time: null, detail: '审核通过后原路退回', state: 'PENDING' });
    } else if (status === 'REJECTED') {
      timeline.push({
        key: 'AUDIT', title: '商家审核', time: refund.auditTime || null,
        detail: '驳回：' + (refund.auditRemark || '商家未填写原因'), state: 'REJECTED'
      });
      const ticket = db.state.platformTickets
        .filter((t) => t.orderId === o.id && t.userId === u.id)
        .sort((a, b) => b.id - a.id)[0];
      if (ticket) {
        const tState = ticket.status === 'RESOLVED_REFUND' ? 'DONE'
          : ticket.status === 'REJECTED' ? 'REJECTED'
          : ticket.status === 'PROCESSING' ? 'PENDING' : 'DONE';
        timeline.push({
          key: 'PLATFORM', title: '平台介入', time: ticket.handledAt || ticket.createdAt || null,
          detail: `工单 ${ticket.ticketNo}：${ticket.handleRemark || ticketStatusText(ticket.status)}`,
          state: tState
        });
      } else {
        timeline.push({ key: 'REFUND', title: '退款到账', time: null, detail: '如对商家审核结果有异议，可申请平台介入', state: 'PENDING' });
      }
    } else {
      timeline.push({
        key: 'AUDIT', title: '商家审核', time: refund.auditTime || null,
        detail: refund.auditRemark ? '审核通过：' + refund.auditRemark : '审核通过', state: 'DONE'
      });
      const refunded = status === 'REFUNDED';
      timeline.push({
        key: 'REFUND', title: '退款到账', time: refund.refundTime || null,
        detail: refunded ? '退款已完成，原路退回' : '退款处理中',
        state: refunded ? 'DONE' : 'PENDING'
      });
    }
    ctx.ok({
      orderNo: o.orderNo, hasRefund: true, refundNo: refund.refundNo, kind: refund.kind,
      amount: refund.amount, status, statusText: refundStatusText(status), timeline
    });
  });

  /* ---------- 配送地图 ---------- */
  app.get('/api/orders/:orderNo/dispatch-map', async (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const m = db.state.merchants.find((x) => x.id === o.merchantId);
    const addr = db.state.addresses.find((a) => a.id === o.addressId);
    // 骑手位置只在该单真正出发后才给前端：付款后只是「已调度」，货还在店里备着，
    // 提前画骑手会让人以为货已上路（地图与订单进度自相矛盾）
    const shipped = ['SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status);
    const rider = shipped ? db.state.riders.find((r) => r.id === o.riderId) : null;
    let route = null;
    if (m && m.latitude != null && m.longitude != null && addr && addr.latitude != null && addr.longitude != null) {
      route = await AM.driving(m.longitude, m.latitude, addr.longitude, addr.latitude);
    }
    ctx.ok({
      distanceKm: o.deliveryDistanceKm, etaMinutes: o.etaMinutes,
      merchant: m ? { name: m.shopName, latitude: m.latitude, longitude: m.longitude, radiusKm: m.deliveryRadiusKm } : null,
      address: addr ? { text: `${addr.province}${addr.city}${addr.district}${addr.detail}`, latitude: addr.latitude, longitude: addr.longitude } : null,
      rider: rider
        ? { name: rider.name, status: rider.status, ...liveRiderPosition(o, route, rider) }
        : null,
      route: route || null
    });
  });

  /* ---------- 取消订单 ---------- */
  app.post('/api/orders/:orderNo/cancel', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const reason = ctx.q('reason') || '用户取消订单';
    if (o.status === 'CREATED') {
      restoreOrderAssets(o);
      o.status = 'CANCELLED';
      o.cancelReason = reason;
      o.updatedAt = U.fmt(Date.now());
      RC.release(o.riderId);
      for (const pay of db.state.payments) if (pay.orderId === o.id && pay.status === 'PENDING') pay.status = 'FAILED';
      D.pushNotification(u.id, 'ORDER', '订单已取消', `您的订单 ${o.orderNo} 已取消，退款/资产将原路返回`, `/orders?orderNo=${o.orderNo}`, `CANCEL:${o.orderNo}`);
      db.save();
      ctx.ok(null);
      return;
    }
    if (o.status === 'PAID' && !o.shipTime && !o.pickingStarted) {
      // 已有退款在审时不得再开第二笔（remainingRefundable 不扣待审核退款，会重复退）
      if (['APPLIED', 'APPROVED'].includes(o.refundStatus)) throw biz('退款申请正在审核中，请勿重复申请');
      // R-01：取消即退款的金额按「剩余可退」封顶——同一订单可能先做过部分退款，
      // 再按全量实付退一次会累计超出实付（T17 双倍退款资损）。无剩余可退则拒绝取消。
      const remaining = R.remainingRefundable(o);
      if (remaining <= 0) throw biz('该订单已无可退金额，无需取消');
      const now = U.fmt(Date.now());
      const refundNo = `R${compact()}${U.randCode(8)}`;
      const refund = {
        id: db.nextId('refunds'), refundNo, orderId: o.id, orderNo: o.orderNo, userId: u.id,
        merchantId: o.merchantId, kind: 'FULL', amount: remaining, reason, status: 'APPLIED',
        auditRemark: null, applyTime: now, auditTime: null, refundTime: null, createdAt: now
      };
      db.state.refunds.push(refund);
      o.refundNo = refundNo;
      o.refundAmount = remaining;
      o.refundReason = reason;
      o.cancelReason = reason;
      // 资金/库存/券/积分/发票/运力统一走退款内核，本分支不再手写副本（T15/T17 同源漂移）
      R.executeApprovedRefund(o, refund, '用户取消未发货订单，原路退款');
      db.save();
      ctx.ok(null);
      return;
    }
    throw biz('当前订单状态不支持取消，已发货订单请申请退款');
  });

  /* ---------- 确认收货 ---------- */
  app.post('/api/orders/:orderNo/receive', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    if (o.status !== 'DELIVERED') throw biz('订单尚未送达，暂无法确认收货');
    o.status = 'COMPLETED';
    o.receiveTime = U.fmt(Date.now());
    o.slaStatus = o.delayMinutes > 0 ? 'LATE' : 'ON_TIME';
    o.updatedAt = U.fmt(Date.now());
    settleOrder(o);
    RC.release(o.riderId);
    D.pushNotification(u.id, 'ORDER', '订单已完成', `订单 ${o.orderNo} 已完成，期待您的评价`, `/orders?orderNo=${o.orderNo}`, `COMPLETED:${o.orderNo}`);
    db.save();
    ctx.ok(null);
  });

  /* ---------- 申请退款 ---------- */
  app.post('/api/orders/:orderNo/refund/apply', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const { reason, lines } = ctx.body;
    const allowed = ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)
      || (o.status === 'COMPLETED' && o.receiveTime && Date.now() - parseTime(o.receiveTime) <= 7 * U.DAY);
    if (!allowed) throw biz('当前订单状态不支持申请退款');
    if (['APPLIED', 'APPROVED'].includes(o.refundStatus)) throw biz('退款申请正在审核中，请勿重复申请');
    if (!reason) throw biz('请填写退款原因');

    const items = db.state.orderItems.filter((i) => i.orderId === o.id);
    // 已退件数只认「真退到账」的退款明细（REFUNDED）。
    // 原先无条件累计：商家驳回一次后那笔明细仍占着额度，用户永远「最多可退 0 件」无法再申请。
    // 在审申请单的防重由上面的 refundStatus 门负责，与 Java refundedQtyByItem 同口径（同一实现，不另写一份）
    const refundedQty = R.refundedQtyByItem(o.id);
    let amount;
    let kind = 'FULL';
    const refundItems = [];
    if (Array.isArray(lines) && lines.length) {
      kind = 'PARTIAL';
      // 分摊基数改用「剩余实付 ÷ 剩余货款」（Java OrderServiceImpl 的部分退款分摊同口径）。
      // 原先按原始的 payAmount/totalAmount 比例算：同一订单第二次部分退款仍按全单比例，
      // 会把已被上一笔占用的份额再退一次；取整也从 DOWN 变成 round-half-up（分位级多发方向）。
      const remainingPay = R.remainingRefundable(o);
      const remainingGoodsBase = U.round2(items.reduce((s, it) =>
        s + (it.price || 0) * Math.max(0, (it.quantity || 0) - (refundedQty[it.id] || 0)), 0));
      let lineGoodsSum = 0;
      // 同一明细可能被拆成多行提交，先按 orderItemId 汇总再校验剩余件数，
      // 否则逐行校验各自通过、累计退款件数超卖（T4.1：1 件商品退 2 件款）
      const qtyByItem = new Map();
      for (const line of lines) {
        const item = items.find((i) => i.id === Number(line.orderItemId));
        if (!item) throw biz('退款明细不存在');
        if (U.isFractionalNumber(line.quantity)) throw biz('退款件数必须为整数');
        const q = U.toInt(line.quantity, 1);
        if (q <= 0) throw biz('退款件数必须大于 0');
        qtyByItem.set(item.id, (qtyByItem.get(item.id) || 0) + q);
      }
      amount = 0;
      for (const [itemId, q] of qtyByItem) {
        const item = items.find((i) => i.id === itemId);
        // 已退数量（按订单项累计），防止同一商品重复退、套现多退
        const alreadyRefunded = refundedQty[item.id] || 0;
        const maxQ = Math.max(0, item.quantity - alreadyRefunded);
        if (q > maxQ) throw biz(`「${item.productName}」最多可退 ${maxQ} 件`);
        lineGoodsSum = U.round2(lineGoodsSum + item.price * q);
        refundItems.push({ orderItemId: item.id, productId: item.productId, productName: item.productName, price: item.price, quantity: q, amount: 0 });
      }
      // 合计额：本次件数原价 × (剩余实付 / 剩余货款)，两位向下取整；
      // 再分摊到行——末行补差，保证 Σ行金额严格等于合计额（不产生分位误差）。
      amount = remainingGoodsBase > 0
        ? Math.floor((lineGoodsSum * remainingPay / remainingGoodsBase) * 100) / 100
        : remainingPay;
      let allocated = 0;
      refundItems.forEach((ri, i) => {
        const row = U.round2((ri.price || 0) * (ri.quantity || 0));
        if (i === refundItems.length - 1) {
          ri.amount = U.round2(amount - allocated);
        } else {
          ri.amount = lineGoodsSum > 0 ? Math.floor((row * amount / lineGoodsSum) * 100) / 100 : 0;
          allocated = U.round2(allocated + ri.amount);
        }
      });
      // 全额判定（对齐 Java OrderServiceImpl:1032）：本次退完所有剩余商品 → 转 FULL 走
      // 「退款即取消」链路；否则净额归零后订单仍停在 PAID，还能发货/开 ¥0 票（T33）
      const remainingGoods = items.reduce((s, it) =>
        s + (it.price || 0) * Math.max(0, (it.quantity || 0) - (refundedQty[it.id] || 0)), 0);
      const lineGoods = refundItems.reduce((s, ri) => s + (ri.price || 0) * (ri.quantity || 0), 0);
      if (remainingGoods <= 0 || lineGoods >= remainingGoods - 1e-9) {
        kind = 'FULL';
        amount = R.remainingRefundable(o);
      }
    } else {
      amount = R.remainingRefundable(o);
    }
    if (amount <= 0) throw biz('无可退金额');

    const refundNo = `R${compact()}${U.randCode(8)}`;
    const now = U.fmt(Date.now());
    o.refundStatus = 'APPLIED';
    o.refundNo = refundNo;
    o.refundReason = reason;
    o.refundAmount = amount;
    o.refundApplyTime = now;
    o.updatedAt = now;
    db.state.refunds.push({
      id: db.nextId('refunds'), refundNo, orderId: o.id, orderNo: o.orderNo, userId: u.id,
      merchantId: o.merchantId, kind, amount, reason, status: 'APPLIED', auditRemark: null,
      applyTime: now, auditTime: null, refundTime: now === now ? null : null, createdAt: now
    });
    for (const ri of refundItems) {
      db.state.refundItems.push({ id: db.nextId('refundItems'), refundId: db.state.refunds[db.state.refunds.length - 1].id, ...ri });
    }
    const mUser = db.state.merchants.find((m) => m.id === o.merchantId);
    if (mUser) {
      D.pushNotification(mUser.userId, 'ORDER', '收到退款申请', `订单 ${o.orderNo} 申请${kind === 'FULL' ? '全额' : '部分'}退款 ¥${amount.toFixed(2)}，请及时审核`, `/merchant/orders?orderNo=${o.orderNo}`, `REFUND_APPLY:${refundNo}`);
    }
    db.save();
    ctx.ok(null);
  });

  /* ---------- 物流轨迹 ---------- */
  app.get('/api/orders/:orderNo/traces', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const list = db.state.traces.filter((t) => t.orderId === o.id)
      .sort((a, b) => (a.traceTime < b.traceTime ? 1 : -1)) // 降序：最新状态置顶
      .map((t) => ({ id: t.id, node: t.node, description: t.description, location: t.location, coldTemp: t.coldTemp, traceTime: t.traceTime }));
    ctx.ok(list);
  });

  /* ---------- 冷链全程温度（订单/运单维度，仅订单所有人） ----------
   * 合并两个来源，让“追溯表”真正覆盖整段冷链旅程：
   *  1) 设备/探针上报：temperatureRecords 中绑定本单/运单的记录（IOT_MOCK / REPORT / MANUAL）
   *  2) 物流轨迹温度节点：traces 里带 coldTemp 的节点（拣货中/已打包/已发货/运输中），作为“轨迹节点”补入
   */
  app.get('/api/orders/:orderNo/cold-chain', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    const itemIds = db.state.orderItems.filter((i) => i.orderId === o.id).map((i) => i.productId);
    const p = db.state.products.find((x) => itemIds.includes(x.id) && x.coldChainRequired === 1);
    const range = p ? (COLD_ZONE_RANGE[p.tempZone] || COLD_ZONE_RANGE.NORMAL) : null;

    const device = db.state.temperatureRecords
      .filter((r) => r.orderId === o.id)
      .map((r) => ({
        id: r.id, productId: r.productId, zone: r.zone, temp: r.temp,
        status: r.status, source: r.source, waybillNo: r.waybillNo,
        node: r.node || null, recordedAt: r.recordedAt
      }));

    const journey = db.state.traces
      .filter((t) => t.orderId === o.id && t.coldTemp != null)
      .map((t) => {
        const temp = Number(t.coldTemp);
        const status = range && (temp > range[1] || temp < range[0]) ? 'WARN' : 'OK';
        return {
          id: 'trace-' + t.id, productId: p ? p.id : null, zone: p ? p.tempZone : null,
          temp, status, source: 'TRACE', waybillNo: o.waybillNo || null,
          node: t.node, recordedAt: t.traceTime
        };
      });

    const list = device.concat(journey)
      .sort((a, b) => (a.recordedAt < b.recordedAt ? 1 : -1))
      .slice(0, 50);

    /* 历史在途超温单的懒补标：订单详情读取本接口时触发一次（coldAbnormal 置位后跳过，幂等）。
       让上线前已发生超温、但当时逻辑未就位的订单，刷新详情即补全闭环：标异常 + 红色轨迹节点 + 双边告警。 */
    if (o.deliveryType === 'COLD_CHAIN' && ['SHIPPED', 'TRANSPORT'].includes(o.status) && !o.coldAbnormal) {
      const warn = list.find((r) => r.status === 'WARN');
      if (warn) {
        o.coldAbnormal = 1;
        const now = U.fmt(Date.now());
        const bounds = range ? `${range[0]}~${range[1]}` : '冷链';
        db.state.traces.push({
          id: db.nextId('traces'), orderId: o.id, node: '温控异常',
          description: `运输途中温度异常 ${warn.temp}℃，已超出合规区间 ${bounds}℃；平台已启动品质保障，可在订单详情申请品质赔付。`,
          location: o.waybillNo || null, coldTemp: warn.temp, traceTime: now, status: 'WARN'
        });
        D.pushNotification(o.userId, 'ORDER', '冷链运输温度异常',
          `订单 ${o.orderNo} 运输途中温度达 ${warn.temp}℃（合规 ${bounds}℃），已为您启动品质保障，可在订单详情申请品质赔付。`,
          `/order/${o.orderNo}`, `COLD_ABNORMAL:${o.orderNo}`);
        const m = db.state.merchants.find((x) => x.id === o.merchantId);
        if (m && m.userId) D.pushNotification(m.userId, 'ORDER', '在途冷链超温告警',
          `订单 ${o.orderNo}（运单 ${o.waybillNo}）运输途中温度异常 ${warn.temp}℃，请立即核查保温/干冰并评估是否拦截配送；用户可在订单详情申请品质赔付。`,
          `/merchant/orders?orderNo=${o.orderNo}`, `COLD_ABNORMAL:${o.orderNo}`);
        db.save();
      }
    }
    ctx.ok(list);
  });

  /* ---------- 发货（商家/平台/承配骑手共用同一套状态机） ---------- */
  function doShip(o) {
    if (o.status !== 'PAID') throw biz('仅已支付订单可发货');
    if (['APPLIED', 'APPROVED'].includes(o.refundStatus)) throw biz('退款申请正在审核中，请先处理退款再发货');
    // R-02 预售到点才发：产地预售是「到期统一发货」，提前发既破坏业务语义，也让商家在预售还在收单时就出货。
    // Java 侧 LogisticsServiceImpl#ship 早有这道门，镜像此前记录了 expectedDeliveryTime 却从不校验。
    if (o.orderType === 'PRESALE' && o.expectedDeliveryTime && parseTime(o.expectedDeliveryTime) > Date.now()) {
      throw biz(`该预售商品尚未到发货时间，预计 ${String(o.expectedDeliveryTime).slice(0, 16)} 统一发货，请耐心等待`);
    }
    const productIds = db.state.orderItems.filter((i) => i.orderId === o.id).map((i) => i.productId);
    const breach = D.coldChainBreach(productIds);
    if (breach) {
      D.pushNotification(o.userId, 'ORDER', '温控异常，暂缓发货',
        `订单 ${o.orderNo} 因温控异常暂缓发货，商家正在复检；超时可无责取消退款。`,
        `/order/${o.orderNo}`, `COLDHOLD:${o.orderNo}`);
      throw biz(`冷链超温拦截：「${breach.name}」最近温控采样异常，禁止发货`);
    }
    const now = U.fmt(Date.now());
    o.status = 'SHIPPED';
    o.shipTime = now;
    o.updatedAt = now;
    // 冷链运单号：与后端 LogisticsServiceImpl.waybillOf 一致——已生成则复用，重试不换单
    if (o.deliveryType === 'COLD_CHAIN' && !o.waybillNo) o.waybillNo = `CC${o.orderNo}`;
    // 发货补挂运力：下单时满载未挂到骑手的订单，此时再占一名空闲骑手
    const shipAddr = db.state.addresses.find((a) => a.id === o.addressId);
    assignRider(o, shipAddr ? shipAddr.latitude : null, shipAddr ? shipAddr.longitude : null);
    const m = db.state.merchants.find((x) => x.id === o.merchantId);
    const cold = o.deliveryType === 'COLD_CHAIN' ? 2.8 : null;
    addTrace(o, '已发货', '商品已从门店发出', m ? m.address : null, cold);
    addTrace(o, '运输中', o.deliveryType === 'COLD_CHAIN' ? '冷链运输中，车厢温度正常' : '运输中', '成都中转站', cold);
    D.pushNotification(o.userId, 'ORDER', '订单已发货', `您的订单 ${o.orderNo} 已发货，正在向您奔来`, `/orders?orderNo=${o.orderNo}`, `SHIP:${o.orderNo}`);
    db.save();
  }

  app.post('/api/orders/:orderNo/ship', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (u.role === 'MERCHANT') {
      const m = db.state.merchants.find((x) => x.userId === u.id);
      if (!m || m.id !== o.merchantId) throw biz('无权操作该订单');
    } else if (u.role !== 'ADMIN') {
      throw biz('无权执行该操作');
    }
    // 平台运力单由平台自动履约（支付即发单，平台骑手取货/送达全自动推进），
    // 商家手动发货会抢跑平台状态机（30s 流转任务按状态推进），必须拦截
    if (o.deliveryChannel === 'PLATFORM') throw biz('平台运力订单由平台骑手自动履约，无需商家发货');
    doShip(o);
    ctx.ok(null);
  });

  /* ---------- 骑手端（对标竞品形态：骑手作业独立端，与商家共用同一套配送状态机） ---------- */

  /** 当前登录账号对应的运力记录（未开通直接拒绝，避免骑手端凭空造单） */
  function riderOf(u) {
    const r = db.state.riders.find((x) => x.userId === u.id);
    if (!r) throw biz('当前账号未关联骑手运力记录，请联系平台管理员开通');
    return r;
  }

  /** 归属校验：骑手只能操作挂在自己名下的订单（防越权替别人确认送达） */
  function myRiderOrder(orderNo, rider) {
    const o = db.state.orders.find((x) => x.orderNo === orderNo);
    if (!o) throw biz('订单不存在');
    if (o.riderId !== rider.id) throw biz('该订单不在你的配送任务中');
    return o;
  }

  app.get('/api/rider/profile', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const r = riderOf(u);
    RC.syncFlags();
    const active = db.state.orders.filter((x) => x.riderId === r.id && RC.isOccupying(x.status));
    const maxLoad = RC.normalizeMaxLoad(r.maxLoad);
    ctx.ok({
      id: r.id, name: r.name, phone: r.phone, status: r.status, maxLoad,
      activeOrders: active.length, headroom: Math.max(0, maxLoad - active.length),
      serviceRadiusKm: RC.normalizeRadiusKm(r.serviceRadiusKm),
      latitude: r.latitude, longitude: r.longitude
    });
  });

  /** 上线/下线：满载位由派单与释放维护，骑手只掌控在不在线 */
  app.post('/api/rider/status', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const r = riderOf(u);
    const want = String((ctx.body || {}).status || '');
    if (want !== RC.IDLE && want !== RC.OFFLINE) throw biz('状态只能是 IDLE（上线接单）或 OFFLINE（下线）');
    const active = db.state.orders.filter((x) => x.riderId === r.id && RC.isOccupying(x.status));
    if (want === RC.OFFLINE && active.length) throw biz(`名下仍有 ${active.length} 单待履约，请先完成配送再下线`);
    r.status = want;
    db.save();
    ctx.ok({ status: want, message: want === RC.IDLE ? '已上线，开始接单' : '已下线，不再参与派单' });
  });

  /** 我的配送任务：待取货 / 配送中 / 待用户确认（未支付订单不下发） */
  app.get('/api/rider/orders', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const r = riderOf(u);
    RC.syncFlags();
    const vo = (o) => ({
      orderNo: o.orderNo, status: o.status, payAmount: o.payAmount,
      deliveryMode: o.deliveryMode, deliveryType: o.deliveryType,
      receiverName: o.receiverName, receiverPhone: o.receiverPhone, receiverAddress: o.receiverAddress,
      expectedArrivalTime: o.expectedArrivalTime, etaMinutes: o.etaMinutes,
      deliveryDistanceKm: o.deliveryDistanceKm, createdAt: o.createdAt,
      // 「已接单」只有轨迹这一处事实，前端据此隐藏接单按钮
      accepted: db.state.traces.some((t) => t.orderId === o.id && t.node === '骑手已接单')
    });
    const mine = db.state.orders.filter((x) => x.riderId === r.id).sort((a, b) => a.id - b.id);
    ctx.ok({
      todo: mine.filter((o) => o.status === 'PAID').map(vo),
      doing: mine.filter((o) => o.status === 'SHIPPED').map(vo),
      done: mine.filter((o) => o.status === 'DELIVERED').map(vo),
      total: mine.filter((o) => ['PAID', 'SHIPPED', 'DELIVERED'].includes(o.status)).length
    });
  });

  /** 接单：只留痕不推进状态（重复接单幂等） */
  app.post('/api/rider/orders/:orderNo/accept', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const o = myRiderOrder(ctx.params.orderNo, riderOf(u));
    if (!RC.isOccupying(o.status)) throw biz('订单当前状态无需配送');
    const noted = db.state.traces.some((t) => t.orderId === o.id && t.node === '骑手已接单');
    if (!noted) {
      addTrace(o, '骑手已接单', '骑手已接单，正在前往取货', null, null);
      db.save();
    }
    ctx.ok(null);
  });

  /** 取货 = 发货（沿用商家同一套守卫：仅已支付、退款在审拦截、冷链超温拦截） */
  app.post('/api/rider/orders/:orderNo/pickup', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const o = myRiderOrder(ctx.params.orderNo, riderOf(u));
    doShip(o);
    ctx.ok(null);
  });

  /** 送达 = 一路推进到已送达（终态节点由 advanceDelivery 统一处理） */
  app.post('/api/rider/orders/:orderNo/deliver', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const o = myRiderOrder(ctx.params.orderNo, riderOf(u));
    if (o.status === 'DELIVERED' || o.status === 'COMPLETED') { ctx.ok({ status: o.status }); return; }
    ctx.ok(advanceDelivery(o, { toLast: true, source: 'RIDER' }));
  });

  /** 位置上报：刷新坐标，参与下一次派单的就近与服务半径判定 */
  app.post('/api/rider/location', (ctx) => {
    const u = ctx.requireRole('RIDER');
    const r = riderOf(u);
    const { latitude, longitude } = ctx.body || {};
    if (typeof latitude !== 'number' || typeof longitude !== 'number'
      || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) throw biz('请填写有效的经纬度');
    r.latitude = latitude;
    r.longitude = longitude;
    db.save();
    ctx.ok({ latitude, longitude, message: '位置已上报' });
  });

  /* ---------- 拣货 ---------- */
  app.post('/api/orders/:orderNo/picking', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (u.role === 'MERCHANT') {
      const m = db.state.merchants.find((x) => x.userId === u.id);
      if (!m || m.id !== o.merchantId) throw biz('无权操作该订单');
    } else if (u.role !== 'ADMIN') throw biz('无权执行该操作');
    if (o.status !== 'PAID') throw biz('仅已支付订单可拣货');
    if (['APPLIED', 'APPROVED'].includes(o.refundStatus)) throw biz('退款申请正在审核中，请先处理退款再拣货');
    if (o.pickingStarted) throw biz('订单已开始拣货');
    o.pickingStarted = 1;
    o.updatedAt = U.fmt(Date.now());
    const cold = o.deliveryType === 'COLD_CHAIN' ? 3.5 : null;
    addTrace(o, '拣货中', '门店开始分拣拣货', null, cold);
    db.save();
    ctx.ok(null);
  });

  app.post('/api/orders/:orderNo/picking-done', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (u.role === 'MERCHANT') {
      const m = db.state.merchants.find((x) => x.userId === u.id);
      if (!m || m.id !== o.merchantId) throw biz('无权操作该订单');
    } else if (u.role !== 'ADMIN') throw biz('无权执行该操作');
    if (o.status !== 'PAID') throw biz('仅已支付订单可完成拣货');
    if (['APPLIED', 'APPROVED'].includes(o.refundStatus)) throw biz('退款申请正在审核中，请先处理退款再打包');
    if (!o.pickingStarted) throw biz('请先开始拣货');
    if (o.packed === 1) throw biz('订单已完成拣货打包，请直接发货');
    o.pickingStarted = 1;
    o.packed = 1;
    o.updatedAt = U.fmt(Date.now());
    const cold = o.deliveryType === 'COLD_CHAIN' ? 3.2 : null;
    // 轨迹去重：若本单已存在「已打包」节点则不再追加（防止重复写入）
    const alreadyPacked = db.state.traces.some((t) => t.orderId === o.id && t.node === '已打包');
    if (!alreadyPacked) addTrace(o, '已打包', '商品已完成分拣打包', null, cold);
    db.save();
    ctx.ok(null);
  });

  /* ---------- 模拟配送推进 ---------- */
  app.post('/api/orders/:orderNo/simulate-delivery', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (u.role === 'MERCHANT') {
      const m = db.state.merchants.find((x) => x.userId === u.id);
      if (!m || m.id !== o.merchantId) throw biz('无权操作该订单');
    } else if (u.role !== 'ADMIN') {
      throw biz('仅商家或平台管理员可执行模拟配送');
    }
    // 平台运力单由平台定时任务自动推进（取货/送达全自动），手动推进会与平台流转冲突
    if (o.deliveryChannel === 'PLATFORM') throw biz('平台运力订单由平台自动推进配送，无需手动操作');
    if (o.status !== 'SHIPPED') throw biz('订单未发货，暂无法推进配送');
    advanceDelivery(o, { source: 'SIMULATE' });
    ctx.ok(null);
  });

  /* ---------- 骑手端配送上报（无账号体系：订单级 HMAC 令牌，商家在订单页取链接） ---------- */
  app.get('/api/merchant/orders/:orderNo/report-link', (ctx) => {
    const u = ctx.requireUser();
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (u.role === 'ADMIN') { /* 平台可查全部 */ } else {
      const m = db.state.merchants.find((x) => x.userId === u.id);
      if (!m || m.id !== o.merchantId) throw biz('无权操作该订单');
    }
    const token = JWT.deviceToken('delivery-report', o.orderNo);
    const sc = siteShareCode();
    const qs = `orderNo=${encodeURIComponent(o.orderNo)}&token=${token}` +
      (sc ? `&sharecode=${encodeURIComponent(sc)}` : '');
    ctx.ok({ orderNo: o.orderNo, token, path: `/delivery-report?${qs}` });
  });

  app.get('/api/delivery/:orderNo/report-info', (ctx) => {
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    if (!JWT.verifyDeviceToken('delivery-report', o.orderNo, ctx.q('token'))) throw biz('上报令牌无效或已过期');
    const m = db.state.merchants.find((x) => x.id === o.merchantId);
    const rider = db.state.riders.find((r) => r.id === o.riderId);
    const flow = deliveryFlow(o);
    ctx.ok({
      orderNo: o.orderNo,
      shopName: m ? m.shopName : '',
      riderName: rider ? rider.name : '',
      status: o.status,
      receiverName: String(o.receiverName || '').slice(0, 1) + '**',
      addressText: o.receiverAddress || '',
      expectedArrivalTime: o.expectedArrivalTime || null,
      flow: flow.map(([node]) => node),
      done: db.state.traces.filter((t) => t.orderId === o.id).map((t) => t.node)
    });
  });

  app.post('/api/delivery/:orderNo/report', (ctx) => {
    const o = db.state.orders.find((x) => x.orderNo === ctx.params.orderNo);
    if (!o) throw biz('订单不存在');
    const b = ctx.body || {};
    if (!JWT.verifyDeviceToken('delivery-report', o.orderNo, b.token)) throw biz('上报令牌无效或已过期');
    ctx.ok(advanceDelivery(o, { toLast: b.event === 'DELIVERED', source: 'RIDER' }));
  });

  /* ---------- 支付 ---------- */
  app.post('/api/payments/create', async (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    const o = db.state.orders.find((x) => x.id === Number(ctx.body.orderId) && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    if (o.status !== 'CREATED') throw biz('订单状态不支持支付');
    // 未显式指定渠道时落到演示渠道：缺省绝不能是支付宝，否则漏参的调用方会直接建出真实扣款单
    const want = String(ctx.body.channel || 'WECHAT').trim().toUpperCase();
    const alipayOn = ALI.enabled();
    const allowed = alipayOn ? ['WECHAT', 'UNIONPAY', 'ALIPAY'] : ['WECHAT', 'UNIONPAY'];
    if (!allowed.includes(want)) {
      throw biz(alipayOn
        ? '不支持的支付渠道（可选：支付宝 / 微信（演示）/ 云闪付（演示））'
        : '当前仅支持演示渠道（微信 / 云闪付）；支付宝需配置 ALIPAY_* 密钥后开通');
    }
    const exist = db.state.payments.find((p) => p.orderId === o.id && p.status === 'PENDING');
    if (exist) {
      if ((exist.channel || 'MOCK') === want) {
        // 复用待支付单：旧单可能没有扫码链接（升级前创建/生成失败），补取一次（当面付短链优先，降级 page.pay 网关链接）
        if (want === 'ALIPAY' && alipayOn) {
          try {
            if (!exist.codeUrl) {
              exist.codeUrl = (await ALI.precreate(exist.payNo, exist.amount, alipaySubject(o)))
                || ALI.pagePayUrl({ outTradeNo: exist.payNo, totalAmount: exist.amount, subject: alipaySubject(o) });
            }
            if (!exist.paymentHtml) {
              exist.paymentHtml = ALI.pagePayForm({ outTradeNo: exist.payNo, totalAmount: exist.amount, subject: alipaySubject(o) });
            }
            db.save();
          } catch (e) { /* 取码失败保底走收银台表单 */ }
        }
        ctx.ok(paymentVO(exist)); return;
      }
      if ((exist.channel || 'MOCK') === 'ALIPAY' && alipayOn) {
        // 切走前必须确保旧支付宝单不再可付，否则用户可能在旧收银台付款造成重复扣款：
        // 已支付 → 按成功入账并拒绝切换；未支付 → 关单（或交易从未创建）后才作废放行。
        const q = await syncAlipayPaid(exist, o, u);
        if (q.paid) {
          throw biz('该支付宝订单已完成支付，请刷新订单状态');
        }
        const c = await ALI.close(exist.payNo);
        const safeVoid = c.closed
          || c.subCode === 'ACQ.TRADE_NOT_EXIST'
          || q.tradeStatus === 'TRADE_CLOSED';
        if (!safeVoid) {
          throw biz('支付宝订单暂时无法关闭（可能正在支付中），请完成支付或稍后再试');
        }
      }
      // 演示渠道之间切换：旧模拟单直接作废，不涉及真实资金
      exist.status = 'FAILED';
    }
    const payNo = `P${compact()}${U.randCode(8)}`;
    const pay = {
      id: db.nextId('payments'), payNo, orderId: o.id,
      channel: want, amount: o.payAmount, status: 'PENDING', mock: want === 'ALIPAY' ? 0 : 1,
      transactionId: null, codeUrl: want === 'ALIPAY' ? null : `mockpay://pay/${payNo}?channel=${want}`,
      createdAt: U.fmt(Date.now()),
      paidAt: null, refundNo: null, refundAmount: null, refundTime: null
    };
    if (want === 'ALIPAY') {
      try {
        pay.paymentHtml = ALI.pagePayForm({ outTradeNo: payNo, totalAmount: o.payAmount, subject: alipaySubject(o) });
        // 扫码付款：当面付官方短链优先（qr.alipay.com/...，二维码稀疏易扫）；
        // 应用未签约当面付时降级为 page.pay GET 网关链接（二维码稠密但同样可扫）。
        pay.codeUrl = (await ALI.precreate(payNo, o.payAmount, alipaySubject(o)))
          || ALI.pagePayUrl({ outTradeNo: payNo, totalAmount: o.payAmount, subject: alipaySubject(o) });
      } catch (e) {
        throw biz('支付宝下单失败：' + e.message);
      }
    }
    db.state.payments.push(pay);
    db.save();
    ctx.ok(paymentVO(pay));
  });

  app.post('/api/payments/:payNo/confirm', (ctx) => {
    const u = ctx.requireUser();
    const pay = db.state.payments.find((p) => p.payNo === ctx.params.payNo);
    if (!pay) throw biz('支付单不存在');
    const o = db.state.orders.find((x) => x.id === pay.orderId);
    if (!o || o.userId !== u.id) throw biz('无权操作该支付单');
    if (pay.status === 'SUCCESS') { ctx.ok(paymentVO(pay)); return; }
    if (pay.status !== 'PENDING') throw biz('支付单状态不支持确认');
    if ((pay.channel || 'MOCK') === 'ALIPAY' && ALI.enabled()) {
      // 真实通道：入账只认网关查询验签结果，模拟确认一律拒绝（与 Java 侧同口径）
      throw biz('支付宝为真实通道，请在收银台完成支付，系统会自动查询入账，不能模拟确认');
    }
    // 支付前复查商品在架且未过期
    const today = U.fmtDate(Date.now());
    for (const it of db.state.orderItems.filter((i) => i.orderId === o.id)) {
      const p = D.P(it.productId);
      if (!p || p.status !== 1 || (p.expiryDate && p.expiryDate < today)) {
        o.status = 'CANCELLED';
        o.cancelReason = '商品失效，订单自动取消';
        o.updatedAt = U.fmt(Date.now());
        pay.status = 'FAILED';
        RC.release(o.riderId);
        for (const i2 of db.state.orderItems.filter((i) => i.orderId === o.id)) {
          const pp = D.P(i2.productId);
          if (pp) D.pushStockLog(pp, i2.quantity, 'ORDER_CANCEL', o.orderNo, '商品失效回补库存', o.userId);
        }
        db.save();
        throw biz('商品已失效，订单已自动取消，资金未扣减');
      }
    }
    settlePaid(pay, o, u);
    db.save();
    ctx.ok(paymentVO(pay));
  });

  /* 支付宝同步回跳：不信任回跳参数，只用它定位支付单；是否入账以网关查询验签结果为准 */
  app.get('/api/payments/alipay/return', async (ctx) => {
    const payNo = String(ctx.query.out_trade_no || '').trim();
    const sc = String(ctx.query.sharecode || '').trim();
    const back = `/orders${sc ? `?sharecode=${encodeURIComponent(sc)}` : ''}`;
    const pay = payNo ? db.state.payments.find((p) => p.payNo === payNo) : null;
    if (pay && pay.channel === 'ALIPAY' && pay.status === 'PENDING' && ALI.enabled()) {
      const o = db.state.orders.find((x) => x.id === pay.orderId);
      const owner = o && db.state.users.find((x) => x.id === o.userId);
      if (o && owner) await syncAlipayPaid(pay, o, owner);
    }
    ctx.res.writeHead(302, { Location: back });
    ctx.res.end();
  });

  app.get('/api/payments/:payNo', async (ctx) => {
    const u = ctx.requireUser();
    const pay = db.state.payments.find((p) => p.payNo === ctx.params.payNo);
    if (!pay) throw biz('支付单不存在');
    if (pay.channel === 'ALIPAY' && pay.status === 'PENDING' && ALI.enabled()
      && Date.now() - (pay.lastQueryAt || 0) > 5000) {
      const o = db.state.orders.find((x) => x.id === pay.orderId);
      if (o && o.userId === u.id) await syncAlipayPaid(pay, o, u);
    }
    const o = db.state.orders.find((x) => x.id === pay.orderId);
    if (!o || o.userId !== u.id) throw biz('无权查看该支付单');
    ctx.ok(paymentVO(pay));
  });

  /* ---------- 支付方式管理（偏好写在用户记录上，随 state 落盘，重启不丢） ---------- */
  const PAY_CHANNELS = [
    { code: 'ALIPAY', name: '支付宝', desc: ALI.enabled() ? '支付宝网页支付（AI 网页应用收款）' : '需配置支付宝应用 APPID / 私钥 / 支付宝公钥', enabled: ALI.enabled(), demo: false },
    { code: 'WECHAT', name: '微信支付（演示）', desc: '演示通道：不发起真实扣款，仅用于流程展示', enabled: true, demo: true },
    { code: 'UNIONPAY', name: '云闪付（演示）', desc: '演示通道：不发起真实扣款，仅用于流程展示', enabled: true, demo: true }
  ];
  const firstEnabled = () => (PAY_CHANNELS.find((c) => c.enabled) || PAY_CHANNELS[0]).code;
  const prefOf = (uid) => {
    const u = db.state.users.find((x) => x.id === uid);
    const p = (u && u.paymentPref) || {};
    return { channel: p.channel || firstEnabled(), autoPay: p.autoPay === true };
  };

  app.get('/api/payments/channels', (ctx) => {
    const u = ctx.requireUser();
    ctx.ok({ channels: PAY_CHANNELS, preference: prefOf(u.id) });
  });

  app.get('/api/payments/preference', (ctx) => {
    const u = ctx.requireUser();
    ctx.ok(prefOf(u.id));
  });

  app.post('/api/payments/preference', (ctx) => {
    const u = ctx.requireUser();
    const body = ctx.body || {};
    if (!body.channel) throw biz('请选择支付方式');
    const ch = PAY_CHANNELS.find((c) => c.code === body.channel);
    if (!ch || !ch.enabled) throw biz('该支付方式未开通，请选择已开通的渠道');
    const pref = { channel: body.channel, autoPay: body.autoPay === true };
    u.paymentPref = pref;
    db.save();
    ctx.ok(pref);
  });

  /* ---------- 优惠试算 ---------- */
  app.post('/api/promotions/calculate', (ctx) => {
    const u = ctx.requireUser();
    const { lines, couponId, couponIds, usePoints } = ctx.body;
    if (!Array.isArray(lines) || !lines.length) throw biz('请选择要试算的商品');
    const ids = Array.isArray(couponIds) && couponIds.length ? couponIds.map(Number) : (couponId ? [Number(couponId)] : []);
    const promo = D.computePromotion(u, lines, ids, U.toBool(usePoints));
    // R-14 对齐：捎带结算商家（首个商品所属商家）自设营业时间，供前端非营业时段提示
    const prod = db.state.products.find((p) => p.id === Number(lines[0].productId));
    const m = prod && db.state.merchants.find((x) => x.id === prod.merchantId);
    ctx.ok({
      productTotal: promo.productTotal, memberDiscount: promo.memberDiscount,
      couponDiscount: promo.couponDiscount, pointsUsed: promo.pointsUsed, pointsDiscount: promo.pointsDiscount,
      payable: promo.payable, memberRate: promo.memberRate, perItemPrice: promo.perItemPrice,
      usedCoupon: promo.usedCoupon, usedCoupons: promo.usedCoupons, availableCoupons: promo.availableCoupons,
      merchantBusinessStart: (m && m.businessStart) || '08:00',
      merchantBusinessEnd: (m && m.businessEnd) || '22:00'
    });
  });

  /* ================= D1/D2：售后极速赔 + 缺重补差 ================= */
  const AS_TYPE_TEXT = { QUALITY: '商品变质', WEIGHT: '缺重少称', DAMAGE: '包装破损', WRONG: '发错商品', OTHER: '其他问题' };
  const AS_STATUS_TEXT = { PENDING: '待商家处理', REFUNDED: '已退款', CLOSED: '已关闭', REJECTED: '商家已拒绝' };
  const asVO = (t) => ({
    id: t.id, ticketNo: t.ticketNo, orderNo: t.orderNo, orderItemId: t.orderItemId,
    productId: t.productId, productName: t.productName, quantity: t.quantity,
    type: t.type, typeText: AS_TYPE_TEXT[t.type] || t.type,
    status: t.status, statusText: AS_STATUS_TEXT[t.status] || t.status,
    applyAmount: t.applyAmount, refundDiff: t.refundDiff,
    specWeight: t.specWeight, actualWeight: t.actualWeight,
    autoApproved: t.autoApproved, riskFlag: t.riskFlag,
    reason: t.reason, refundNo: t.refundNo, handleRemark: t.handleRemark,
    evidenceUrls: t.evidenceUrls || [], createdAt: t.createdAt
  });

  /**
   * 极速赔风控：金额 / 7 日频次 / 7 日累计（含同收货手机号跨账号）/ 凭证。
   * @returns {string|null} 阻断原因，null 表示可走自动通道
   */
  function fastRiskReason(order, u, estimate, evidenceCount) {
    const FAST_MAX_AMOUNT = 50;
    const FAST_MAX_COUNT = 3;
    const FAST_MAX_TOTAL = 200;
    if (estimate > FAST_MAX_AMOUNT) return `预估金额超过极速赔上限 ¥${FAST_MAX_AMOUNT}`;
    const since = Date.now() - 7 * 24 * 3600e3;
    // 同收货手机号聚合：同一收货人换账号重复索赔同样占用额度（仅按 userId 聚合可被刷号绕过）
    const sameReceiver = new Set(
      db.state.orders.filter((o) => o.receiverPhone && o.receiverPhone === order.receiverPhone).map((o) => o.id)
    );
    const recent = db.state.aftersaleTickets.filter(
      (t) => t.autoApproved && parseTime(t.createdAt) >= since && (t.userId === u.id || sameReceiver.has(t.orderId))
    );
    if (recent.length >= FAST_MAX_COUNT) return '7 日内极速赔次数已达上限';
    const total = recent.reduce((s, t) => s + (t.applyAmount || 0), 0);
    if (U.round2(total + estimate) > FAST_MAX_TOTAL) return '7 日内极速赔累计金额已达上限';
    if (!evidenceCount) return '未上传凭证，转人工核实';
    return null;
  }

  /* 凭证图片上传（登录即可） */
  app.post('/api/aftersale/evidence', (ctx) => {
    ctx.requireUser();
    const file = ctx.files && ctx.files.file;
    if (!file) throw biz('请选择要上传的凭证图片');
    if (file.data.length > 5 * 1024 * 1024) throw biz('凭证图片大小不能超过 5MB');
    const magic = file.data.subarray(0, 12);
    let ext = null;
    if (magic[0] === 0xff && magic[1] === 0xd8 && magic[2] === 0xff) ext = 'jpg';
    else if (magic[0] === 0x89 && magic[1] === 0x50 && magic[2] === 0x4e && magic[3] === 0x47) ext = 'png';
    else if (magic.toString('ascii', 0, 4) === 'RIFF' && magic.toString('ascii', 8, 12) === 'WEBP') ext = 'webp';
    else if (magic.toString('ascii', 0, 4) === '%PDF') ext = 'pdf';
    if (!ext) throw biz('仅支持 JPG / PNG / WebP / PDF 格式的凭证（图片或 PDF）');
    const name = `e_${U.randHex(16)}.${ext}`;
    const dir = path.join(__dirname, '..', 'uploads', 'evidence');
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, name), file.data);
    ctx.ok(`/uploads/evidence/${name}`);
  });

  /* 提交售后工单：极速赔自动审核 + 缺重自动补差 */
  app.post('/api/aftersale/apply', (ctx) => {
    const u = ctx.requireUser();
    const { orderNo, orderItemId, quantity, type, reason, evidenceUrls, actualWeight } = ctx.body || {};
    if (!reason || String(reason).trim().length < 10) throw biz('问题描述需 10 字以上，请补充现场细节');
    const order = db.state.orders.find((o) => o.orderNo === orderNo && o.userId === u.id);
    if (!order) throw biz('订单不存在');
    // 与后端同口径：退款审核期间禁止叠加售后申请，避免两条资金通道各自按满额计赔
    if (['APPLIED', 'APPROVED'].includes(order.refundStatus)) {
      throw biz('该订单有退款正在审核中，请勿重复申请');
    }
    // 售后针对「已收到的商品」：未发货无商品争议（退款走取消/整单退款通道），已完成订单限 7 天售后窗口
    const inWindow = order.status === 'COMPLETED'
      && order.receiveTime
      && parseTime(order.receiveTime) >= Date.now() - 7 * 24 * 3600e3;
    if (!['SHIPPED', 'DELIVERED'].includes(order.status) && !inWindow) {
      throw biz(order.status === 'PAID'
        ? '订单尚未发货：退款请使用「取消并退款」，售后申请请在收货后提交'
        : '当前订单状态不可申请售后');
    }
    const item = db.state.orderItems.find((i) => i.id === Number(orderItemId) && i.orderId === order.id);
    if (!item) throw biz('请选择要售后的商品');
    const qty = Math.max(1, Math.min(item.quantity, Number(quantity) || 1));
    const p = db.state.products.find((x) => x.id === item.productId);
    const now = U.fmt(Date.now());

    const ticket = {
      id: db.nextId('aftersaleTickets'), ticketNo: `AS${U.fmt(Date.now()).replace(/[-: ]/g, '')}${U.randCode(4)}`,
      userId: u.id, orderId: order.id, orderNo, orderItemId: item.id, productId: item.productId,
      productName: item.productName, quantity: qty, type, reason: String(reason).trim(),
      applyAmount: 0, refundDiff: null, specWeight: p?.specWeight ?? null, actualWeight: null,
      status: 'PENDING', autoApproved: 0, riskFlag: 0, refundNo: null,
      handleRemark: null, evidenceUrls: Array.isArray(evidenceUrls) ? evidenceUrls.slice(0, 9) : [],
      createdAt: now, handledAt: null
    };

    // 工单占用额度：明细层把在审也算进去（防叠多张待审工单各自满额获批，T5.5）；
    // 订单层只算在审——已完成的赔付已体现在 partialRefundAmount / compensateAmount 中
    const occupiedAmount = (pred) => db.state.aftersaleTickets
      .filter((x) => ['PENDING', 'REFUNDED'].includes(x.status) && pred(x))
      .reduce((s, x) => s + (x.refundDiff || x.applyAmount || 0), 0);
    const pendingOrderAmount = db.state.aftersaleTickets
      .filter((x) => x.orderId === order.id && x.status === 'PENDING')
      .reduce((s, x) => s + (x.refundDiff || x.applyAmount || 0), 0);

    if (type === 'WEIGHT' && p && p.specWeight) {
      // 缺重核验基于收货后的实测实重：未发货订单不存在真实实重，禁止申报（防「未收货先索赔」套利）
      if (!['SHIPPED', 'DELIVERED', 'COMPLETED'].includes(order.status)) {
        throw biz('订单尚未发货，缺重核验请在收货后申请');
      }
      const specTotal = p.specWeight * qty;
      // 未配置允许偏差时按 0 处理（任何缺口都补），与 Java AfterSaleServiceImpl 的
      // missingToleranceTreatsAsZero 同口径；镜像此前自作主张兜了个 5%，同一场景两端赔付额不同。
      const tol = p.weightTolerance != null ? Number(p.weightTolerance) : 0;
      const reported = Number(actualWeight);
      if (!reported || reported <= 0) throw biz('缺重少称需填写实测实重');
      // 交叉核验：商家拣货已称重则以其记录为准（用户自报不可单独作为赔付依据）；
      // 双方偏差 >5% 属争议件，一律转人工判断
      const merchantW = Number(item.actualWeight) > 0 ? Number(item.actualWeight) : null;
      const aw = merchantW || reported;
      ticket.actualWeight = Math.round(aw * 10) / 10;
      let weightRisk = null;
      if (merchantW && Math.abs(reported - merchantW) / merchantW > 0.05) {
        weightRisk = `用户填报实重 ${reported}g 与商家称重 ${merchantW}g 偏差超过 5%，转人工核实`;
      }
      const minOk = specTotal * (1 - tol);
      if (ticket.actualWeight >= minOk) {
        if (weightRisk) {
          // 争议件：用户主张缺重但商家称重达标，双方数据冲突，交商家复核
          ticket.status = 'PENDING';
          ticket.riskFlag = 1;
          ticket.applyAmount = 0;
          ticket.refundDiff = 0;
          ticket.handleRemark = weightRisk;
        } else {
          // 实重在允许偏差内：正常损耗，无需补差
          ticket.status = 'CLOSED';
          ticket.applyAmount = 0;
          ticket.refundDiff = 0;
          ticket.handledAt = now;
          ticket.handleRemark = `实重 ${ticket.actualWeight}g 在标重 ${specTotal}g 的允许偏差（±${Math.round(tol * 100)}%）内，属正常损耗`;
        }
      } else {
        const deficit = minOk - ticket.actualWeight;
        const paidTotal = item.price * qty;
        // 同明细累计赔付封顶：历史已退/在审合计不得超过实付，防反复索赔套利
        const already = occupiedAmount((x) => x.orderItemId === item.id);
        const remaining = U.round2(Math.max(0, paidTotal - already));
        const orderRemaining = U.round2(Math.max(0, R.remainingRefundable(order) - pendingOrderAmount));
        const diff = Math.min(remaining, orderRemaining, U.round2((deficit / specTotal) * paidTotal));
        ticket.applyAmount = diff;
        ticket.refundDiff = diff;
        if (diff <= 0) {
          // 已达实付上限：无剩余可赔空间，关闭工单
          ticket.status = 'CLOSED';
          ticket.handledAt = now;
          ticket.handleRemark = '该商品累计赔付已达实付金额上限，不再重复补差';
        } else {
          const risk = weightRisk || fastRiskReason(order, u, diff, ticket.evidenceUrls.length);
          if (risk) {
            ticket.status = 'PENDING';
            ticket.riskFlag = 1;
            ticket.handleRemark = risk;
          } else {
            ticket.status = 'REFUNDED';
            ticket.autoApproved = 1;
            ticket.handledAt = now;
            ticket.handleRemark = merchantW
              ? `缺重 ${Math.round(deficit)}g（以商家称重 ${merchantW}g 为准），自动补差 ¥${diff.toFixed(2)}，已原路退回`
              : `缺重 ${Math.round(deficit)}g，按实付单价自动补差 ¥${diff.toFixed(2)}，已原路退回`;
            // 缺重补差不退实物、不回销量，但必须走 compensate 内核（Java 同口径）：
            // 原先这里手写 pay.refundAmount + order.compensateAmount 是内核的第二份实现，
            // 漏了支付宝真实出金与统一通知模板，改内核时必然漏改这一份。
            ticket.refundNo = R.compensate(order, diff,
              `【缺重补差·极速赔】${ticket.reason}`, { notify: false, link: `/order/${orderNo}` });
          }
        }
      }
    } else {
      // 非 WEIGHT：按「实付 / 货款合计」分摊（与后端 estimateRefund 同口径，运费不退）。
      // 修复（T25）：原先读 order.productTotal——订单只有 totalAmount，undefined 让系数恒为 1，
      // 用券/积分抵扣过的订单按原价整行计赔，把客户没付的折扣部分也赔出去。
      const paidTotal = item.price * item.quantity;
      const goodsTotal = db.state.orderItems
        .filter((i) => i.orderId === order.id)
        .reduce((s, i) => s + (i.price || 0) * (i.quantity || 0), 0);
      const ratio = goodsTotal > 0 ? Math.min(1, (order.payAmount || 0) / goodsTotal) : 1;
      ticket.applyAmount = U.round2(item.price * qty * ratio);
      const already = occupiedAmount((x) => x.orderItemId === item.id);
      const remaining = Math.max(0, U.round2(paidTotal - already));
      if (ticket.applyAmount > remaining) ticket.applyAmount = remaining;
      const orderRemaining = U.round2(Math.max(0, R.remainingRefundable(order) - pendingOrderAmount));
      if (ticket.applyAmount > orderRemaining) ticket.applyAmount = orderRemaining;
      if (ticket.applyAmount <= 0) {
        ticket.status = 'CLOSED';
        ticket.applyAmount = 0;
        ticket.handledAt = now;
        ticket.handleRemark = '该商品累计退款已达实付金额上限，无法重复退款';
        db.state.aftersaleTickets.push(ticket);
        db.save();
        ctx.ok(asVO(ticket));
        return;
      }
      const fastRisk = fastRiskReason(order, u, ticket.applyAmount, ticket.evidenceUrls.length);
      if (!fastRisk) {
        ticket.status = 'REFUNDED';
        ticket.autoApproved = 1;
        ticket.handledAt = now;
        ticket.handleRemark = '凭证齐全小额工单，极速赔自动审核通过并原路退回';
        // 与 Java AfterSaleServiceImpl 的极速赔分支同口径：非缺重的售后走「真实部分退款内核」
        // （建退款单 + 记退款件数 + 回退销量/日销 + 冲回结算与发票）。
        // 原先在这里手写 pay.refundAmount / order.partialRefundAmount 两笔钱：
        // 销量不回退（热销榜与以销定采系统性虚高），退过的件数在 refundedQtyByItem 里也查不到。
        const refund = {
          id: db.nextId('refunds'), refundNo: `R${compact()}${U.randCode(8)}`,
          orderId: order.id, orderNo: order.orderNo, userId: u.id, merchantId: order.merchantId,
          kind: 'PARTIAL', amount: ticket.applyAmount,
          reason: `【售后极速赔·${ticket.type || 'QUALITY'}】${ticket.reason}`,
          status: 'APPLIED', auditRemark: null, applyTime: now, auditTime: null, refundTime: null, createdAt: now
        };
        db.state.refunds.push(refund);
        db.state.refundItems.push({
          id: db.nextId('refundItems'), refundId: refund.id, orderItemId: item.id,
          productId: item.productId, productName: item.productName, price: item.price,
          quantity: qty, amount: ticket.applyAmount
        });
        R.executeApprovedRefund(order, refund, '售后极速赔：凭证齐全小额自动审核通过', { notify: false });
        ticket.refundNo = refund.refundNo;
      } else {
        ticket.riskFlag = 1;
        ticket.handleRemark = fastRisk;
      }
    }

    db.state.aftersaleTickets.push(ticket);
    db.state.notifications.push({
      id: db.nextId('notifications'), userId: u.id, type: 'AFTER_SALE',
      title: ticket.status === 'REFUNDED' ? '售后已自动退款' : '售后工单已提交',
      content: ticket.status === 'REFUNDED'
        ? `工单 ${ticket.ticketNo} 已通过极速赔自动审核${ticket.refundDiff ? `，补差 ¥${ticket.refundDiff.toFixed(2)}` : ''} 原路退回。`
        : `工单 ${ticket.ticketNo} 已提交，商家将尽快处理。`,
      readFlag: 0, link: `/order/${orderNo}`, bizNo: `AFTER_SALE:${ticket.ticketNo}`, createdAt: now
    });
    // 转人工（PENDING）时通知商家处理；自动退款路径仅通知用户（与真实后端一致）
    if (ticket.status === 'PENDING') {
      const merchant = db.state.merchants.find((m) => m.id === order.merchantId);
      if (merchant) {
        db.state.notifications.push({
          id: db.nextId('notifications'), userId: merchant.userId, type: 'AFTER_SALE',
          title: `收到新的售后工单（${AS_TYPE_TEXT[ticket.type] || ticket.type}）`,
          content: `订单 ${orderNo} 的售后工单 ${ticket.ticketNo} 待处理：${ticket.productName} ×${ticket.quantity}，预估 ¥${ticket.applyAmount.toFixed(2)}，请在 48 小时内处理（超时系统将自动同意退款）。`,
          readFlag: 0, link: `/merchant/orders?orderNo=${orderNo}`, bizNo: `AFTER_SALE_MERCHANT:${ticket.ticketNo}`, createdAt: now
        });
      }
    }
    db.save();
    ctx.ok(asVO(ticket));
  });

  /* 我的售后工单 */
  app.get('/api/aftersale/my', (ctx) => {
    const u = ctx.requireUser();
    const list = db.state.aftersaleTickets
      .filter((t) => t.userId === u.id)
      .sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
    ctx.ok(list.map(asVO));
  });

  /* 手动触发一轮「待支付超时自动取消」扫描（对齐 Java 侧 OrderTimeoutTask 手动入口） */
  app.post('/api/admin/order-timeout/scan', (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(expireOrders());
  });

  // 对齐后端 OrderTimeoutTask @Scheduled：待支付 30 分钟自动取消（FDEMO 剧本单豁免，口径同 expireOrders）。
  // 分享链接网关后收不到支付异步回调，读取路径的懒取消 + 此定时器双保险兜底。
  const orderTimeoutTimer = setInterval(expireOrders, 60 * 1000);
  orderTimeoutTimer.unref();

  // 对齐后端 PlatformDeliveryTask @Scheduled：平台运力订单自动取货/送达（演示环境 30 秒一轮）
  const platformTimer = setInterval(advancePlatformOrders, 30 * 1000);
  platformTimer.unref();

  // 自有运力自动补派：对齐后端 SelfDispatchRetryTask——下单瞬间未挂上骑手的单，
  // 运力恢复后每分钟自动重跑调度引擎（商家手动「重新派单」保留为急单立即重试入口）
  const selfRetryTimer = setInterval(retrySelfDispatch, 60 * 1000);
  selfRetryTimer.unref();

  /* 手动触发一轮支付宝待支付单对账：查网关决定入账或取消（异步通知进不来时的替代通道） */
  app.post('/api/admin/payment-reconcile/scan', async (ctx) => {
    ctx.requireRole('ADMIN');
    ctx.ok(await reconcileAlipayPending());
  });

  // 真实支付宝通道下每分钟自动对账一轮；未配置密钥时不建定时器（对账本身也会直接返回 enabled=false）
  if (ALI.enabled()) {
    setInterval(() => {
      reconcileAlipayPending().catch((e) => console.warn('[reconcile] 对账扫描失败:', e.message));
    }, 60000);
  }

  /* ================= 配送可达性与履约方式（Java: GET /api/orders/eligibility） ================= */
  const haversineKm = (lat1, lng1, lat2, lng2) => {
    const R0 = 6371;
    const rad = (x) => x * Math.PI / 180;
    const dLat = rad(lat2 - lat1);
    const dLng = rad(lng2 - lng1);
    const a = Math.sin(dLat / 2) ** 2 + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLng / 2) ** 2;
    return U.round2(2 * R0 * Math.asin(Math.sqrt(a)));
  };

  app.get('/api/orders/eligibility', (ctx) => {
    const u = ctx.requireUser();
    const merchantId = Number(ctx.q('merchantId'));
    if (!merchantId) throw biz('merchantId 不能为空');
    const m = db.state.merchants.find((x) => x.id === merchantId);
    if (!m) throw biz('商家不存在');
    // 与 Java /api/orders/eligibility 同口径：优先 addressId 读收货地址档案（校验归属），
    // 否则用 query 里的 lat/lng/city/district 构造临时地址。
    const addressId = Number(ctx.q('addressId'));
    let lat = Number(ctx.q('latitude', ctx.q('lat')));
    let lng = Number(ctx.q('longitude', ctx.q('lng')));
    let owned = null;
    if (addressId) {
      owned = db.state.addresses.find((x) => x.id === addressId && x.userId === u.id);
      if (!owned) throw biz('收货地址不存在');
      if (owned.latitude != null && owned.longitude != null) {
        lat = Number(owned.latitude); lng = Number(owned.longitude);
      }
    }
    const city = String(ctx.q('city', (owned && owned.city) || '') || '');
    const district = String(ctx.q('district', (owned && owned.district) || '') || '');
    const coldFlag = String(ctx.q('coldChain', '') || '');
    const requireColdChain = coldFlag === 'true' || coldFlag === '1';
    // 坐标完整性：门店或收货地址任一缺坐标都按不可判半小时达处理（Java hasCoord 同口径）
    const hasCoord = Number.isFinite(lat) && Number.isFinite(lng)
      && m.latitude != null && m.longitude != null;
    let distanceKm = null;
    if (hasCoord) distanceKm = haversineKm(Number(m.latitude), Number(m.longitude), lat, lng);
    const radiusKm = Number(m.deliveryRadiusKm || 0);
    const halfHourCapable = m.halfHourEnabled === 1 || m.halfHourEnabled === true;

    // 与 Java DeliveryReasonCode / DeliveryEligibilityServiceImpl 完全同口径：
    // 判定顺序 坐标 → 门店半径 → 城市配送区域 → 区县冷链覆盖 → 运力；
    // 前几步不满足只降级 STANDARD 并给原因码（orderable 保持 true），
    // 六个原因码里只有 CITY_UNSUPPORTED 真正拒单（rejectsOrder）。
    const vo = (mode, orderable, reasonCode, reasonText, message) => ctx.ok({
      merchantId,
      mode,
      modeText: mode === 'HALF_HOUR' ? '半小时达' : '标准配送',
      distanceKm,
      radiusKm,
      orderable,
      reasonCode,
      reasonText,
      coldChainChecked: requireColdChain,
      message
    });
    const standard = (code, text, extra) => vo('STANDARD', true, code, text,
      `${text}，${extra || '已按标准配送'}`);

    // 1. 坐标完整性
    if (!hasCoord) {
      return standard('NO_COORD', '缺少门店或收货地址坐标', '补充坐标后可重新判定半小时达');
    }
    // 2. 门店半径：半径未配置或越界都不承诺半小时达（对应 Java OUT_OF_RADIUS / 半径缺失）
    if (!(radiusKm > 0) || distanceKm > radiusKm) {
      const detail = !(radiusKm > 0)
        ? '门店未配置配送半径'
        : `直线距离 ${distanceKm} km，配送半径 ${radiusKm} km`;
      return standard('OUT_OF_RADIUS', '超出本店配送半径', `已按标准配送（${detail}）`);
    }
    // 3. 城市是否有配送区域（唯一拒单原因）
    const normCity = (v) => String(v || '').trim().replace(/市$/, '');
    const cityHit = (db.state.deliveryZones || []).some((z) => normCity(z.city) === normCity(city));
    if (!cityHit) {
      return vo('STANDARD', false, 'CITY_UNSUPPORTED', '该城市不在配送范围内',
        '该城市不在配送范围内，请更换收货地址后再下单');
    }
    // 4. 区县冷链覆盖：仅冷链单参与（对应 Java DISTRICT_UNSUPPORTED，同样是降级不拒单）
    if (requireColdChain) {
      const cov = DL.evaluate(city, district);
      if (!cov.covered) {
        return standard('DISTRICT_UNSUPPORTED', '该区县不支持冷链配送',
          `已按标准配送（${cov.reason}）`);
      }
    }
    const halfHour = halfHourCapable && distanceKm != null && distanceKm <= radiusKm;
    return vo(halfHour ? 'HALF_HOUR' : 'STANDARD', true, null, null,
      halfHour ? '预计 30 分钟内送达' : '按标准配送履约');
  });

  /* ================= 跨店合单（Java: /api/orders/group/**） ================= */
  const groupOrdersOf = (groupNo, userId) => {
    // Mock 订单模型未落 groupNo：兼容单店订单，把 orderNo 视作组号（Java 单店单同样 groupNo=orderNo）
    return db.state.orders.filter((o) => o.userId === userId
      && (o.groupNo === groupNo || (o.orderNo === groupNo && !o.groupNo)));
  };

  app.get('/api/orders/group/:groupNo', (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    const groupNo = String(ctx.params.groupNo);
    const orders = groupOrdersOf(groupNo, u.id);
    if (!orders.length) throw biz('账单不存在');
    const sum = (k) => U.round2(orders.reduce((s, o) => s + Number(o[k] || 0), 0));
    ctx.ok({
      groupNo,
      merchantCount: new Set(orders.map((o) => o.merchantId)).size,
      orderCount: orders.length,
      status: orders[0].status,
      totalAmount: sum('totalAmount'),
      payAmount: sum('payAmount'),
      freightAmount: sum('freightAmount'),
      discountAmount: sum('discountAmount'),
      orders: orders.map((o) => D.orderVO(o))
    });
  });

  app.post('/api/orders/group/:groupNo/cancel', (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    const groupNo = String(ctx.params.groupNo);
    const orders = groupOrdersOf(groupNo, u.id);
    if (!orders.length) throw biz('账单不存在');
    if (orders.every((o) => o.status === 'CANCELLED')) {
      ctx.ok({ groupNo, alreadyClosed: true, cancelledCount: 0, message: '该账单已取消，无需重复操作' });
      return;
    }
    if (orders.some((o) => o.status !== 'CREATED')) throw biz('已支付账单不支持整单取消，请按店铺申请退款');
    const reason = ctx.q('reason') || (ctx.body || {}).reason || '用户取消合单';
    const now = U.fmt(Date.now());
    for (const o of orders) {
      restoreOrderAssets(o);
      o.status = 'CANCELLED';
      o.cancelReason = reason;
      o.updatedAt = now;
      RC.release(o.riderId);
      for (const pay of db.state.payments) if (pay.orderId === o.id && pay.status === 'PENDING') pay.status = 'FAILED';
      D.pushNotification(u.id, 'ORDER', '订单已取消', `您的订单 ${o.orderNo} 已取消，退款/资产将原路返回`, `/orders?orderNo=${o.orderNo}`, `CANCEL:${o.orderNo}`);
    }
    db.save();
    ctx.ok({ groupNo, cancelledCount: orders.length, message: `已取消 ${orders.length} 张子单` });
  });

  /* ================= 合单支付（Java: POST /api/payments/group/create） ================= */
  app.post('/api/payments/group/create', (ctx) => {
    const u = ctx.requireUser();
    expireOrders();
    const groupNo = String((ctx.body || {}).groupNo || '').trim();
    if (!groupNo) throw biz('groupNo 不能为空');
    const orders = groupOrdersOf(groupNo, u.id);
    if (!orders.length) throw biz('账单不存在');
    if (orders.some((o) => o.status !== 'CREATED')) throw biz('账单状态不支持支付');
    const want = String((ctx.body || {}).channel || 'WECHAT').trim().toUpperCase();
    if (!['WECHAT', 'UNIONPAY'].includes(want)) throw biz('合单支付当前仅支持演示渠道（微信 / 云闪付）');
    const exist = db.state.payments.find((p) => orders.some((o) => o.id === p.orderId) && p.status === 'PENDING');
    if (exist && (exist.channel || 'MOCK') === want) { ctx.ok({ ...paymentVO(exist), groupNo }); return; }
    for (const p of db.state.payments) {
      if (orders.some((o) => o.id === p.orderId) && p.status === 'PENDING') p.status = 'FAILED';
    }
    const amount = U.round2(orders.reduce((s, o) => s + Number(o.payAmount || 0), 0));
    const payNo = `PG${compact()}${U.randCode(8)}`;
    const pay = {
      id: db.nextId('payments'), payNo, orderId: orders[0].id, channel: want, amount,
      status: 'PENDING', mock: 1, transactionId: null,
      codeUrl: `mockpay://pay/${payNo}?channel=${want}&group=${encodeURIComponent(groupNo)}`,
      paymentHtml: null, createdAt: U.fmt(Date.now()), paidAt: null, refundNo: null, refundAmount: 0, refundTime: null,
      groupNo
    };
    db.state.payments.push(pay);
    db.save();
    ctx.ok({ ...paymentVO(pay), groupNo });
  });
};
