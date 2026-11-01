'use strict';
/**
 * 骑手运力占用与派单判定（web-preview 演示镜像）确定性单测。
 * 离线跑：PERSIST=0 内存态，不读写 app-data，不起服务。
 * 跑法：node tests/rider_capacity_unit.cjs
 * 断言口径与后端 RiderCapacityTest / RiderCapacityServiceImpl 一致：
 * 并单容量（maxLoad）承载多单 + 服务半径围栏 + 承诺时效可行 + 风险兜底，
 * 状态位 IDLE=可派（仍有余量）、DISPATCHED=满载、OFFLINE=骑手自报未上线。
 */
process.env.PERSIST = '0';

const assert = require('node:assert/strict');
const db = require('../web-preview/lib/store');
const RC = require('../web-preview/lib/rider-capacity');

let passed = 0;
function ok(name, fn) {
  try {
    fn();
    passed++;
    console.log(`  PASS  ${name}`);
  } catch (e) {
    console.error(`  FAIL  ${name}\n        ${e.message}`);
    process.exitCode = 1;
  }
}

/** 骑手池：1 号离收货点最近，3 号最远；坐标故意错开便于验证就近 */
function fixtureRiders() {
  return [
    { id: 1, name: '骑手甲', phone: '13800000001', latitude: 30.6000, longitude: 103.9800, status: 'IDLE', merchantId: 1 },
    { id: 2, name: '骑手乙', phone: '13800000002', latitude: 30.6200, longitude: 104.0200, status: 'IDLE', merchantId: 1 },
    { id: 3, name: '骑手丙', phone: '13800000003', latitude: 30.5700, longitude: 103.9300, status: 'IDLE', merchantId: 1 }
  ];
}

/** 收货点：离 1 号最近 */
const DEST = { lat: 30.6010, lng: 103.9810 };

function newOrder(id, riderId = null, status = 'CREATED') {
  return { id, orderNo: `T${id}`, userId: 100, merchantId: 1, riderId, riderName: null, status };
}

/** 把 n 单挂到指定骑手身上（构造在途负载，便于验证并单与满载） */
function load(riderId, n, status = 'PAID') {
  const base = db.state.orders.length;
  for (let i = 1; i <= n; i++) db.state.orders.push(newOrder(base + i, riderId, status));
}

console.log('骑手运力与派单判定单测（web-preview 镜像）');

ok('在途口径：下单到送达占用运力，完成/取消不占用', () => {
  ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED'].forEach((s) => assert.equal(RC.isOccupying(s), true, s));
  ['COMPLETED', 'CANCELLED', 'REFUNDED', null].forEach((s) => assert.equal(RC.isOccupying(s), false, String(s)));
});

ok('就近派单：可派骑手里取离收货地址最近者，未满载仍保持可派', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  const order = newOrder(1);
  db.state.orders.push(order);
  const picked = RC.attach(order, DEST.lat, DEST.lng);
  assert.equal(picked.id, 1, '应命中最近的 1 号');
  assert.equal(order.riderId, 1);
  assert.equal(order.riderName, '骑手甲');
  assert.equal(RC.activeOrdersOf(1), 1);
  // 并单口径：1/3 仍有余量 → 状态位是可派而不是满载
  assert.equal(picked.status, RC.IDLE);
  assert.equal(RC.expectedStatus(1, 3), RC.IDLE);
});

ok('并单容量：未达上限的骑手继续接第 2、3 单，不再是一人一单', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  db.state.riders[0].maxLoad = 3;
  db.state.riders[1].maxLoad = 3;
  for (let i = 1; i <= 3; i++) {
    const o = newOrder(i);
    db.state.orders.push(o);
    const r = RC.attach(o, DEST.lat, DEST.lng);
    assert.equal(r.id, 1, `第 ${i} 单仍应命中最近的 1 号（未达上限）`);
  }
  assert.equal(RC.activeOrdersOf(1), 3);
  assert.equal(db.state.riders[0].status, RC.DISPATCHED, '达到上限后置为满载');
  assert.equal(RC.activeOrdersOf(2), 0, '未占用第二名运力');
});

