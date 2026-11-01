'use strict';
/**
 * 绿色账本（镜像，与 Java GreenService 对齐）：
 * 临期成交口径 = 支付时订单行成交价命中商品「生效临期折扣价」（误差 ≤0.01）；
 * 减碳按 2.5 kgCO₂e/kg 估算，绿积分 5 分/件，订单号幂等。
 */
const db = require('./store');
const D = require('./domain');
const U = require('./util');

const CO2_PER_KG = 2.5;
const POINTS_PER_ITEM = 5;

function round3(v) {
  return Math.round(v * 1000) / 1000;
}

/** 支付成功时调用（调用方负责 db.save()）；异常静默不影响支付 */
function awardForOrder(order) {
  try {
    if (!Array.isArray(db.state.greenLedger)) return;
    if (db.state.greenLedger.some((g) => g.orderNo === order.orderNo)) return;
    const items = db.state.orderItems.filter((i) => i.orderId === order.id);
    const buyer = db.state.users.find((x) => x.id === order.userId);
    const memberRate = buyer ? Number(D.memberLevel(buyer).discountRate || 1) : 1;
    let count = 0;
    let weight = 0;
    for (const it of items) {
      const p = D.P(it.productId);
      if (!p) continue;
      // 「生效价低于原价」才算临期好物成交：effPrice 已按 动态折扣 > 临期折扣 > 售价 取值，
      // 两种折扣各自的时间窗判定也在里面。以前只认 dynamicPrice（商家采纳智能定价后才写入），
      // 种子/到期扫描挂的 discountPrice 成交一律不计——与 Java 按生效中 discount_reminder
      // 判定的口径不一致（Java 会计），镜像因此少记一批真实减碳。
      const eff = Number(D.effPrice(p));
      const base = Number(p.price);
      if (!(eff > 0 && base > 0 && eff < base - 0.005)) continue;
      // 成交价可能再叠加会员折：命中「折扣价」或「折扣价×会员折」都算临期成交
      const withMember = Math.round(eff * memberRate * 100) / 100;
      const hit = Math.abs(Number(it.price) - eff) <= 0.02
        || Math.abs(Number(it.price) - withMember) <= 0.02;
      if (!hit) continue;
      const qty = it.quantity || 0;
      count += qty;
      const unitKg = p.specWeight > 0 ? p.specWeight / 1000 : 0.5;
      weight += unitKg * qty;
    }
    if (count <= 0) return;
    const co2 = round3(weight * CO2_PER_KG);
    const points = count * POINTS_PER_ITEM;
    const now = U.fmt(Date.now());
    db.state.greenLedger.push({
      id: db.nextId('greenLedger'), userId: order.userId, orderId: order.id,
      orderNo: order.orderNo, merchantId: order.merchantId,
      itemsCount: count, weightKg: round3(weight), co2Kg: co2, points, createdAt: now
    });
    const u = db.state.users.find((x) => x.id === order.userId);
    if (u) {
      u.points = (u.points || 0) + points;
      db.state.pointsLogs.push({
        id: db.nextId('pointsLogs'), userId: u.id, type: 'EARN', points,
        bizNo: 'GREEN:' + order.orderNo, remark: `惜食减碳奖励（${count} 件临期好物）`,
        expireAt: U.fmt(U.daysAfter(365)), createdAt: now
      });
    }
  } catch (e) {
    // 绿色记账失败不阻断支付，但要留痕：静默吞错会让「绿色积分不见了」无从排查
    console.warn('[green] 记账失败:', e.message);
  }
}

/** 整单退款/取消：回收绿积分与减碳记录（幂等：记录删除 + REVOKE 流水去重） */
function revokeForOrder(order) {
  try {
    if (!Array.isArray(db.state.greenLedger)) return;
    const gi = db.state.greenLedger.findIndex((g) => g.orderNo === order.orderNo);
    if (gi < 0) return;
    const g = db.state.greenLedger[gi];
    const revokeBiz = 'GREEN_REVOKE:' + order.orderNo;
    if (!db.state.pointsLogs.some((l) => l.bizNo === revokeBiz)) {
      const u = db.state.users.find((x) => x.id === order.userId);
      const deduct = Math.min(Number(u && u.points) || 0, Number(g.points) || 0);
      if (u) u.points = (Number(u.points) || 0) - deduct;
      db.state.pointsLogs.push({
        id: db.nextId('pointsLogs'), userId: order.userId, type: 'REVOKE', points: -deduct,
        bizNo: revokeBiz, remark: '全额退款回收绿积分（减碳记录作废）',
        expireAt: null, createdAt: U.fmt(Date.now())
      });
    }
    db.state.greenLedger.splice(gi, 1);
  } catch (e) {
    // 回收失败不阻断退款主链路，但要留痕
    console.warn('[green] 回收失败:', e.message);
  }
}

/** 汇总 + 最近记录（与 Java summary 对齐） */
function summary(userId) {
  const rows = db.state.greenLedger.filter((g) => g.userId === userId).sort((a, b) => b.id - a.id);
  let items = 0;
  let points = 0;
  let weight = 0;
  let co2 = 0;
  const records = [];
  for (const g of rows) {
    items += g.itemsCount || 0;
    points += g.points || 0;
    weight += Number(g.weightKg || 0);
    co2 += Number(g.co2Kg || 0);
    if (records.length < 20) {
      records.push({
        orderNo: g.orderNo, itemsCount: g.itemsCount, weightKg: g.weightKg,
        co2Kg: g.co2Kg, points: g.points, createdAt: g.createdAt
      });
    }
  }
  return {
    totals: { orders: rows.length, itemsCount: items, weightKg: round3(weight), co2Kg: round3(co2), points },
    records,
    caliber: '临期成交 = 支付时成交价命中生效临期折扣；减碳按 2.5 kgCO₂e/kg 估算，绿积分 5 分/件（演示口径）'
  };
}

module.exports = { awardForOrder, summary, revokeForOrder };
