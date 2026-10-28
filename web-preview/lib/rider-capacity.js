/**
 * 骑手运力占用（与后端 RiderCapacityServiceImpl 同口径的演示镜像）。
 *
 * 运力事实以订单为准：一名骑手同一时刻只承载一单，下单即占用（IDLE→DISPATCHED），
 * 完成收货 / 取消 / 全额退款后释放；状态位与该骑手在途订单数不一致时按订单纠偏。
 *
 * Node 演示端为单线程请求处理，无需数据库 CAS：状态位直接赋值即等价于原子抢占。
 */
const db = require('./store');
const U = require('./util');

const OCCUPYING = ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED'];
const IDLE = 'IDLE';
const DISPATCHED = 'DISPATCHED';

function isOccupying(status) {
  return OCCUPYING.includes(status);
}

/** 某骑手名下仍需履约的订单数 */
function activeOrders(riderId) {
  if (riderId == null) return 0;
  return db.state.orders.filter((o) => o.riderId === riderId && isOccupying(o.status)).length;
}

/** 状态位应有的值：有在途单即已派单，无在途单即空闲（事实以订单为准） */
function expectedStatus(activeOrders) {
  return activeOrders > 0 ? DISPATCHED : IDLE;
}

/** 按在途订单双向纠偏状态位（假忙→回空闲、假闲→置已派单），返回改写条数 */
function syncFlags() {
  let healed = 0;
  for (const r of db.state.riders) {
    const want = expectedStatus(activeOrders(r.id));
    if (r.status !== want) {
      r.status = want;
      healed++;
    }
  }
  return healed;
}

/** 就近占用一名空闲运力；满载返回 null（订单照常创建，只是不挂骑手） */
function claim(lat, lng) {
  syncFlags();
  const hasGeo = lat != null && lng != null;
  let best = null;
  let bestDist = Infinity;
  for (const r of db.state.riders) {
    if (r.status !== IDLE) continue;
    if (activeOrders(r.id) > 0) continue;
    if (r.latitude == null || r.longitude == null) continue;
    const d = hasGeo ? U.distanceKm(lat, lng, r.latitude, r.longitude) : 0;
    if (Number.isNaN(d)) continue;
    if (d < bestDist || (d === bestDist && best && r.id < best.id)) {
      bestDist = d;
      best = r;
    }
  }
  if (!best) return null;
  best.status = DISPATCHED;
  return best;
}

/** 释放运力：该骑手已无在途订单时置回空闲（幂等） */
function release(riderId) {
  if (riderId == null) return;
  if (activeOrders(riderId) > 0) return;
  const r = db.state.riders.find((x) => x.id === riderId);
  if (r && r.status !== IDLE) r.status = IDLE;
}

/**
 * 给订单挂运力：已有骑手则沿用（并确保状态位为已派单），没有则就近新占一名。
 * 发货时复用此函数——下单时满载没挂上骑手的订单，发货时补挂。
 */
function attach(order, lat, lng) {
  if (order.riderId != null) {
    syncFlags();
    return db.state.riders.find((r) => r.id === order.riderId) || null;
  }
  const picked = claim(lat, lng);
  if (picked) {
    order.riderId = picked.id;
    order.riderName = picked.name;
  }
  return picked;
}

/** 商家运力视图（字段与后端 RiderCapacityVO 对齐） */
function overview() {
  syncFlags();
  const riders = db.state.riders.map((r) => {
    const active = db.state.orders
      .filter((o) => o.riderId === r.id && isOccupying(o.status))
      .sort((a, b) => b.id - a.id);
    return {
      id: r.id,
      name: r.name,
      phone: r.phone,
      status: r.status,
      activeOrders: active.length,
      latitude: r.latitude == null ? null : r.latitude,
      longitude: r.longitude == null ? null : r.longitude,
      latestOrderNo: active.length ? active[0].orderNo : null
    };
  });
  const idle = riders.filter((r) => r.status === IDLE).length;
  return {
    total: riders.length,
    idle,
    busy: riders.length - idle,
    inFlightOrders: riders.reduce((s, r) => s + r.activeOrders, 0),
    note: '运力口径：一名骑手同一时刻只承载一单，下单即占用，完成收货/取消/全额退款后释放；'
      + '状态位与该骑手在途订单数不一致时按订单纠偏。',
    riders
  };
}

module.exports = {
  OCCUPYING, IDLE, DISPATCHED, isOccupying, activeOrders, expectedStatus,
  syncFlags, claim, release, attach, overview
};
