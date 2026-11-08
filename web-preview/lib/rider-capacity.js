/**
 * 骑手运力与派单判定（与后端 RiderCapacity / RiderCapacityServiceImpl 同口径的演示镜像）。
 *
 * 四条硬门槛 + 一条就近排序：在线（非 OFFLINE）→ 有并单余量（在途单 < maxLoad）
 * → 收货地址在服务半径内 → 赶得上承诺时间（ETA + 每单并单附加耗时 ≤ 承诺剩余分钟），
 * 满足者里取距离最近、id 最小者。运力事实以订单为准：状态位只是加速标记，
 * OFFLINE 由骑手端自报、不被订单事实覆盖。
 *
 * Node 演示端为单线程请求处理，无需数据库行锁：判定与赋值天然串行即等价于临界区。
 */
const db = require('./store');
const U = require('./util');

const OCCUPYING = ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED'];
const IDLE = 'IDLE';
const DISPATCHED = 'DISPATCHED';
const OFFLINE = 'OFFLINE';
const DEFAULT_MAX_LOAD = 3;
const DEFAULT_RADIUS_KM = 3.0;
const SHARE_PENALTY_MINUTES = 4;

const isOccupying = (status) => OCCUPYING.includes(status);
const normalizeMaxLoad = (n) => (!n || n < 1 ? DEFAULT_MAX_LOAD : n);
const normalizeRadiusKm = (r) => (!r || r <= 0 || Number.isNaN(r) ? DEFAULT_RADIUS_KM : r);
const hasHeadroom = (activeOrders, maxLoad) => activeOrders < normalizeMaxLoad(maxLoad);

/** 状态位应有的值：满载即已派单，未满载即可派（OFFLINE 由骑手端掌控，不由此推导） */
function expectedStatus(activeOrders, maxLoad) {
  return hasHeadroom(activeOrders, maxLoad) ? IDLE : DISPATCHED;
}

function activeOrdersOf(riderId) {
  if (riderId == null) return 0;
  return db.state.orders.filter((o) => o.riderId === riderId && isOccupying(o.status)).length;
}

/** 按在途订单双向纠偏状态位（跳过 OFFLINE），返回改写条数 */
function syncFlags() {
  let healed = 0;
  for (const r of db.state.riders) {
    if (r.status === OFFLINE) continue;
    const want = expectedStatus(activeOrdersOf(r.id), r.maxLoad);
    if (r.status !== want) {
      r.status = want;
      healed++;
    }
  }
  return healed;
}

/** 该候选在当前负载下是否赶得上承诺时间（promiseMinutes ≤ 0 表示不设时效约束） */
function canMeetPromise(c) {
  if (!c.promiseMinutes || c.promiseMinutes <= 0) return true;
  const minutes = Math.ceil((c.etaMinutes || 0) + Math.max(0, c.activeOrders) * SHARE_PENALTY_MINUTES);
  return minutes <= c.promiseMinutes;
}

/** 硬门槛：在线 + 有并单余量 + 有坐标 + 在服务半径内（时效不在此判定） */
function passHardGates(candidates) {
  return candidates.filter((c) => c && c.status !== OFFLINE
    && hasHeadroom(c.activeOrders, c.maxLoad)
    && Number.isFinite(c.distanceKm)
    && c.distanceKm <= normalizeRadiusKm(c.radiusKm));
}

const byDistance = (a, b) => (a.distanceKm === b.distanceKm ? a.riderId - b.riderId : a.distanceKm - b.distanceKm);

/** 可派候选排序表：硬门槛 + 赶得上承诺时间，再按距离升序、id 升序 */
function rankEligible(candidates) {
  return passHardGates(candidates).filter(canMeetPromise).sort(byDistance);
}

/** 预计超承诺分钟数（≤0 表示仍赶得上） */
function riskMinutes(c) {
  if (!c.promiseMinutes || c.promiseMinutes <= 0) return 0;
  return Math.ceil((c.etaMinutes || 0) + Math.max(0, c.activeOrders) * SHARE_PENALTY_MINUTES) - c.promiseMinutes;
}

/** 过了硬门槛但赶不上承诺时间的候选：按超时风险升序、距离升序 */
function rankAtRisk(candidates) {
  return passHardGates(candidates)
    .filter((c) => !canMeetPromise(c))
    .sort((a, b) => (riskMinutes(a) !== riskMinutes(b)
      ? riskMinutes(a) - riskMinutes(b)
      : byDistance(a, b)));
}