ok('满载判定：在途单已达上限的骑手不参与派单，全满载给出 ALL_FULL 原因', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  db.state.riders.forEach((r) => { r.maxLoad = 1; });
  load(1, 1); load(2, 1); load(3, 1);
  RC.syncFlags();
  const o = newOrder(99);
  db.state.orders.push(o);
  const { rider, reason, detail } = RC.claim(DEST.lat, DEST.lng, { merchantId: 1 });
  assert.equal(rider, null, '满载不得把订单挂到已满骑手');
  assert.equal(reason, 'ALL_FULL');
  assert.ok(/满载/.test(detail), detail);
  assert.equal(o.riderId, null, '未挂骑手时订单不绑骑手');
});

ok('未上线骑手不参与派单，但名下在途单仍占运力', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  db.state.riders.forEach((r) => { r.maxLoad = 3; r.serviceRadiusKm = 10; });
  db.state.riders[0].status = RC.OFFLINE;
  load(1, 1);
  const o = newOrder(9);
  db.state.orders.push(o);
  const { rider, reason } = RC.claim(DEST.lat, DEST.lng, { merchantId: 1 });
  assert.equal(rider.id, 2, '1 号虽最近且有余量，但 OFFLINE 不可派 → 顺延次近的 2 号');
  assert.equal(reason, 'ASSIGNED');
  RC.syncFlags();
  assert.equal(db.state.riders[0].status, RC.OFFLINE, '在途单事实不得覆盖骑手自报的 OFFLINE');
});

ok('服务半径：超出半径的候选被排除，全部超圈给出 OUT_OF_RADIUS 与最近距离', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  db.state.riders.forEach((r) => { r.serviceRadiusKm = 3.0; });
  const far = { lat: 31.60, lng: 105.98 }; // 约 130 km 外
  const r1 = RC.claim(far.lat, far.lng, { merchantId: 1 });
  assert.equal(r1.rider, null);
  assert.equal(r1.reason, 'OUT_OF_RADIUS');
  assert.ok(/km/.test(r1.detail) && !/NaN/.test(r1.detail), r1.detail);
  assert.equal(RC.overview(1).degradeReason, r1.detail, '降级原因按商家可见');
  assert.equal(RC.overview(2).degradeReason, null, '别家商家看不到本店降级原因');
  const near = RC.claim(DEST.lat, DEST.lng, { merchantId: 1 });
  assert.equal(near.rider.id, 1, '半径内仍可正常派单');
});

ok('时效可行：优先派赶得上的骑手；只剩赶不上的按风险最小兜底派单而非不派', () => {
  // 并单罚时 4 分钟/单：1 号带 2 单 + ETA 26 → 34 分钟，已超 30 分钟承诺
  const a = { riderId: 1, status: RC.IDLE, activeOrders: 2, maxLoad: 3, distanceKm: 0.4, radiusKm: 3, etaMinutes: 26, promiseMinutes: 30 };
  const b = { riderId: 2, status: RC.IDLE, activeOrders: 0, maxLoad: 3, distanceKm: 1.8, radiusKm: 3, etaMinutes: 26, promiseMinutes: 30 };
  const c = { riderId: 2, status: RC.IDLE, activeOrders: 1, maxLoad: 3, distanceKm: 2.2, radiusKm: 3, etaMinutes: 28, promiseMinutes: 30 };
  assert.equal(RC.canMeetPromise(a), false, '26+2×4=34 > 30');
  assert.equal(RC.canMeetPromise(b), true, '26+0=26 ≤ 30');
  assert.equal(RC.riskMinutes(a), 4);
  assert.equal(RC.riskMinutes(c), 2, '28+4=32，超承诺 2 分钟');
  assert.equal(RC.rankEligible([a, b]).map((x) => x.riderId).join(','), '2', '赶不上的 1 号不进可派表');
  assert.equal(RC.rankAtRisk([a, c])[0].riderId, 2, '超承诺少的排前面');
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  const o = newOrder(7);
  db.state.orders.push(o);
  const res = RC.claim(DEST.lat, DEST.lng, { merchantId: 1, promiseMinutes: 30, etaMinutes: 26 });
  assert.equal(res.reason, 'ASSIGNED', '时效赶得上时正常命中');
  assert.equal(res.rider.id, 1);
});

