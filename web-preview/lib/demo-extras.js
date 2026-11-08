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
const DROPSHIP_ORDER_NO = 'FDEMO0009DROP';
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
    id: nextId('traces'), orderId, node: '已支付', description: '订单支付成功，等待商家备货',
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

/**
 * 损耗治理闭环的演示前置（本轮新加的三张「反哺」屏在冷启状态下全是空的，体检看不见）：
 *
 *   · 损耗结构表（routes/merchant.js → /api/merchant/loss/structure）：种子只有 1 条 DAMAGE
 *     流水且不带原因码，五种原因一个都没有 → 商家侧「损耗结构」卡与「改哪一环」结论无从展示。
 *     这里按 lib/domain.js 的 LOSS_REASONS 五类各补一条流水（原因码 + 与既有一致的
 *     beforeStock/afterStock 落点：末值 = 商品当前库存），保留那条无码老行，让 UNRECORDED
 *     档也在图上可见。
 *   · 供应商履约评分（lib/supplier-score.js）：种子里 returnedQty/writtenOffQty 全 0，
 *     scorecard 人人 100 分 A 级 → 「差供应商降权」这条闭环没有可演示的证据。
 *     给采购量最大的那家常备单补 20% 退货量（> WATCH_RATE 10% 的观察线，评级落到 B 且标记需关注）。
 *     货损率不补：报废一旦处理掉，两侧口径都是「当前过期未售存量」的快照值，
 *     演示数据今天补、半小时后就被到期报废任务清零，反而变成穿帮。
 *
 * 全部按固定 bizNo / 判存条件幂等，重复启动零增长。
 */
const LOSS_FIXTURES = [
  { key: 'DEMOLOSS-F1', productId: 3, bizType: 'EXPIRE', qty: 4, daysAgo: 1, code: 'SLOW_SHELF', note: '陈列末位、到点没折扣出去' },
  { key: 'DEMOLOSS-F2', productId: 14, bizType: 'EXPIRE', qty: 2, daysAgo: 2, code: 'STORAGE', note: '冷柜后段温度偏高，叶菜与奶品先受影响' },
  { key: 'DEMOLOSS-F3', productId: 13, bizType: 'DAMAGE', qty: 5, daysAgo: 4, code: 'INCOMING_QUALITY', note: '到货即有压伤，需向供应商退货并计入评分' },
  { key: 'DEMOLOSS-F4', productId: 7, bizType: 'DAMAGE', qty: 3, daysAgo: 6, code: 'CUSTOMER', note: '拣货与包装防护不足造成的破损' },
  { key: 'DEMOLOSS-F5', productId: 4, bizType: 'EXPIRE', qty: 2, daysAgo: 18, code: 'OVER_ORDER', note: '补货量高于动销，整盒压到期' }
];

function ensureLossAndSupplierFixtures(state, nextId) {
  if (!Array.isArray(state.stockLogs) || !Array.isArray(state.products)) return { lossRows: 0, supplierReturns: 0 };
  const shop = state.merchants.find((m) => (m.shopName || '').includes('优选')) || state.merchants[0];
  if (!shop) return { lossRows: 0, supplierReturns: 0 };
  const LR = require('./loss-reasons');
  let lossRows = 0;
  for (const f of LOSS_FIXTURES) {
    if (state.stockLogs.some((l) => l.bizNo === f.key)) continue;
    const p = state.products.find((x) => x.id === f.productId && x.merchantId === shop.id && x.status === 1);
    if (!p) continue;
    const label = LR.labelOf(f.code) || f.code;
    const at = Date.now() - f.daysAgo * 86400e3;
    state.stockLogs.push({
      id: nextId('stockLogs'), merchantId: shop.id, productId: p.id, changeQty: -f.qty,
      beforeStock: (p.stock || 0) + f.qty, afterStock: p.stock || 0,
      bizType: f.bizType, bizNo: f.key, remark: `${label}：${f.note}`,
      reasonCode: f.code, operatorId: null, createdAt: U.fmt(at)
    });
    lossRows += 1;
  }
  // 退货量补给「采购量最大」的供应商：评分卡按采购总量聚合，补给小单量供应商会被单行噪声淹没
  let supplierReturns = 0;
  if (Array.isArray(state.purchases) && Array.isArray(state.suppliers)) {
    const stocked = state.purchases.filter((x) => x.merchantId === shop.id && x.status === 'STOCKED' && x.supplierId);
    const bySupplier = new Map();
    for (const x of stocked) {
      const r = bySupplier.get(x.supplierId) || { qty: 0, rows: [], already: 0 };
      r.qty += U0(x.quantity);
      r.already += U0(x.returnedQty);
      r.rows.push(x);
      bySupplier.set(x.supplierId, r);
    }
    const top = [...bySupplier.entries()].filter(([, r]) => r.already === 0 && r.rows.length >= 2)
      .sort((a, b) => b[1].qty - a[1].qty)[0];
    if (top) {
      const rows = top[1].rows.slice().sort((a, b) => U0(b.quantity) - U0(a.quantity)).slice(0, 2);
      const target = Math.round(top[1].qty * 0.2);
      let left = target;
      for (const x of rows) {
        const take = Math.min(left, Math.max(1, Math.floor(U0(x.quantity) * 0.35)));
        x.returnedQty = take;
        left -= take;
        supplierReturns += 1;
      }
      if (supplierReturns) {
        const s = state.suppliers.find((y) => y.id === top[0]);
        console.log(`[demo-extras] 已为供应商「${(s || {}).name || top[0]}」补 ${target - left} 件历史退货量（履约评分演示前置）`);
      }
    }
  }
  return { lossRows, supplierReturns };
}

function U0(v) {
  const n = Number(v);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0;
}

/**
 * 订单级冷链温度轨迹（与 Java DemoDataInitializer#initOrderTemperatureTraces 同口径）。
 * temperatureRecords 里的历史采样都没绑订单，演示在途单与已签收单没有订单级温度点，
 * 订单详情「冷链温控追溯」与商家冷链监控的在途曲线因此是空的。
 * 温度一律落在 0-4℃ 合规区间——造超温会同时触发 SLA 告警与冷链拦截口径，两个页面立刻互相矛盾。
 * 判存：该单已有订单级温度记录就整单跳过；常温单没有温控可追溯，不硬造。
 */