/** 无可派候选时的具体原因（供日志与运力页解释「为什么没挂骑手」），分档口径与后端 RiderCapacity.rejection 一致 */
function rejection(candidates, hasGeo) {
  if (!candidates.length) return { reason: 'NO_RIDER_POOL', detail: '本店暂无骑手运力记录' };
  const online = candidates.filter((c) => c.status !== OFFLINE);
  if (!online.length) return { reason: 'ALL_OFFLINE', detail: `全部 ${candidates.length} 名骑手未上线` };
  const free = online.filter((c) => hasHeadroom(c.activeOrders, c.maxLoad));
  if (!free.length) {
    return { reason: 'ALL_FULL', detail: `${online.length} 名在线骑手已满载（在途单已达并单上限）` };
  }
  // 「地址没坐标」与「骑手没上报坐标」是两种原因：后者若混进超圈档会算出 NaN km
  if (!hasGeo) return { reason: 'NO_COORDINATE', detail: '收货地址缺少坐标，无法就近匹配' };
  const located = free.filter((c) => Number.isFinite(c.distanceKm));
  if (!located.length) {
    return { reason: 'NO_COORDINATE', detail: `${free.length} 名可派骑手缺少坐标，无法就近匹配` };
  }
  const inRadius = located.filter((c) => c.distanceKm <= normalizeRadiusKm(c.radiusKm));
  if (!inRadius.length) {
    const nearest = Math.min(...located.map((c) => c.distanceKm));
    return { reason: 'OUT_OF_RADIUS', detail: `收货地址距最近可派骑手约 ${nearest.toFixed(1)} km，超出全部骑手服务半径` };
  }
  // 走到这里说明半径内确有骑手却拿不出候选：只可能是并发派单已把运力占满
  return { reason: 'ALL_FULL', detail: `半径内 ${inRadius.length} 名骑手的运力已在并发复核中被占满` };
}

/**
 * 最近一次「这单为什么没挂骑手」，按商家分键（与后端 lastDegrade 一致）：
 * 内存态、不落盘、派单成功即清除，别家商家看不到本店降级原因。
 */
const lastDegrade = new Map();

/**
 * 抢占一名运力。
 * @param opts { merchantId, promiseMinutes, etaMinutes }
 *             商家归属（与后端一致：只在归属该商家的运力池里派单）、
 *             承诺剩余分钟（≤0 不设约束）与本单预计配送耗时
 * @return { rider, reason, detail } rider 为 null 表示未挂骑手（下单不因此失败）
 */
function claim(lat, lng, opts = {}) {
  syncFlags();
  // 与后端一致：没有商家归属就不派单（派单池按商家隔离），也不写降级原因
  if (opts.merchantId == null) {
    return { rider: null, reason: 'NO_RIDER_POOL', detail: '订单缺少商家归属，不参与派单' };
  }
  const promiseMinutes = Number(opts.promiseMinutes) || 0;
  const etaMinutes = Number(opts.etaMinutes) || 0;
  const hasGeo = lat != null && lng != null;
  const pool = db.state.riders.filter((r) => r.merchantId === opts.merchantId);
  const candidates = pool.map((r) => {
    const noCoord = !hasGeo || r.latitude == null || r.longitude == null;
    return {
      riderId: r.id,
      status: r.status,
      activeOrders: activeOrdersOf(r.id),
      maxLoad: normalizeMaxLoad(r.maxLoad),
      distanceKm: noCoord ? NaN : U.distanceKm(lat, lng, r.latitude, r.longitude),
      radiusKm: normalizeRadiusKm(r.serviceRadiusKm),
      etaMinutes,
      promiseMinutes
    };
  });
  // 先取时效可行的最近骑手；只剩「半径内但赶不上承诺时间」的骑手时按风险最小兜底派单
  // ——不派等于这单没人送，比轻微超时更糟。硬约束（离线/满载/超圈/缺坐标）才真的不派。
  const ordered = [...rankEligible(candidates), ...rankAtRisk(candidates)];
  if (!ordered.length) {
    const { reason, detail } = rejection(candidates, hasGeo);
    lastDegrade.set(opts.merchantId, detail); // 供商家运力页解释「这单为什么没挂骑手」
    return { rider: null, reason, detail };
  }
  const best = ordered[0];
  const rider = db.state.riders.find((r) => r.id === best.riderId);
  rider.status = expectedStatus(best.activeOrders + 1, rider.maxLoad);
  lastDegrade.delete(opts.merchantId);
  const atRisk = !canMeetPromise(best);
  return {
    rider,
    reason: atRisk ? 'ASSIGNED_AT_RISK' : 'ASSIGNED',
    detail: atRisk
      ? `超时风险兜底：就近 ${best.distanceKm.toFixed(2)} km，预计超承诺 ${riskMinutes(best)} 分钟`
      : `就近命中，距离 ${best.distanceKm.toFixed(2)} km`
  };
}

