'use strict';
/**
 * 骑手运力占用（web-preview 演示镜像）确定性单测。
 * 离线跑：PERSIST=0 内存态，不读写 app-data，不起服务。
 * 跑法：node tests/rider_capacity_unit.cjs
 * 断言口径与后端 RiderCapacityTest / RiderCapacityServiceImpl 一致。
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
    { id: 1, name: '骑手甲', phone: '13800000001', latitude: 30.6000, longitude: 103.9800, status: 'IDLE' },
    { id: 2, name: '骑手乙', phone: '13800000002', latitude: 30.6200, longitude: 104.0200, status: 'IDLE' },
    { id: 3, name: '骑手丙', phone: '13800000003', latitude: 30.5700, longitude: 103.9300, status: 'IDLE' }
  ];
}

/** 收货点：离 1 号最近 */
const DEST = { lat: 30.6010, lng: 103.9810 };

function newOrder(id, riderId = null, status = 'CREATED') {
  return { id, orderNo: `T${id}`, riderId, riderName: null, status };
}

console.log('骑手运力占用单测（web-preview 镜像）');

ok('就近占用：取离收货地址最近且无在途单的骑手，并置为已派单', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [];
  const order = newOrder(1);
  const picked = RC.attach(order, DEST.lat, DEST.lng);
  assert.equal(picked.id, 1, '应命中最近的 1 号');
  assert.equal(order.riderId, 1);
  assert.equal(order.riderName, '骑手甲');
  db.state.orders.push(order);
  assert.equal(picked.status, 'DISPATCHED');
  assert.equal(RC.activeOrders(1), 1);
});

ok('满载：全部运力在途时不再占用，订单不挂骑手但照常创建', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [newOrder(1, 1), newOrder(2, 2), newOrder(3, 3)];
  const order = newOrder(4);
  assert.equal(RC.attach(order, DEST.lat, DEST.lng), null);
  assert.equal(order.riderId, null, '满载不得把订单挂到已满骑手');
});

ok('释放：订单转完成后运力回空闲，可再次被派单', () => {
  db.state.riders = fixtureRiders();
  const o1 = newOrder(1, 1, 'PAID');
  db.state.orders = [o1];
  db.state.riders[0].status = 'DISPATCHED';
  assert.equal(RC.activeOrders(1), 1);
  o1.status = 'COMPLETED';
  RC.release(1);
  assert.equal(db.state.riders[0].status, 'IDLE');
  const order = newOrder(2);
  db.state.orders.push(order);
  assert.equal(RC.attach(order, DEST.lat, DEST.lng).id, 1, '释放后 1 号仍可就近接单');
});

ok('取消/全额退款同样释放（CREATED→CANCELLED 不再占用）', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [newOrder(1, 2, 'CANCELLED')];
  db.state.riders[1].status = 'DISPATCHED';
  RC.release(2);
  assert.equal(db.state.riders[1].status, 'IDLE');
});

ok('状态位双向纠偏：假忙回空闲、假闲按在途单置已派单', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [newOrder(1, 3, 'PAID')];
  db.state.riders[0].status = 'DISPATCHED'; // 假忙（无在途单）
  db.state.riders[2].status = 'IDLE';       // 假闲（有在途单）
  RC.syncFlags();
  assert.equal(db.state.riders[0].status, 'IDLE');
  assert.equal(db.state.riders[2].status, 'DISPATCHED');
  assert.equal(RC.activeOrders(3), 1);
});

ok('发货补挂：已有骑手的订单沿用原骑手，不再占用第二名', () => {
  db.state.riders = fixtureRiders();
  const o = newOrder(1, 3, 'PAID');
  db.state.orders = [o];
  const before = db.state.riders.filter((r) => r.status === 'DISPATCHED').length;
  const same = RC.attach(o, DEST.lat, DEST.lng);
  assert.equal(same.id, 3, '沿用原骑手');
  assert.equal(o.riderId, 3);
  assert.equal(db.state.riders.filter((r) => r.status === 'DISPATCHED').length, Math.max(before, 1));
});

ok('在途口径：CREATED/PAID/SHIPPED/DELIVERED 占用，COMPLETED/CANCELLED 不占用', () => {
  ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED'].forEach((s) => assert.equal(RC.isOccupying(s), true, s));
  ['COMPLETED', 'CANCELLED', 'REFUNDED', null].forEach((s) => assert.equal(RC.isOccupying(s), false, String(s)));
});

ok('坐标缺失的骑手不参与派单（无法计算距离）', () => {
  db.state.riders = [{ id: 9, name: '无坐标', phone: '13900000000', latitude: null, longitude: null, status: 'IDLE' }];
  db.state.orders = [];
  assert.equal(RC.attach(newOrder(1), DEST.lat, DEST.lng), null);
});

ok('运力视图字段与后端 RiderCapacityVO 对齐', () => {
  db.state.riders = fixtureRiders();
  db.state.orders = [newOrder(1, 1, 'SHIPPED'), newOrder(2, 1, 'DELIVERED'), newOrder(3, null, 'PAID')];
  const v = RC.overview();
  ['total', 'idle', 'busy', 'inFlightOrders', 'note', 'riders'].forEach((k) => assert.ok(k in v, k));
  assert.equal(v.total, 3);
  assert.equal(v.inFlightOrders, 2, '只统计挂了骑手的在途单');
  assert.equal(v.riders.length, 3);
  ['id', 'name', 'phone', 'status', 'activeOrders', 'latitude', 'longitude', 'latestOrderNo']
    .forEach((k) => assert.ok(k in v.riders[0], k));
  assert.equal(v.riders[0].activeOrders, 2);
  assert.equal(v.riders[0].latestOrderNo, 'T2', '最近一单取 id 最大');
  assert.equal(v.riders[1].activeOrders, 0);
  assert.equal(v.idle, 2);
  assert.equal(v.busy, 1);
});

console.log(process.exitCode ? `\n存在失败用例（通过 ${passed}）` : `\n全部通过（${passed} 例）`);