function ensureOrderTemperatureTraces(state, nextId) {
  if (!Array.isArray(state.temperatureRecords) || !Array.isArray(state.orders)) return 0
  let added = 0
  const ts = (x) => new Date(String(x).replace(' ', 'T') + '+08:00').getTime()
  // 演示锚单点位密一些（在途单要看曲线），历史样本单只补够「点进去有数据」的密度
  const planOf = (orderNo) => (orderNo === 'FDEMO0001SHIP' ? [6, 20]
    : orderNo === 'FDEMO0007REVK' ? [4, 30] : [4, 45])
  const colds = state.orders.filter((o) => o.deliveryType === 'COLD_CHAIN'
    && ['SHIPPED', 'COMPLETED'].includes(o.status))
  for (const order of colds) {
    if (state.temperatureRecords.some((r) => r.orderId === order.id)) continue
    const items = state.orderItems.filter((i) => i.orderId === order.id)
    const pool = items.map((i) => state.products.find((p) => p.id === i.productId)).filter(Boolean)
    // 温控点挂在车上：优先取冷链必需品，退而取该单第一件商品——冷链单装的全是常温品时
    // 「点进去没有温控记录」比「常温品走冷链车」穿帮得多（Java 侧 traceProductOf 同口径）
    const cold = pool.find((p) => Number(p.coldChainRequired) === 1) || pool[0]
    if (!cold) continue
    const [points, step] = planOf(order.orderNo)
    const end = order.receiveTime ? ts(order.receiveTime) : Date.now()
    for (let i = points; i >= 1; i -= 1) {
      const at = U.fmt(end - step * 60e3 * i)
      state.temperatureRecords.push({
        id: nextId('temperatureRecords'), productId: cold.id, merchantId: order.merchantId,
        orderId: order.id, waybillNo: order.waybillNo || null, zone: 'COLD',
        temp: Math.round((3 + 0.4 * (i % 3)) * 10) / 10, source: 'IOT', status: 'OK',
        recordedAt: at, createdAt: at
      })
      added += 1
    }
  }
  return added
}

/**
 * 卡密核销演示（与 Java 侧同口径）：卡密表里所有码都是 UNUSED，「我的卡密 / 兑换记录」页空着。
 * 给演示账号核销一个 VIP30 码，并按 lib/cardkey.js 的同一口径开通付费会员 30 天
 * （paidLevelId + memberExpireAt 顺延），不额外发积分或券——多发一份会让积分明细与券包对不上账。
 * 判存：演示账号已有任何核销记录就跳过。
 */
function ensureCardKeyRedeem(state, nextId) {
  if (!Array.isArray(state.cardKeys) || !Array.isArray(state.cardKeyBatches)) return 0
  const demo = state.users.find((u) => u.username === 'user')
  if (!demo) return 0
  if (state.cardKeys.some((k) => k.userId === demo.id)) return 0
  // 积分卡而不是会员卡：演示账号是银卡 95 折，VIP 码会把它升成金卡 9 折，
  // 全站价格一起变，把「银卡 95 折」的既有回归断言打穿（与 Java 侧同一理由）
  const batch = state.cardKeyBatches.find((b) => b.batchNo === 'CARD-DEMO-PTS500' && b.status === 1)
  if (!batch) return 0
  const now = Date.now()
  const key = state.cardKeys.find((k) => k.batchId === batch.id && k.status === 'UNUSED'
    && (!k.expireAt || new Date(String(k.expireAt).replace(' ', 'T') + '+08:00').getTime() > now))
  if (!key) return 0
  key.status = 'USED'
  key.userId = demo.id
  key.redeemedAt = U.fmt(now - 2 * 86400e3)
  key.redeemIp = '127.0.0.1'
  // 到账口径抄 lib/cardkey.js 的 POINTS 分支：bizNo=CARDKEY:<码>，账号积分与流水一起落
  const points = Number(batch.points || 0)
  demo.points = (demo.points || 0) + points
  state.pointsLogs.push({
    id: nextId('pointsLogs'), userId: demo.id, type: 'EARN', points,
    bizNo: 'CARDKEY:' + key.code, remark: '卡密兑换到账',
    expireAt: U.fmt(U.daysAfter(365)), createdAt: U.fmt(now)
  })
  return 1
}

/**
 * 一件代发演示单（与 Java 侧同口径）：orders 里 fulfillmentMode 只有 STANDARD，供应商直发页因此空着。
 * 补一笔只由供应商发货的已支付单 + 对应直发采购单；商家端靠「采购单备注里带订单号」把两者关联，
 * 所以备注必须写单号。供应商沿用已有采购单，避免凭空造一个不存在的供应商。
 */
function ensureDropshipOrder(state, nextId) {
  if (!Array.isArray(state.orders)) return 0
  if (state.orders.some((o) => o.orderNo === DROPSHIP_ORDER_NO)) return 0
  const demo = state.users.find((u) => u.username === 'user')
  const addr = state.addresses.find((a) => a.userId === demo?.id && a.isDefault)
    || state.addresses.find((a) => a.userId === demo?.id)
  const prod = state.products.find((p) => p.status === 1 && (p.name || '').includes('羔羊腿'))
  const donor = state.purchases.find((po) => po.supplierId && !/E2E/.test(po.supplier || ''))
  if (!demo || !addr || !prod || !donor) return 0

  const paidAt = Date.now() - 6 * 3600e3
  const orderId = nextId('orders')
  state.orders.push({
    id: orderId, orderNo: DROPSHIP_ORDER_NO, userId: demo.id, merchantId: prod.merchantId, addressId: addr.id,
    totalAmount: prod.price, freightAmount: 0, payAmount: prod.price, status: 'PAID', orderType: 'NORMAL',
    expectedDeliveryTime: null, deliveryType: 'NORMAL', deliveryMode: 'STANDARD', fulfillmentMode: 'DROPSHIP',
    expectedArrivalTime: U.fmt(paidAt + 5 * 3600e3), deliveryDistanceKm: null, etaMinutes: null,
    riderId: null, riderName: null, receiverName: addr.receiver, receiverPhone: addr.phone,
    receiverAddress: `${addr.province}${addr.city}${addr.district}${addr.detail}`,
    remark: '供应商直发 · 产地一件代发',
    deliveryDate: null, deliverySlot: null, couponId: null, couponIds: null, couponDiscount: 0,
    memberDiscount: 0, pointsDiscount: 0, discountAmount: 0, pointsUsed: 0,
    payTime: U.fmt(paidAt), shipTime: null, receiveTime: null, createdAt: U.fmt(paidAt),
    cancelReason: null, refundStatus: 'NONE', refundNo: null, refundReason: null, refundAmount: null,
    partialRefundAmount: null, refundTime: null, refundAuditRemark: null, refundApplyTime: null,
    slaStatus: 'NORMAL', delayMinutes: 0, pickingStarted: 0, updatedAt: U.fmt(paidAt)
  })
  state.orderItems.push({
    id: nextId('orderItems'), orderId, productId: prod.id, productName: prod.name,
    productImage: prod.mainImage, price: prod.price, quantity: 1, subtotal: prod.price,
    freshnessLevel: prod.freshnessLevel, createdAt: U.fmt(paidAt)
  })
  state.payments.push({
    id: nextId('payments'), payNo: 'PDEMO0005DROP', orderId, channel: 'ALIPAY',
    amount: prod.price, status: 'SUCCESS', mock: 1, transactionId: 'MOCKDEMO0005DROPTX',
    codeUrl: null, createdAt: U.fmt(paidAt), paidAt: U.fmt(paidAt),
    refundNo: null, refundAmount: null, refundTime: null
  })
  state.traces.push({
    id: nextId('traces'), orderId, node: 'PAID', description: '订单支付成功，已下发供应商直发',
    location: '产地仓', coldTemp: null, traceTime: U.fmt(paidAt)
  })
  state.purchases.push({
    id: nextId('purchases'), purchaseNo: 'CGDROPSHIP0001', merchantId: prod.merchantId, productId: prod.id,
    quantity: 1, supplierId: donor.supplierId, supplier: donor.supplier,
    unitPrice: prod.costPrice || prod.price, status: 'PENDING',
    batchNo: null, producedAt: null, expiresAt: null,
    remark: '供应商直发 · 订单 ' + DROPSHIP_ORDER_NO, createdAt: U.fmt(paidAt), stockedAt: null
  })
  return 1
}

