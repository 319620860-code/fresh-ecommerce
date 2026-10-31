'use strict';
/**
 * 后加功能的演示数据补齐（单一实现，两处调用）：
 *   · `data/seed.js` 末尾调用 → 新实例首次播种就有；
 *   · `lib/store.js` 载入老状态后调用 → 已落盘的 state.json 不重灌也能补上这几行。
 * 之所以不放 seed.js 里手写两遍：2026-10-28 那次发布链漏同步 `data/seed.js`，
 * 两处口径一分叉就没人发现；体检脚本（tests/seed_coverage_mirror.cjs）离线只跑 buildSeed，
 * 只写在 store.js 里的行它看不见，等于给新功能留了个假绿。
 */
const U = require('./util');

const GREEN_ORDER_NO = 'FDEMO0008GREEN';
const GREEN_QTY = 2;
const CO2_PER_KG = 2.5;
const POINTS_PER_ITEM = 5;
const INVITE_REWARD = 50;

const r2 = (x) => Math.round(x * 100) / 100;
const r3 = (x) => Math.round(x * 1000) / 1000;

/**
 * 惜食盲盒（演示两个盒：临期蔬菜蛋品盒 / 鲜果盒）。盒按 title 判存、明细按 (boxId, productId) 判存，
 * 与 Java DemoDataInitializer#initBlindBoxes 同口径：盒价必须严格低于内含原价合计（省不出钱就不叫惜食），
 * 在售盒必须有内容（否则买家看得见、点进去买不了）。
 * 商品在本侧按 id 引用（镜像商品表是固定种子，id 不漂移）；Java 侧按名字取，因为那边目录重灌会换 id。
 */
function ensureBlindBoxes(state, nextId) {
  if (!Array.isArray(state.blindBoxes) || !Array.isArray(state.blindBoxItems)) return 0;
  const shop = state.merchants.find((m) => (m.shopName || '').includes('优选')) || state.merchants[0];
  if (!shop) return 0;
  let added = 0;
  const mk = (title, description, pairs, price, stock) => {
    if (state.blindBoxes.some((b) => b.title === title)) return;
    const items = pairs.map(([pid, q]) => {
      const pr = state.products.find((x) => x.id === pid);
      return { productId: pid, productName: pr ? pr.name : '商品' + pid, price: pr ? pr.price : 0, quantity: q };
    }).filter((i) => i.price > 0);
    if (items.length < 2) return;
    const originalTotal = r2(items.reduce((s, i) => s + i.price * i.quantity, 0));
    if (!(price > 0) || price >= originalTotal) return;
    const first = state.products.find((x) => x.id === items[0].productId);
    const box = {
      id: nextId('blindBoxes'), merchantId: shop.id, title, description, price,
      originalTotal, stock, coverImage: first ? first.mainImage : null, status: 1,
      createdAt: U.fmt(U.daysAgo(1)), updatedAt: U.fmt(Date.now())
    };
    state.blindBoxes.push(box);
    items.forEach((i) => state.blindBoxItems.push(Object.assign({ id: nextId('blindBoxItems'), boxId: box.id }, i)));
    added += 1;
  };
  mk('临期蔬菜惜食盒', '当日分拣的临期蔬菜蛋品组合（随机 2-3 样），性价比高，卖完即止', [[12, 1], [13, 1], [7, 1]], 29.9, 10);
  mk('鲜果惜食盒', '颜值稍逊但风味不打折的临期水果组合（随机 2 样）', [[3, 1], [4, 1]], 39.9, 6);
  return added;
}

/**
 * 绿色账本：与 Java DemoDataInitializer#initGreenLedger 同一思路。
 * 两侧都只在「支付时成交价命中生效临期折扣」时当场记账（lib/green.js），所以冷启与老状态
 * 里一条都没有，个人中心「绿色账本」整页空。这里按同一口径补一笔真实成交：
 * 蓝莓按七折价买 2 件，减碳与绿积分用 green.js 的常量算（无标重 500g/件、2.5 kgCO₂e/kg、5 分/件），
 * 积分流水与账号积分同时落——只补账本行会让「惜食减碳 10 分」在积分明细里查无此事。
 * 库里没有生效折扣时不补：没有依据的减碳数字就是造数。
 */