/** 释放运力：按在途订单重算该骑手状态位（幂等，OFFLINE 不动） */
function release(riderId) {
  if (riderId == null) return;
  const r = db.state.riders.find((x) => x.id === riderId);
  if (!r || r.status === OFFLINE) return;
  const want = expectedStatus(activeOrdersOf(riderId), r.maxLoad);
  if (r.status !== want) r.status = want;
}

/**
 * 给订单挂运力：已有骑手则沿用（并确保状态位与事实一致），没有则就近新占一名。
 * 发货时复用此函数——下单时未挂上骑手的订单，发货时补挂。
 */
function attach(order, lat, lng, opts = {}) {
  if (order.riderId != null) {
    syncFlags();
    return db.state.riders.find((r) => r.id === order.riderId) || null;
  }
  const { rider } = claim(lat, lng, {
    merchantId: opts.merchantId === undefined ? order.merchantId : opts.merchantId,
    promiseMinutes: opts.promiseMinutes,
    etaMinutes: opts.etaMinutes
  });
  if (rider) {
    order.riderId = rider.id;
    order.riderName = rider.name;
  }
  return rider;
}

/** 运力视图（字段与后端 RiderCapacityVO 对齐；merchantId 传入时只统计该商家运力池） */
function overview(merchantId) {
  syncFlags();
  const pool = merchantId == null
    ? db.state.riders
    : db.state.riders.filter((r) => r.merchantId === merchantId);
  const riders = pool.map((r) => {
    const active = db.state.orders
      .filter((o) => o.riderId === r.id && isOccupying(o.status))
      .sort((a, b) => b.id - a.id);
    const maxLoad = normalizeMaxLoad(r.maxLoad);
    return {
      id: r.id,
      name: r.name,
      phone: r.phone,
      status: r.status,
      activeOrders: active.length,
      maxLoad,
      headroom: Math.max(0, maxLoad - active.length),
      serviceRadiusKm: r.serviceRadiusKm == null ? null : r.serviceRadiusKm,
      userId: r.userId == null ? null : r.userId,
      latitude: r.latitude == null ? null : r.latitude,
      longitude: r.longitude == null ? null : r.longitude,
      latestOrderNo: active.length ? active[0].orderNo : null
    };
  });
  const idle = riders.filter((x) => x.status !== OFFLINE && x.headroom > 0).length;
  const inFlightOrders = riders.reduce((s, x) => s + x.activeOrders, 0);
  const totalCapacity = riders.reduce((s, x) => s + x.maxLoad, 0);
  return {
    total: riders.length,
    idle,
    busy: riders.length - idle,
    inFlightOrders,
    totalCapacity,
    freeCapacity: Math.max(0, totalCapacity - inFlightOrders),
    degradeReason: merchantId == null ? null : (lastDegrade.get(merchantId) || null),
    note: `运力口径：在线骑手按并单容量承载（每人上限见「在途/上限」），下单即占用，`
      + `完成收货/取消/全额退款后释放；派单依次要求在线、有余量、收货地址在服务半径内、`
      + `赶得上承诺时间，命中者里就近取一人。当前总容量 ${totalCapacity}，剩余 ${Math.max(0, totalCapacity - inFlightOrders)}。`,
    riders
  };
}

/**
 * 派单用送达时效：订单快照 → 距离快照 → 商家坐标↔收货坐标现算，三级取值。
 * 与 Java OrderServiceImpl.resolveDispatchEta 同口径。返回 0 表示坐标不全、估不出时效。
 * 缺快照直接把时效当 0 会让「赶得上承诺」这条硬门槛空转，所以必须现算再派。
 */
function resolveEta(order, address) {
  const eta = Number(order.etaMinutes) || 0;
  if (eta > 0) return eta;
  let km = Number(order.deliveryDistanceKm) || 0;
  if (!km) {
    const m = db.state.merchants.find((x) => x.id === order.merchantId);
    if (m && address && m.latitude != null && address.latitude != null) {
      km = U.distanceKm(m.latitude, m.longitude, address.latitude, address.longitude);
    }
  }
  if (!km) return 0;
  return order.deliveryMode === 'HALF_HOUR'
    ? 30 : Math.min(90, Math.max(20, Math.round(km / 20 * 60) + 15));
}

module.exports = {
  OCCUPYING, IDLE, DISPATCHED, OFFLINE, DEFAULT_MAX_LOAD, DEFAULT_RADIUS_KM, SHARE_PENALTY_MINUTES,
  isOccupying, normalizeMaxLoad, normalizeRadiusKm, hasHeadroom, expectedStatus, activeOrdersOf,
  syncFlags, canMeetPromise, passHardGates, rankEligible, rankAtRisk, riskMinutes,
  rejection, claim, release, attach, overview, resolveEta
};