/**
 * 卡密演示批次（从 store.js 的载入补丁搬来，与 Java DemoDataInitializer#initCardKeys 同口径）：
 * 按 batchNo 判存补批次与码，不重建整表、不清已核销记录。码随机生成，
 * 答辩时从后台卡密页复制一个未兑换码现场核销。
 * 搬到这里是为了让 `data/seed.js` 播种与老状态升级共用一份实现——
 * 只写在 store.js 里时，离线只跑 buildSeed 的体检看不见卡密，也就永远发现不了后面那条核销记录是空的。
 * 返回 { batches, repaired }：batches=本次补的批次数，repaired=是否修正了 VIP 批次的会员档位。
 */
function ensureCardKeys(state, nextId) {
  if (!Array.isArray(state.cardKeyBatches) || !Array.isArray(state.cardKeys)) return { batches: 0, repaired: false };
  const specs = [
    { batchNo: 'CARD-DEMO-VIP30', name: '金卡会员 30 天激活码', benefitType: 'MEMBER', codePrefix: 'VIP', quantity: 20, days: 30 },
    { batchNo: 'CARD-DEMO-PTS500', name: '500 积分补给卡密', benefitType: 'POINTS', codePrefix: 'PTS', quantity: 10, points: 500 },
    { batchNo: 'CARD-DEMO-CPN10', name: '会员专享券激活码', benefitType: 'COUPON', codePrefix: 'CPN', quantity: 10 }
  ];
  let batches = 0;
  for (const spec of specs) {
    if (state.cardKeyBatches.some((b) => b.batchNo === spec.batchNo)) continue;
    let memberLevelId = null;
    let couponTemplateId = null;
    if (spec.benefitType === 'MEMBER') {
      // 镜像 memberLevels 只有 id/name（无 level 列），按 id=3 取金卡，退化按名称、再退化取最高一档
      const gold = state.memberLevels.find((l) => l.id === 3)
        || state.memberLevels.find((l) => String(l.name || '').includes('金卡'))
        || state.memberLevels[state.memberLevels.length - 1];
      if (!gold) continue;
      memberLevelId = gold.id;
    } else if (spec.benefitType === 'COUPON') {
      const tpl = state.couponTemplates.find((t) => t.status === 1);
      if (!tpl) continue;
      couponTemplateId = tpl.id;
    }
    const endAt = U.fmt(U.daysAfter(90));
    const batch = {
      id: nextId('cardKeyBatches'), batchNo: spec.batchNo, name: spec.name,
      benefitType: spec.benefitType, memberLevelId,
      durationDays: spec.days || null, points: spec.points || null, couponTemplateId,
      codePrefix: spec.codePrefix, quantity: spec.quantity,
      startAt: U.fmt(U.daysAgo(1)), endAt, remark: '演示批次（启动自愈补种）',
      status: 1, createdBy: null, createdAt: U.fmt(Date.now())
    };
    state.cardKeyBatches.push(batch);
    for (let i = 0; i < spec.quantity; i += 1) {
      state.cardKeys.push({
        id: nextId('cardKeys'), code: U.cardCode(spec.codePrefix), batchId: batch.id,
        status: 'UNUSED', userId: null, redeemedAt: null, redeemIp: null,
        expireAt: endAt, createdAt: U.fmt(Date.now())
      });
    }
    batches += 1;
  }
  // 历史修复：早期版本按镜像里不存在的 level 字段选档，把 VIP 批次错绑到普通会员，按 id 纠一次
  let repaired = false;
  const vip = state.cardKeyBatches.find((b) => b.batchNo === 'CARD-DEMO-VIP30');
  const goldLevel = state.memberLevels.find((l) => l.id === 3)
    || state.memberLevels.find((l) => String(l.name || '').includes('金卡'));
  if (vip && goldLevel && vip.memberLevelId !== goldLevel.id) {
    vip.memberLevelId = goldLevel.id;
    repaired = true;
  }
  return { batches, repaired };
}

/** 一次性补齐这几张后加表的演示行，返回各表新增行数供调用方打印 */
/**
 * 秒杀 / 预售场次时间窗自愈（与后端 DemoDataInitializer#refreshExpiredDemoActivities 同口径）。
 * 演示站把 state 落盘后，种子里「按启动时刻算」的窗口就冻结在上一次重灌种子那天：
 * 白天打开时三场整点场永远已结束、凌晨打开时早市又还没开始，秒杀页整块空转。
 * 只重钉已结束的场次；昨晚 22 点两场（菠菜 / 羔羊腿）故意不动——那是「已结束」态的演示样本。
 * 判存按 title 关键字（镜像商品 id 固定，但活动 title 是唯一不被重灌挪动的业务键）。
 */
const SECKILL_WINDOWS = [
  ['草莓', 'hour'], ['蓝莓', 'hour'], ['白虾', 'hour'],
  ['大闸蟹', 'soon'], ['鲜牛奶', 'soon'], ['土鸡蛋', 'soon'],
  ['苹果', 'early'], ['香梨', 'early'], ['虾饺', 'early'],
  // 节气专场三场（进行中）：按各自唯一令牌续窗，不会误伤同名商品的普通场次
  ['秋果', 'hour'], ['冬储', 'hour'], ['温补', 'hour']
];