ok('距离相同取 id 较小者，与候选顺序无关（结果可复现）', () => {
  const same = [
    { riderId: 2, status: RC.IDLE, activeOrders: 0, maxLoad: 3, distanceKm: 1.0, radiusKm: 3, etaMinutes: 10, promiseMinutes: 0 },
    { riderId: 1, status: RC.IDLE, activeOrders: 0, maxLoad: 3, distanceKm: 1.0, radiusKm: 3, etaMinutes: 10, promiseMinutes: 0 }
  ];
  assert.equal(RC.rankEligible(same)[0].riderId, 1);
  assert.equal(RC.rankEligible(same.reverse())[0].riderId, 1);
});

ok('坐标缺失的骑手不参与派单，全缺坐标给出对应原因', () => {
  db.state.riders = [{ id: 9, name: '无坐标', phone: '13900000000', latitude: null, longitude: null, status: 'IDLE', merchantId: 1 }];
  db.state.orders = [];
  const r = RC.claim(DEST.lat, DEST.lng, { merchantId: 1 });
  assert.equal(r.rider, null);
  assert.equal(r.reason, 'NO_COORDINATE');
});

ok('缺少商家归属的订单一律不派单（与后端 merchantId 空值守卫一致）', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  const r = RC.claim(DEST.lat, DEST.lng, {});
  assert.equal(r.rider, null);
  assert.equal(r.reason, 'NO_RIDER_POOL');
  assert.equal(r.detail, '订单缺少商家归属，不参与派单');
});

ok('脏数据归一化：容量/半径缺失或非法回落到默认档', () => {
  assert.equal(RC.normalizeMaxLoad(0), RC.DEFAULT_MAX_LOAD);
  assert.equal(RC.normalizeMaxLoad(-2), RC.DEFAULT_MAX_LOAD);
  assert.equal(RC.normalizeMaxLoad(null), RC.DEFAULT_MAX_LOAD);
  assert.equal(RC.normalizeRadiusKm(0), RC.DEFAULT_RADIUS_KM);
  assert.equal(RC.normalizeRadiusKm(NaN), RC.DEFAULT_RADIUS_KM);
  assert.equal(RC.hasHeadroom(2, 0), true, '脏容量按默认 3 判定');
  assert.equal(RC.expectedStatus(3, 0), RC.DISPATCHED, '按默认 3 满载');
});

ok('状态位双向纠偏：假闲置满载、假忙回可派，OFFLINE 不被覆盖', () => {
  db.state.riders = fixtureRiders();
  db.state.riders[0].maxLoad = 1;
  db.state.riders[2].maxLoad = 3;
  db.state.orders = [newOrder(1, 3, 'PAID'), newOrder(2, 1, 'PAID')];
  db.state.riders[0].status = RC.IDLE;       // 假闲：满载却标可派
  db.state.riders[1].status = RC.DISPATCHED; // 假忙：无在途单却标满载
  RC.syncFlags();
  assert.equal(db.state.riders[0].status, RC.DISPATCHED);
  assert.equal(db.state.riders[1].status, RC.IDLE);
  assert.equal(db.state.riders[2].status, RC.IDLE, '1/3 单仍有余量 → 可派');
});