function ensureGreenLedger(state, nextId) {
  if (!Array.isArray(state.greenLedger) || !Array.isArray(state.orders)) return 0;
  if (state.greenLedger.some((g) => g.orderNo === GREEN_ORDER_NO)) return 0;
  const buyer = state.users.find((u) => u.username === 'user');
  const prod = state.products.find((p) => p.id === 4) || state.products.find((p) => p.discountPrice > 0);
  const addr = state.addresses.find((a) => a.userId === buyer.id && a.isDefault)
    || state.addresses.find((a) => a.userId === buyer.id);
  const dealPrice = prod && prod.discountPrice ? r2(Number(prod.discountPrice)) : 0;
  if (!buyer || !prod || !addr || !(dealPrice > 0)) return 0;

  const goods = r2(dealPrice * GREEN_QTY);
  const created = Date.now() - 24 * 3600e3;
  const orderId = nextId('orders');
  state.orders.push({
    id: orderId, orderNo: GREEN_ORDER_NO, userId: buyer.id, merchantId: prod.merchantId, addressId: addr.id,
    totalAmount: goods, freightAmount: 6, payAmount: r2(goods + 6), status: 'PAID', orderType: 'NORMAL',
    expectedDeliveryTime: null, deliveryType: 'NORMAL', deliveryMode: 'STANDARD',
    expectedArrivalTime: U.fmt(created + 5 * 3600e3), deliveryDistanceKm: 3.5, etaMinutes: 40,
    riderId: null, riderName: null, receiverName: addr.receiver, receiverPhone: addr.phone,
    receiverAddress: `${addr.province}${addr.city}${addr.district}${addr.detail}`,
    remark: '临期折扣成交 · 绿色账本锚单',
    deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null, couponDiscount: 0,
    memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0,
    payTime: U.fmt(created + 10 * 60e3), shipTime: null, receiveTime: null, createdAt: U.fmt(created),
    cancelReason: null, refundStatus: 'NONE', refundNo: null, refundReason: null, refundAmount: null,
    partialRefundAmount: null, refundTime: null, refundAuditRemark: null, refundApplyTime: null,
    slaStatus: 'NORMAL', delayMinutes: 0, pickingStarted: 0, updatedAt: U.fmt(created + 10 * 60e3)
  });
  state.orderItems.push({
    id: nextId('orderItems'), orderId, productId: prod.id, productName: prod.name,
    productImage: prod.mainImage, price: dealPrice, quantity: GREEN_QTY, subtotal: goods,
    freshnessLevel: prod.freshnessLevel, createdAt: U.fmt(created)
  });
  state.payments.push({
    id: nextId('payments'), payNo: 'PDEMO0004GREEN', orderId, channel: 'ALIPAY',
    amount: r2(goods + 6), status: 'SUCCESS', mock: 1, transactionId: 'MOCKDEMO0004GREENTX',
    codeUrl: null, createdAt: U.fmt(created), paidAt: U.fmt(created + 10 * 60e3),
    refundNo: null, refundAmount: null, refundTime: null
  });
  state.traces.push({
    id: nextId('traces'), orderId, node: 'PAID', description: '订单支付成功，等待商家备货',
    location: '成都仓', coldTemp: null, traceTime: U.fmt(created + 10 * 60e3)
  });
  const unitKg = prod.specWeight > 0 ? prod.specWeight / 1000 : 0.5;
  const weight = r3(unitKg * GREEN_QTY);
  const points = GREEN_QTY * POINTS_PER_ITEM;
  state.greenLedger.push({
    id: nextId('greenLedger'), userId: buyer.id, orderId, orderNo: GREEN_ORDER_NO,
    merchantId: prod.merchantId, itemsCount: GREEN_QTY, weightKg: weight, co2Kg: r3(weight * CO2_PER_KG),
    points, createdAt: U.fmt(created + 10 * 60e3)
  });
  buyer.points = (buyer.points || 0) + points;
  state.pointsLogs.push({
    id: nextId('pointsLogs'), userId: buyer.id, type: 'EARN', points,
    bizNo: 'GREEN:' + GREEN_ORDER_NO, remark: `惜食减碳奖励（${GREEN_QTY} 件临期好物）`,
    expireAt: U.fmt(U.daysAfter(365)), createdAt: U.fmt(created + 10 * 60e3)
  });
  return 1;
}