/**
 * 节气秒杀专场的演示场次（三场，均带 source='solar-term'）。
 *
 * 与 Java 侧 DemoDataInitializer.initSeckillActivities 末尾三行同标题、同窗口、同来源标记：
 * 消费者端「节气秒杀专场」页与卡片角标都只认 `source` 字段（标题商家可改，据此判类会漂移），
 * 所以这几行必须是「采纳后落库的形态」，而不是靠标题里出现「节气」二字。
 * 行按标题判存，老 state.json 不重灌也能补上；窗口由 rearmActivities 统一钉回当整点场。
 */
const SOLAR_SECKILL_DEFS = [
  ['节气专场 · 秋果红富士苹果礼盒', 1, 29.90, 60],
  ['节气专场 · 冬储厄瓜多尔白虾40/50', 9, 89.00, 40],
  ['节气专场 · 温补草原羔羊腿2kg', 6, 89.00, 30]
];

function ensureSolarSeckills(state, nextId) {
  if (!Array.isArray(state.seckills)) return 0;
  const now = Date.now();
  const shifted = U.shift8(now);
  const hourFloor = now - (shifted.getUTCMinutes() * 60 + shifted.getUTCSeconds()) * 1000;
  // 窗口与 data/seed.js 里「今天整点场」（草莓/蓝莓/白虾）逐字相同：促销页按「开抢小时」切场次，
  // 差 30 分钟就自成一组，默认页签里看不到节气角标（2026-11-02 实测踩过：卡片 3 张、角标 0 个）。
  const skStart = hourFloor - 30 * 60e3;
  const skEnd = hourFloor + 90 * 60e3;
  let added = 0;
  for (const [title, productId, price, stock] of SOLAR_SECKILL_DEFS) {
    if (state.seckills.some((x) => x.title === title)) continue;
    const p = (state.products || []).find((x) => x.id === productId);
    if (!p) continue;
    state.seckills.push({
      id: nextId('seckills'), title, productId,
      seckillPrice: price, seckillStock: stock, soldCount: 0,
      limitPerUser: 1,
      startTime: U.fmt(skStart), endTime: U.fmt(skEnd),
      status: 1, source: 'solar-term', createdAt: U.daysAgo(1)
    });
    added += 1;
  }
  return added;
}

function rearmActivities(state) {
  const now = Date.now();
  const shifted = U.shift8(now);
  const hourFloor = now - (shifted.getUTCMinutes() * 60 + shifted.getUTCSeconds()) * 1000;
  const dayStart1 = U.startOfDayOffset(U.daysAfter(1));
  const dayStart2 = U.startOfDayOffset(U.daysAfter(2));
  const HOUR = 3600e3;
  const DAY = 24 * HOUR;
  const win = {
    hour: [hourFloor, hourFloor + 2 * HOUR],
    soon: [hourFloor + 2 * HOUR, hourFloor + 6 * HOUR],
    early: [dayStart1 + 10 * HOUR, dayStart1 + 14 * HOUR]
  };
  // 预售窗口与 Java 逐条对齐：预订中两场窗口必须包住当前时刻
  const presaleWin = {
    榴莲: [now - 2 * HOUR, now + 3 * DAY, now + 3 * DAY],
    西红柿: [now - 2 * HOUR, now + 3 * DAY, now + 3 * DAY],
    羔羊腿: [dayStart1 + 14 * HOUR, dayStart1 + 14 * HOUR + 5 * DAY, dayStart1 + 14 * HOUR + 6 * DAY],
    清远鸡: [dayStart2 + 10 * HOUR, dayStart2 + 10 * HOUR + 5 * DAY, dayStart2 + 10 * HOUR + 6 * DAY]
  };
  const endedBeforeNow = (t) => t && new Date(String(t).replace(' ', 'T') + '+08:00').getTime() < now;
  let rearmed = 0;

  for (const [keyword, bucket] of SECKILL_WINDOWS) {
    const a = (state.seckills || []).find((x) => (x.title || '').includes(keyword));
    if (!a || !endedBeforeNow(a.endTime)) continue;
    a.startTime = U.fmt(win[bucket][0]);
    a.endTime = U.fmt(win[bucket][1]);
    a.status = 1;
    rearmed += 1;
  }
  for (const [keyword, range] of Object.entries(presaleWin)) {
    const a = (state.presales || []).find((x) => (x.title || '').includes(keyword));
    if (!a || !endedBeforeNow(a.endTime)) continue;
    a.startTime = U.fmt(range[0]);
    a.endTime = U.fmt(range[1]);
    a.deliveryTime = U.fmt(range[2]);
    a.status = 1;
    rearmed += 1;
  }

  // 临期折扣：镜像把它建模在商品行上（discountPrice/discountRate/discountExpireAt），
  // 到期就续一天窗口，与 Java 段「蓝莓七折过期续期」同口径
  for (const p of state.products || []) {
    if (!endedBeforeNow(p.discountExpireAt)) continue;
    p.discountExpireAt = U.fmt(now + 2 * DAY);
    rearmed += 1;
  }
  return rearmed;
}

/**
 * 冷启动扶持演示店（与 Java DemoDataInitializer#initNewbieStore 同口径）：
 * shop2「冷鲜世家」在种子中入驻仅 2 天且无商品——新店加权/角标链路缺商品就断在半路。
 * 这里补 2 个新店商品（按名称判存，幂等），并把入驻时间刷回「2 天前」、店铺审核置 APPROVED，
 * 保证新店扶持在任意库龄的演示状态里始终可见（老 state.json 不重灌也能补上，不升 SEED_VERSION）。
 */