ok('释放：完成/取消后在途单减一，满载骑手回到可派并可再次接单', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  db.state.riders[0].maxLoad = 1;
  const o = newOrder(1, 1, 'PAID');
  db.state.orders.push(o);
  RC.syncFlags();
  assert.equal(db.state.riders[0].status, RC.DISPATCHED);
  o.status = 'COMPLETED';
  RC.release(1);
  assert.equal(db.state.riders[0].status, RC.IDLE);
  const next = newOrder(2);
  db.state.orders.push(next);
  assert.equal(RC.attach(next, DEST.lat, DEST.lng).id, 1, '释放后 1 号仍可就近接单');
});

ok('发货补挂：已有骑手的订单沿用原骑手，不再占用第二名', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  const o = newOrder(1, 3, 'PAID');
  db.state.orders.push(o);
  const same = RC.attach(o, DEST.lat, DEST.lng);
  assert.equal(same.id, 3, '沿用原骑手');
  assert.equal(o.riderId, 3);
  assert.equal(RC.activeOrdersOf(1), 0, '不得把已经挂了骑手的订单再占一名运力');
});

ok('按商家隔离：只在归属该商家的运力池里派单', () => {  db.state.riders = fixtureRiders();
  db.state.riders.forEach((r) => { r.merchantId = 1; });
  const other = { id: 7, name: '别家骑手', phone: '13800000007', latitude: 30.6010, longitude: 103.9810, status: 'IDLE', merchantId: 2 };
  db.state.riders.push(other);
  db.state.orders = [];
  const o = newOrder(1);
  db.state.orders.push(o);
  const { rider } = RC.claim(DEST.lat, DEST.lng, { merchantId: 1 });
  assert.equal(rider.id, 1, '别家骑手即使更近也不参与本店派单');
  assert.equal(RC.overview(1).total, 3, '本店运力视图不含别家骑手');
  assert.equal(RC.overview(2).total, 1);
});

ok('运力视图字段与后端 RiderCapacityVO 对齐', () => {
  db.state.riders = fixtureRiders();
  db.state.riders[0].maxLoad = 3;
  db.state.riders[0].serviceRadiusKm = 3.0;
  db.state.orders = [newOrder(1, 1, 'SHIPPED'), newOrder(2, 1, 'DELIVERED'), newOrder(3, null, 'PAID')];
  const v = RC.overview();
  ['total', 'idle', 'busy', 'inFlightOrders', 'totalCapacity', 'freeCapacity', 'degradeReason', 'note', 'riders']
    .forEach((k) => assert.ok(k in v, k));
  assert.equal(v.total, 3);
  assert.equal(v.inFlightOrders, 2, '只统计挂了骑手的在途单');
  assert.equal(v.totalCapacity, 3 * RC.DEFAULT_MAX_LOAD, '缺 maxLoad 按默认档计入总容量');
  assert.equal(v.freeCapacity, v.totalCapacity - v.inFlightOrders);
  assert.equal(v.riders.length, 3);
  ['id', 'name', 'phone', 'status', 'activeOrders', 'maxLoad', 'headroom', 'serviceRadiusKm', 'userId',
    'latitude', 'longitude', 'latestOrderNo'].forEach((k) => assert.ok(k in v.riders[0], k));
  assert.equal(v.riders[0].activeOrders, 2);
  assert.equal(v.riders[0].headroom, 1);
  assert.equal(v.riders[0].latestOrderNo, 'T2', '最近一单取 id 最大');
  assert.equal(v.riders[1].activeOrders, 0);
  assert.equal(v.idle, 3, '并单口径下带单但未满载仍计入可派');
  assert.equal(v.busy, 0);
  assert.ok(/并单容量/.test(v.note) && /总容量/.test(v.note), v.note.slice(0, 40));
});

console.log(process.exitCode ? `\n存在失败用例（通过 ${passed}）` : `\n全部通过（${passed} 例）`);