/**
 * 邀请有礼：/invite/my 数 inviteRecords，两侧都只在注册/首单时当场写，冷启与老状态 0 行
 * → 个人中心「我的邀请」永远显示 0 人 0 分。
 * rewarded=1（奖励已发）只在被邀请人确实有已支付订单时才给，否则页面那句「好友已完成首单」是假话；
 * 给了就按 lib/invite.js 口径把双向 50 分同时写进账号积分与流水。
 * 判存按被邀请人（一人只能被绑定一次），重复启动零增长。qa_/e2e_/rt 前缀是测试一次性账号，不进演示账。
 */
function ensureInviteRecords(state, nextId) {
  if (!Array.isArray(state.inviteRecords) || !Array.isArray(state.users)) return 0;
  const inviter = state.users.find((u) => u.username === 'user');
  if (!inviter) return 0;
  const code = 'FD' + String(inviter.id).toString(36).toUpperCase().padStart(4, '0');
  const candidates = state.users
    .filter((u) => u.role === 'USER' && u.id !== inviter.id && !/^(qa_|e2e_|rt)/.test(u.username || ''))
    .sort((a, b) => a.id - b.id)
    .slice(0, 2);
  let added = 0;
  for (const invitee of candidates) {
    if (state.inviteRecords.some((r) => r.inviteeId === invitee.id)) continue;
    const paid = state.orders.some((o) => o.userId === invitee.id
      && ['PAID', 'SHIPPED', 'COMPLETED'].includes(o.status));
    const at = Date.now() - (added === 0 ? 7 : 2) * 24 * 3600e3;
    state.inviteRecords.push({
      id: nextId('inviteRecords'), inviterId: inviter.id, inviteeId: invitee.id,
      code, rewarded: paid ? 1 : 0, createdAt: U.fmt(at)
    });
    if (paid) {
      for (const [uid, bizNo, remark] of [
        [inviter.id, 'INVITE:' + invitee.id, '邀请新用户奖励'],
        [invitee.id, 'INVITED:' + invitee.id, '接受邀请新人奖励']
      ]) {
        if (state.pointsLogs.some((l) => l.bizNo === bizNo)) continue;
        const u = state.users.find((x) => x.id === uid);
        if (!u) continue;
        u.points = (u.points || 0) + INVITE_REWARD;
        state.pointsLogs.push({
          id: nextId('pointsLogs'), userId: uid, type: 'EARN', points: INVITE_REWARD,
          bizNo, remark, expireAt: U.fmt(U.daysAfter(365)), createdAt: U.fmt(at)
        });
      }
    }
    added += 1;
  }
  return added;
}

/** 一次性补齐这几张后加表的演示行，返回各表新增行数供调用方打印 */
function apply(state, nextId) {
  const boxes = ensureBlindBoxes(state, nextId);
  const green = ensureGreenLedger(state, nextId);
  const invite = ensureInviteRecords(state, nextId);
  return { boxes, green, invite };
}

module.exports = { apply, ensureBlindBoxes, ensureGreenLedger, ensureInviteRecords, GREEN_ORDER_NO };