function ensureNewbieStore(state, nextId) {
  if (!Array.isArray(state.products) || !Array.isArray(state.merchants)) return 0;
  const shop2User = (state.users || []).find((u) => u.username === 'shop2');
  const store = state.merchants.find((m) => shop2User ? m.userId === shop2User.id
    : (m.shopName || '').includes('冷鲜世家'));
  if (!store) return 0;
  let added = 0;
  // 店铺可用性自愈：演示新店必须审核通过，否则 C 端导流页是「待审核」穿帮
  if (store.auditStatus !== 'APPROVED') { store.auditStatus = 'APPROVED'; added += 1; }
  // 入驻时间保鲜：刷回「2 天前」，新店扶持效果不随库龄衰减（与 Java 侧同一策略）
  const freshAt = Date.now() - 2 * 86400e3;
  const curAt = typeof store.createdAt === 'number' ? store.createdAt
    : new Date(String(store.createdAt || '').replace(' ', 'T') + '+08:00').getTime();
  if (!Number.isFinite(curAt) || curAt < Date.now() - 6 * 86400e3) {
    store.createdAt = freshAt;
    store.updatedAt = U.fmt(Date.now());
    added += 1;
  }
  const today = U.fmtDate(Date.now());
  const dayMs = 86400e3;
  const defs = [
    { name: '智利车厘子 JJ 级 2kg 新店尝鲜', subtitle: '新店开业 · 空运直达 · 甜度 20+',
      categoryId: 12, price: 139.0, originalPrice: 179.0, stock: 50, unit: '箱',
      originPlace: '智利圣地亚哥', shelfLifeDays: 14, freshnessLevel: 'COLD', coldChainRequired: 1,
      sales: 60, mainImage: '/products/cherry.jpg', legacyImage: '/products/strawberry.jpg',
      description: '新店开业尝鲜价，冷链配送，坏果包赔。' },
    { name: '山西运城富士苹果 3kg 新店特惠', subtitle: '新店开业 · 脆甜多汁 · 产地直发',
      categoryId: 11, price: 25.9, originalPrice: 35.9, stock: 120, unit: '箱',
      originPlace: '山西运城', shelfLifeDays: 30, freshnessLevel: 'FRESH', coldChainRequired: 0,
      sales: 45, mainImage: '/products/apple-fuji.jpg', legacyImage: '/products/apple.jpg',
      description: '新店开业特惠，单果 75mm+，现摘现发。' }
  ];
  for (const d of defs) {
    const existing = state.products.find((p) => p.name === d.name);
    if (existing) {
      // 自愈：早期种子把新店商品图错配成旧店同款（车厘子=草莓图、富士=旧苹果图），修正存量数据
      if (d.legacyImage && existing.mainImage === d.legacyImage) {
        existing.mainImage = d.mainImage;
        existing.images = d.mainImage;
      }
      continue;
    }
    state.products.push({
      id: nextId('products'), merchantId: store.id, categoryId: d.categoryId,
      name: d.name, subtitle: d.subtitle, mainImage: d.mainImage, images: d.mainImage,
      price: d.price, originalPrice: d.originalPrice, stock: d.stock, alertThreshold: 10,
      unit: d.unit, originPlace: d.originPlace, shelfLifeDays: d.shelfLifeDays,
      productionDate: U.fmtDate(Date.now() - 1 * dayMs),
      expiryDate: U.fmtDate(Date.now() + (d.shelfLifeDays - 1) * dayMs),
      freshnessLevel: d.freshnessLevel, coldChainRequired: d.coldChainRequired,
      tempZone: d.freshnessLevel === 'FROZEN' ? 'FROZEN' : d.freshnessLevel === 'COLD' ? 'COLD' : 'NORMAL',
      sales: d.sales, status: 1, description: d.description,
      dynamicRate: null, dynamicPrice: null, dynamicExpireAt: null,
      createdAt: U.fmt(Date.now() - dayMs), updatedAt: U.fmt(Date.now())
    });
    added += 1;
  }
  return added;
}

function apply(state, nextId) {
  // 卡密批次必须先于核销记录：核销要挑一个该批次里的未兑换码
  const cardKeys = ensureCardKeys(state, nextId);
  const boxes = ensureBlindBoxes(state, nextId);
  const green = ensureGreenLedger(state, nextId);
  const invite = ensureInviteRecords(state, nextId);
  const slaTemplate = ensureSlaCompTemplate(state, nextId);
  const loop = ensureLossAndSupplierFixtures(state, nextId);
  const temp = ensureOrderTemperatureTraces(state, nextId);
  const card = ensureCardKeyRedeem(state, nextId);
  const dropship = ensureDropshipOrder(state, nextId);
  const solar = ensureSolarSeckills(state, nextId);
  const newbieStore = ensureNewbieStore(state, nextId);
  const activities = rearmActivities(state);
  const seedDemo = ensureSeedDemoCompleteness(state, nextId);
  return {
    boxes, green, invite, slaTemplate, temp, card, dropship, activities, seedDemo, solar, newbieStore,
    cardBatches: cardKeys.batches, cardRepaired: cardKeys.repaired,
    lossRows: loop.lossRows, supplierReturns: loop.supplierReturns, returnRepaired: loop.returnRepaired
  };
}

/**
 * SLA 补偿券模板（与 Java migration_p0p1_ops.sql 的幂等种子同口径）。
 * 这张模板是「超时必赔」两档兑付的载体：模板缺失时 admin 扫描只能发无主券
 * （templateId 解析不到模板），用户收到「已发放补偿券」通知却永久用不掉（T30）。
 * 原先这段只写在 lib/store.js 的载入自愈里，离线 buildSeed 不产 → 体检看不见，
 * 正是本文件开头记录的假绿形态，故一并收进来两处共用。按 templateCode 判存补行，不重建整表。
 */
function ensureSlaCompTemplate(state, nextId) {
  if (!Array.isArray(state.couponTemplates)) return 0;
  if (state.couponTemplates.some((t) => t.templateCode === 'SLA_TIMEOUT_COMP')) return 0;
  state.couponTemplates.push({
    id: nextId('couponTemplates'), templateCode: 'SLA_TIMEOUT_COMP', name: '履约超时补偿券',
    type: 'FULL_REDUCTION', threshold: 0, amount: 5, discountRate: null, discountCap: null,
    scope: 'ALL', perLimit: 99, totalCount: 0, claimedCount: 0, validDays: 30, status: 1,
    memberLevelId: 0, startTime: U.fmt(U.daysAgo(1)), endTime: U.fmt(U.daysAfter(365))
  });
  return 1;
}

/**
 * 缺口留痕：演示数据自愈时凡是「钱账对不上、只能兜底抹平」的地方都写一条，
 * 避免救助动作把不平的账悄悄改成平的（复盘时无从追溯）。
 * 只记录、不改变补偿结果；持久化交给调用方统一的 db.save()。
 */
function recordGap(state, nextId, row) {
  if (!state) return null;
  if (!Array.isArray(state.dataGaps)) state.dataGaps = [];
  const expected = Math.round(Number(row.expected || 0) * 100) / 100;
  const actual = Math.round(Number(row.actual || 0) * 100) / 100;
  const rec = {
    id: nextId('dataGaps'),
    kind: row.kind,
    bizNo: row.bizNo || null,
    expected,
    actual,
    gap: Math.round((actual - expected) * 100) / 100,
    note: row.note || null,
    createdAt: U.fmt(Date.now())
  };
  state.dataGaps.push(rec);
  return rec;
}

/**
 * D4 · 净种子「有事实行、汇总列写 0」的统一自愈（2026-11-02 审计发现，11 项）。
 * 事实行在、派生列/回单/凭证缺失，让演示页看起来「功能没做」而不是「没数据」。
 * 全部幂等：重算类每次跑结果一致；补行类按固定判存条件只跑一次。
 * 注意不 require domain（本文件头部的循环 require 约束），fund 直接内联读写。
 */
function ensureSeedDemoCompleteness(state, nextId) {
  const out = { seckillSold: 0, couponClaimed: 0, waybills: 0, ridersReassigned: 0,
    tempWarn: 0, withdrawPaid: 0, withdrawApplied: 0, invoiceIssued: 0, invoiceApplied: 0,
    refundBack: 0,
    urgentAlert: 0, handledAlert: 0, lowReviews: 0, scopedCoupons: 0 };
  if (!state || !Array.isArray(state.orders)) return out;
  const now = Date.now();
  const shop = state.merchants.find((m) => (m.shopName || '').includes('优选')) || state.merchants[0];

  // 1) 汇总列重算（派生列必须等于事实行聚合，天然幂等）
  if (Array.isArray(state.seckills) && Array.isArray(state.seckillOrders)) {
    for (const sk of state.seckills) {
      const n = state.seckillOrders.filter((a) => a.activityId === sk.id).length;
      if (sk.soldCount !== n) { out.seckillSold += 1; sk.soldCount = n; }
    }
  }
  if (Array.isArray(state.couponTemplates) && Array.isArray(state.userCoupons)) {
    for (const t of state.couponTemplates) {
      // 只计非 VOID：userCoupons.status 的取值只有 UNUSED / USED / EXPIRED / VOID 四种，
      // 其中 VOID 是「领取后作废」的追溯行（routes/admin.js 的测试残留作废只改状态并回减 claimedCount），
      // 算进 claimedCount 会让模板看起来被领满（模板 8 曾出现 15 行里 14 行 VOID 却计 15）。
      const n = state.userCoupons.filter((u) => u.templateId === t.id && u.status !== 'VOID').length;
      if (t.claimedCount !== n) { out.couponClaimed += 1; t.claimedCount = n; }
    }
  }

  // 2) 运单号：已发货/已完成且缺号的订单补确定性单号（重跑结果一致）
  for (const o of state.orders) {
    if (!['SHIPPED', 'COMPLETED'].includes(o.status) || o.waybillNo) continue;
    o.waybillNo = 'SF' + String(770000000 + o.id);
    out.waybills += 1;
  }

  // 3) 骑手轮转：历史单全挂 1 号会让另 4 名骑手工作台三页签全空。
  //    按 orderId 对骑手池取模重派（确定性，重跑不漂移）；1 号也会分到 id%N===0 的单。
  if (Array.isArray(state.riders) && state.riders.length > 1) {
    for (const o of state.orders) {
      if (!['SHIPPED', 'COMPLETED'].includes(o.status) || o.riderId !== 1) continue;
      const r = state.riders[o.id % state.riders.length];
      if (!r || r.id === 1) continue;
      o.riderId = r.id;
      o.riderName = r.name;
      out.ridersReassigned += 1;
    }
  }

  // 4) 温度 WARN：全 OK 240 条分不清「没做」还是「没数据」。只挂在已完成单上——
  //    在途单造超温会触发运行期温度扫描的拦截/站内信链，两个页面立刻互相矛盾（见 ensureOrderTemperatureTraces 注释）。
  //    该单已有订单级记录就改一条为 WARN；一条都没有（磁盘老状态）则直接补一条 WARN 记录。
  if (Array.isArray(state.temperatureRecords) && !state.temperatureRecords.some((r) => r.status === 'WARN')) {
    const done = state.orders.find((o) => o.status === 'COMPLETED' && o.deliveryType === 'COLD_CHAIN');
    if (done) {
      const rec = state.temperatureRecords.filter((r) => r.orderId === done.id).slice(-1)[0];
      const at = U.fmt(now - 30 * 60e3);
      if (rec) {
        rec.status = 'WARN';
        rec.temp = 8.3;
      } else {
        const items = state.orderItems.filter((i) => i.orderId === done.id);
        const cold = items.map((i) => state.products.find((p) => p.id === i.productId))
          .find((p) => p && Number(p.coldChainRequired) === 1) || null;
        state.temperatureRecords.push({
          id: nextId('temperatureRecords'), productId: cold ? cold.id : (items[0] ? items[0].productId : null),
          merchantId: done.merchantId, orderId: done.id, waybillNo: done.waybillNo || null, zone: 'COLD',
          temp: 8.3, source: 'IOT', status: 'WARN', recordedAt: at, createdAt: at
        });
      }
      out.tempWarn += 1;
    }
  }

  // 5) 提现回单：只有 APPLIED 看不出打款闭环，补一张 PAID（凭证链字段与 admin audit 同构）。
  //    注意是「另起一行」而不是把唯一那张 APPLIED 改状态——改完平台后台的「提现审核」队列
  //    就空了（开屏即空），real_capability_check 的「提现打款凭证登记」也永远跑不到。
  //    口径：新行按「历史上已打款的一笔」处理，只动 balance/totalWithdrawn，
  //    frozenBalance 不动（冻结额恒等于待审核合计，与资金页对账一致）。
  if (Array.isArray(state.withdrawals) && shop && !state.withdrawals.some((w) => w.status === 'PAID')) {
    const src = state.withdrawals.find((x) => x.status === 'APPLIED' && x.merchantId === shop.id);
    if (src) {
      const amt = 300;
      const appliedAt = U.fmt(now - 36 * 3600e3);
      const paidAt = U.fmt(now - 12 * 3600e3);
      const wid = nextId('withdrawals');
      state.withdrawals.push({
        id: wid, withdrawalNo: `W${U.fmt(now - 36 * 3600e3).replace(/[-: ]/g, '')}DEMO01`,
        merchantId: shop.id, amount: amt, status: 'PAID', remark: src.remark || '对公账户',
        auditRemark: '审核通过，已打款', applyTime: appliedAt, auditTime: paidAt,
        bankSerialNo: 'DEMOBANK' + String(660000000 + wid), paidAt, createdAt: appliedAt
      });
      const fund = shop.fund || (shop.fund = { balance: 0, frozenBalance: 0, totalWithdrawn: 0, totalSettled: 0, totalCommission: 0 });
      fund.balance = Math.max(0, (fund.balance || 0) - amt);
      fund.totalWithdrawn = (fund.totalWithdrawn || 0) + amt;
      out.withdrawPaid += 1;
    }
  }
  // 5b) 反向补行：老状态里那张唯一 APPLIED 已被旧版自愈改成 PAID（本地 app-data 实测只剩
  //     一张 PAID、冻结 0），「提现审核」队列开屏即空。判存补一张待审核，钱按「申请即冻结」走。
  if (Array.isArray(state.withdrawals) && shop && !state.withdrawals.some((w) => w.status === 'APPLIED' && w.merchantId === shop.id)) {
    const amt = 200;
    const appliedAt = U.fmt(now - 26 * 3600e3);
    const wno = `W${U.fmt(now - 26 * 3600e3).replace(/[-: ]/g, '')}DEMO02`;
    state.withdrawals.push({
      id: nextId('withdrawals'), withdrawalNo: wno,
      merchantId: shop.id, amount: amt, status: 'APPLIED', remark: '对公账户 6222****8888',
      auditRemark: null, applyTime: appliedAt, auditTime: null, createdAt: appliedAt
    });
    const fund = shop.fund || (shop.fund = { balance: 0, frozenBalance: 0, totalWithdrawn: 0, totalSettled: 0, totalCommission: 0 });
    // 补偿①：提现单补行时余额不足以冻结 → 按 0 兜底，但把缺口记下来
    if ((fund.balance || 0) < amt) {
      recordGap(state, nextId, {
        kind: 'WITHDRAW_FREEZE_GAP', bizNo: wno, expected: amt, actual: fund.balance || 0,
        note: '演示提现单补行：可提现余额不足以冻结，余额按 0 兜底，冻结额照常增加'
      });
    }
    fund.balance = Math.max(0, (fund.balance || 0) - amt);
    fund.frozenBalance = (fund.frozenBalance || 0) + amt;
    out.withdrawApplied += 1;
  }

  // 6) 发票回单：只有 APPLIED 看不到「已开具」样张——同样另起一行，别把唯一那张待审的吃掉
  //    （否则「开票审核」队列开屏即空，探针的凭证登记项也永远无单可批）。
  //    新行必须挂在另一张可开票的订单上：同一张订单出现「待开 + 已开」两票是自相矛盾的样张。
  if (Array.isArray(state.invoices) && !state.invoices.some((i) => i.status === 'ISSUED')) {
    const invoicedOrderIds = new Set(state.invoices.map((i) => i.orderId));
    const freeOrder = (state.orders || []).find((o) => {
      if (invoicedOrderIds.has(o.id)) return false;
      if (!['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status)) return false;
      return !(o.refundAmount > 0 && o.refundAmount >= o.payAmount);
    });
    if (freeOrder) {
      const iid = nextId('invoices');
      // 补偿②：票面按实付额开，订单若已有退款/赔付，只有按净额才平账，差额留痕
      const net = Math.round(((freeOrder.payAmount || 0) - (freeOrder.refundAmount || 0)
        - (freeOrder.compensateAmount || 0)) * 100) / 100;
      if (Math.abs(net - (freeOrder.payAmount || 0)) > 0.005) {
        recordGap(state, nextId, {
          kind: 'INVOICE_AMOUNT_GAP', bizNo: freeOrder.orderNo,
          expected: net, actual: freeOrder.payAmount,
          note: '演示发票按实付额开具，订单存在退款/赔付，票面金额与净支付额不一致'
        });
      }
      state.invoices.push({
        id: iid, invoiceNo: 'FP' + String(202600000000 + iid),
        orderId: freeOrder.id, orderNo: freeOrder.orderNo, userId: freeOrder.userId,
        merchantId: freeOrder.merchantId, type: 'COMPANY', title: '成都鲜达餐饮有限公司',
        taxNo: '91510100MA6XXXXXX', content: '生鲜商品', amount: freeOrder.payAmount,
        status: 'ISSUED', remark: '', applyTime: U.fmt(now - 3 * 86400e3),
        issueTime: U.fmt(now - 24 * 3600e3), cancelTime: null, createdAt: U.fmt(now - 3 * 86400e3)
      });
      out.invoiceIssued += 1;
    } else {
      const inv = state.invoices.find((i) => i.status === 'APPLIED' && (() => {
        const o = state.orders.find((x) => x.id === i.orderId);
        return o && !(o.refundAmount > 0 && o.refundAmount >= o.payAmount);
      })());
      if (inv) {
        inv.status = 'ISSUED';
        inv.invoiceNo = 'FP' + String(202600000000 + inv.id);
        inv.issueTime = U.fmt(now - 24 * 3600e3);
        out.invoiceIssued += 1;
      }
    }
  }
  // 6b) 反向补行：老状态里那张 APPLIED 已被改成 ISSUED/取消（本地 app-data 实测只剩一张
  //     CANCELLED），「开票审核」队列开屏即空。同样挂到另一张未开票的可开票订单上。
  if (Array.isArray(state.invoices) && !state.invoices.some((i) => i.status === 'APPLIED')) {
    const usedOrderIds = new Set(state.invoices.map((i) => i.orderId));
    const freeOrder = (state.orders || []).find((o) => o.id != null && !usedOrderIds.has(o.id)
      && ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status)
      && !(o.refundAmount > 0 && o.refundAmount >= o.payAmount));
    if (freeOrder) {
      const appliedAt = U.fmt(now - 2 * 86400e3);
      state.invoices.push({
        id: nextId('invoices'), invoiceNo: null,
        orderId: freeOrder.id, orderNo: freeOrder.orderNo, userId: freeOrder.userId,
        merchantId: freeOrder.merchantId, type: 'COMPANY', title: '成都鲜达餐饮有限公司',
        taxNo: '91510100MA6XXXXXX', content: '生鲜商品', amount: freeOrder.payAmount,
        status: 'APPLIED', remark: '', applyTime: appliedAt, issueTime: null,
        cancelTime: null, createdAt: appliedAt
      });
      out.invoiceApplied += 1;
    }
  }

  // 7) 结算冲回：种子里退款单只写了退款没写 REFUND_BACK（T32 同款口径缺口）。
  //    按 lib/refund.js reverseSettlementOnRefund 同结构补行，并同步 fund 扣回。
  if (Array.isArray(state.settlements) && shop) {
    for (const o of state.orders) {
      const refundAmount = Number(o.refundAmount || o.partialRefundAmount || 0);
      if (!(refundAmount > 0)) continue;
      const hasSettle = state.settlements.some((s) => s.orderNo === o.orderNo && s.type === 'SETTLE');
      const hasBack = state.settlements.some((s) => s.orderNo === o.orderNo
        && s.type === 'REFUND_BACK' && (s.refundNo || '') === (o.refundNo || ''));
      if (!hasSettle || hasBack) continue;
      const m = state.merchants.find((x) => x.id === o.merchantId);
      if (!m) continue;
      const rate = m.commissionRate || 0.05;
      const back = Math.round(refundAmount * (1 - rate) * 100) / 100;
      if (!(back > 0)) continue;
      const fund = m.fund || (m.fund = { balance: 0, frozenBalance: 0, totalWithdrawn: 0, totalSettled: 0, totalCommission: 0 });
      // 补偿③：冲回额大于商家当前可提现余额 → 按 0 兜底，缺口留痕（不允许负余额）
      if ((fund.balance || 0) < back) {
        recordGap(state, nextId, {
          kind: 'SETTLE_REFUND_BACK_GAP', bizNo: o.orderNo, expected: back, actual: fund.balance || 0,
          note: '退款冲回时商家可提现余额不足，余额按 0 兜底，结算流水仍按应冲回额记录'
        });
      }
      fund.balance = Math.max(0, (fund.balance || 0) - back);
      fund.totalSettled = (fund.totalSettled || 0) - back;
      state.settlements.push({
        id: nextId('settlements'), merchantId: m.id, orderNo: o.orderNo, type: 'REFUND_BACK',
        refundNo: o.refundNo || o.orderNo, amount: -back, commission: 0, balanceAfter: fund.balance,
        remark: `退款冲回（退款 ¥${back.toFixed(2)}，按同比例扣减结算款）`, createdAt: U.fmt(now - 36 * 3600e3)
      });
      out.refundBack += 1;
      break; // 演示有一条冲回流水即可，避免一次性把资金页打穿
    }
  }

  // 8) 预警两档：紧急临期（EXPIRING_URGENT，danger 档）与已处理（HANDLED）各补一条。
  //    判存与 ops.js 巡检同构：同商品同类仅一条 PENDING。
  if (Array.isArray(state.stockAlerts)) {
    const hasPending = (pid, type) => state.stockAlerts.some((a) => a.productId === pid && a.alertType === type && a.status === 'PENDING');
    if (!state.stockAlerts.some((a) => a.alertType === 'EXPIRING_URGENT')) {
      const today = U.fmt(now).slice(0, 10);
      const cand = (state.products || []).filter((p) => p.status === 1 && p.expiryDate && p.expiryDate >= today)
        .sort((a, b) => (a.expiryDate < b.expiryDate ? -1 : 1))[0];
      if (cand) {
        state.stockAlerts.push({
          id: nextId('stockAlerts'), productId: cand.id, alertType: 'EXPIRING_URGENT', alertThreshold: 0,
          currentStock: cand.stock || 0, remark: '距到期不足 24 小时，请尽快折扣清仓或下架',
          status: 'PENDING', handledBy: null, handledAt: null, createdAt: U.fmt(now)
        });
        out.urgentAlert += 1;
      }
    }
    if (!state.stockAlerts.some((a) => a.status === 'HANDLED')) {
      const pend = state.stockAlerts.find((a) => a.status === 'PENDING' && a.alertType === 'LOW_STOCK');
      if (pend) {
        pend.status = 'HANDLED';
        pend.handledBy = shop ? shop.id : null;
        pend.handledAt = U.fmt(now - 8 * 3600e3);
        out.handledAlert += 1;
      }
    }
  }

  // 9) 评价星级：只有 4/5 星像刷的。补一条 3 星、一条 2 星（挑已签收且未被占用明细，orderItemId 唯一）。
  if (Array.isArray(state.reviews) && !state.reviews.some((r) => r.rating <= 3)) {
    const used = new Set(state.reviews.map((r) => r.orderItemId));
    const items = [];
    for (const o of state.orders) {
      if (o.status !== 'COMPLETED') continue;
      for (const it of state.orderItems.filter((x) => x.orderId === o.id)) {
        if (!used.has(it.id)) items.push(it);
      }
    }
    const demo = state.users.find((u) => u.username === 'user');
    const lowDefs = [
      [3, '品质还行，但配送比承诺晚了快一个小时，体验一般'],
      [2, '叶菜到手有点蔫，冰袋已经化了，不太新鲜']
    ];
    for (const [rating, content] of lowDefs) {
      const it = items.shift();
      if (!it || !demo) break;
      state.reviews.push({
        id: nextId('reviews'), orderItemId: it.id, productId: it.productId, userId: demo.id,
        rating, content, images: [], anonymous: 0, reply: rating <= 2 ? '非常抱歉给您带来不好的体验，已反馈配送与品控核查，会安排客服跟进补偿。' : null,
        createdAt: U.fmt(now - 2 * 86400e3)
      });
      out.lowReviews += 1;
    }
  }

  // 10) 券模板 scope：全 ALL 让「定向券」读侧规则永远走不到。收敛上限：非 ALL 的模板
  //     已有 2 张就不再改（apply 可能被 seed/store 两处各调一次，不设上限会把全场券改光，
  //     用户手里按全场所得的券会集体「不适用」）。挑非 SLA 补偿模板改，SLA 券必须全场可用。
  if (Array.isArray(state.couponTemplates)) {
    const nonAll = state.couponTemplates.filter((t) => t.status === 1 && t.scope !== 'ALL').length;
    if (nonAll < 2) {
      const editable = state.couponTemplates.filter((t) => t.status === 1 && t.templateCode !== 'SLA_TIMEOUT_COMP' && t.scope === 'ALL');
      const catId = (state.categories || []).map((c) => c.id).sort((a, b) => a - b)[0];
      if (editable[0] && catId) { editable[0].scope = 'CATEGORY'; editable[0].scopeIds = String(catId); out.scopedCoupons += 1; }
      if (editable[1] && nonAll < 1) { editable[1].scope = 'PRODUCT'; editable[1].scopeIds = '3'; out.scopedCoupons += 1; }
    }
  }
  return out;
}

module.exports = {
  apply, ensureBlindBoxes, ensureGreenLedger, ensureInviteRecords, ensureSlaCompTemplate,
  ensureLossAndSupplierFixtures, ensureOrderTemperatureTraces, ensureCardKeyRedeem, ensureDropshipOrder,
  ensureCardKeys, rearmActivities, ensureSeedDemoCompleteness, ensureSolarSeckills, ensureNewbieStore,
  GREEN_ORDER_NO, DROPSHIP_ORDER_NO, LOSS_FIXTURES
};
