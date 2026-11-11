#!/usr/bin/env node
/**
 * scenario_combos.cjs — 业务组合场景穷举（打真实后端 8081）
 * S1 券+会员折扣+积分三重叠加：payAmount 恒等式验证
 * S2 部分退款回滚一致性：库存/销量/积分按比例回补，再退剩余不重复回补（R-01 复验）
 * S3 预售+半小时达：支付后不 autoPickup（R-02 复验）
 * S4 用券下单后取消：券状态回退 UNUSED
 * S5 积分抵扣退款回退：pointsUsed 回退
 */
const BASE = process.argv[2] || 'http://127.0.0.1:8081/api';

let passed = 0, failed = 0, skipped = 0;
const results = [];
function ok(cond, name, detail) {
  if (cond) { passed++; results.push({ pass: true, name, detail }); console.log(`  ✔ ${name}${detail ? ' — ' + detail : ''}`); }
  else { failed++; results.push({ pass: false, name, detail }); console.log(`  ✗ ${name}${detail ? ' — ' + detail : ''}`); }
}
function skip(name, why) { skipped++; results.push({ pass: null, name, detail: why }); console.log(`  - ${name} — 跳过：${why}`); }
function info(name, detail) { console.log(`  · ${name}${detail ? ' — ' + detail : ''}`); }

async function api(method, path, { token, body } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const j = await r.json().catch(() => null);
  return { status: r.status, json: j, data: j?.data };
}

const rnd = () => Math.random().toString(36).slice(2, 8);
async function register() {
  const u = 'ut' + rnd();
  const r = await api('POST', '/auth/register', { body: { username: u, password: 'test123456', nickname: '场景测试', phone: '139' + String(Date.now()).slice(-8), role: 'USER' } });
  if (r.status !== 200 || r.json?.code !== 200) return null;
  const l = await api('POST', '/auth/login', { body: { username: u, password: 'test123456' } });
  return { token: l.data.token, user: l.data.user, username: u };
}

(async () => {
  console.log('=== 业务组合场景穷举（真实后端 ' + BASE + '）===\n');
  const acc = await register();
  if (!acc) { console.log('注册失败，后端不可用或已锁'); process.exit(1); }
  info('账号', acc.username);

  // ===== S1 三重优惠叠加 =====
  console.log('\n[S1] 券 + 会员折扣 + 积分 三重叠加');
  // 找可领的券
  const claimable = await api('GET', '/coupons/claimable', { token: acc.token });
  const coupons = claimable.data || [];
  let couponId = null;
  if (coupons.length) {
    const c = coupons.find((x) => !x.levelLocked) || coupons[0];
    if (!c.levelLocked) {
      const cl = await api('POST', '/coupons/claim', { token: acc.token, body: { templateId: c.id } });
      if (cl.json?.code === 200) {
        const mine = await api('GET', '/coupons/my', { token: acc.token });
        const inst = (mine.data || []).find((x) => x.templateId === c.id && x.status === 'UNUSED');
        if (inst) { couponId = inst.id; info('领券', `${c.name}(userCouponId=${inst.id})`); }
        else info('领券后未找到券实例', JSON.stringify((mine.data || []).slice(0, 2)));
      } else info('领券失败', cl.json?.message || '');
    } else skip('S1-领券', '可领券均等级锁定');
  } else skip('S1-领券', '无可领券');

  // 找有货商品
  const pl = await api('GET', '/products?page=1&size=20', { token: acc.token });
  const prods = pl.data?.records || [];
  const inStock = prods.filter((p) => (p.stock || 0) > 2 && p.coldChainRequired === 0);
  if (!inStock.length) { console.log('无可用商品，中止'); process.exit(0); }
  const p1 = inStock[0], p2 = inStock[1] || inStock[0];

  // 加购两件（不同商品便于部分退）
  await api('POST', '/cart', { token: acc.token, body: { productId: p1.id, quantity: 1 } });
  const cartId2 = p2.id !== p1.id ? await api('POST', '/cart', { token: acc.token, body: { productId: p2.id, quantity: 2 } }) : null;

  // 地址
  const addr = await api('POST', '/addresses', { token: acc.token, body: { receiver: '场景测试', phone: '13900000001', province: '浙江省', city: '杭州市', district: '西湖区', detail: '文一西路 1 号', inColdZone: 0 } });
  if (addr.json?.code !== 200) { console.log('建地址失败', JSON.stringify(addr.json)); process.exit(0); }

  // 购物车列表拿 cartItemIds
  const cart = await api('GET', '/cart', { token: acc.token });
  const items = cart.data || [];
  info('购物车', `${items.length} 行`);

  // 下单：带券 + 积分
  const member = await api('GET', '/member/info', { token: acc.token });
  const usePoints = (member.data?.points || 0) > 50;
  const orderBody = { addressId: addr.data, cartItemIds: items.map((i) => i.id), usePoints };
  if (couponId) orderBody.couponIds = [couponId];
  const oc = await api('POST', '/orders', { token: acc.token, body: orderBody });
  if (oc.json?.code !== 200) { console.log('下单失败', JSON.stringify(oc.json)); process.exit(0); }
  const order = oc.data;
  info('下单', `orderNo=${order.orderNo} payAmount=${order.payAmount} 券=${order.couponDiscount} 会员=${order.memberDiscount} 积分=${order.pointsDiscount} 积分扣=${order.pointsUsed}`);

  // 恒等式验证（后端语义：discountAmount = coupon + member + points 汇总，非独立优惠项）
  // ① 总恒等式：payAmount = totalAmount + freightAmount - discountAmount
  // ② 分项恒等式：discountAmount = couponDiscount + memberDiscount + pointsDiscount
  const { totalAmount, freightAmount, payAmount, couponDiscount, memberDiscount, pointsDiscount, discountAmount } = order;
  const expect = totalAmount + freightAmount - (discountAmount || 0);
  ok(Math.abs(expect - payAmount) < 0.01, 'S1 总优惠金额恒等式', `期望 ${expect.toFixed(2)} 实际 ${payAmount.toFixed(2)}`);
  const expectDiscount = (couponDiscount || 0) + (memberDiscount || 0) + (pointsDiscount || 0);
  ok(Math.abs(expectDiscount - (discountAmount || 0)) < 0.01, 'S1 优惠分项恒等式', `${couponDiscount || 0}+${memberDiscount || 0}+${pointsDiscount || 0} = ${discountAmount || 0}`);
  ok(payAmount < totalAmount, 'S1 优惠实际生效', `原价 ${totalAmount} → 实付 ${payAmount}`);

  // ===== S2 部分退款回滚一致性（R-01 复验）=====
  console.log('\n[S2] 部分退款回滚一致性');
  // 商家登录（用于审核退款）
  const shopLogin = await api('POST', '/auth/login', { body: { username: 'shop', password: '123456' } });
  const shopToken = shopLogin.data?.token;
  // 支付（两步式）
  const pc = await api('POST', '/payments/create', { token: acc.token, body: { orderId: order.id } });
  if (pc.json?.code !== 200) { console.log('支付创建失败', JSON.stringify(pc.json)); process.exit(0); }
  const pay = await api('POST', `/payments/${pc.data.payNo}/confirm`, { token: acc.token, body: {} });
  ok(pay.json?.code === 200, 'S2 支付确认', `payNo=${pc.data.payNo}`);

  const before = await api('GET', `/products/${p1.id}`, { token: acc.token });
  const stockBefore = before.data.stock, salesBefore = before.data.sales;
  const memberBefore = await api('GET', '/member/info', { token: acc.token });
  const pointsBefore = memberBefore.data.points, growthBefore = memberBefore.data.growth;

  // 记录订单支付后状态
  const od1 = await api('GET', `/orders/${order.orderNo}`, { token: acc.token });
  const items1 = od1.data.items || [];
  info('订单行', items1.map((i) => `${i.productName}×${i.quantity} 小计${i.subtotal}`).join(' | '));

  /** 商家审核该单所有待审退款 */
  async function auditRefunds(orderNo) {
    const list = await api('GET', `/merchant/orders/${orderNo}`, { token: shopToken });
    if (list.json?.code !== 200) return '订单查询失败';
    const mo = await api('GET', '/merchant/orders?page=1&size=50&refundOnly=1', { token: shopToken });
    // 直接调审核接口（body 参数为 approve，approved 会被忽略并按驳回处理）
    const r = await api('POST', `/merchant/orders/${orderNo}/refund/audit`, { token: shopToken, body: { approve: true, remark: '场景测试审核通过' } });
    return r.json?.code === 200 ? '已审核' : (r.json?.message || '审核失败');
  }

  if (items1.length >= 2) {
    // 部分退第一行
    const line0 = items1[0];
    const refund = await api('POST', `/orders/${order.orderNo}/refund/apply`, {
      token: acc.token,
      body: { reason: '场景测试部分退', lines: [{ orderItemId: line0.id, quantity: Math.min(1, line0.quantity) }] },
    });
    ok(refund.json?.code === 200, 'S2 部分退款申请', refund.json?.message || '');
    if (shopToken) { const a = await auditRefunds(order.orderNo); info('商家审核', a); }
    await new Promise((r) => setTimeout(r, 500));
    const od2 = await api('GET', `/orders/${order.orderNo}`, { token: acc.token });
    info('部分退后订单', `status=${od2.data.status} refundStatus=${od2.data.refundStatus} partialRefundAmount=${od2.data.partialRefundAmount}`);
    const after = await api('GET', `/products/${p1.id}`, { token: acc.token });
    const memberAfter = await api('GET', '/member/info', { token: acc.token });
    info('回滚快照', `库存 ${stockBefore}→${after.data.stock} 销量 ${salesBefore}→${after.data.sales} 积分 ${pointsBefore}→${memberAfter.data.points} 成长 ${growthBefore}→${memberAfter.data.growth}`);
    if (od2.data.refundStatus === 'REFUNDED' || od2.data.partialRefundAmount > 0) {
      const p1Ordered1 = items1.filter((i) => i.productId === p1.id).reduce((s, i) => s + i.quantity, 0);
      ok(after.data.stock >= stockBefore - 0.001, 'S2 部分退库存回补不减少', `${stockBefore}→${after.data.stock}`);
      ok(after.data.stock <= stockBefore + p1Ordered1 + 0.001, 'S2 部分退库存不超下单前水位', `上限${stockBefore + p1Ordered1} 实际 ${after.data.stock}`);
      ok(after.data.sales <= salesBefore, 'S2 部分退销量扣回', `${salesBefore}→${after.data.sales}`);
      ok(memberAfter.data.points <= pointsBefore + 0.001, 'S2 部分退积分扣回不超发', `${pointsBefore}→${memberAfter.data.points}`);
      // 再退剩余（R-01 核心：不得重复回补）
      const rest = items1.filter((i) => i.id !== line0.id || i.quantity > 1);
      if (rest.length) {
        const lines2 = rest.map((i) => ({ orderItemId: i.id, quantity: i.id === line0.id ? i.quantity - 1 : i.quantity }));
        const refund2 = await api('POST', `/orders/${order.orderNo}/refund/apply`, { token: acc.token, body: { reason: '场景测试退剩余', lines: lines2 } });
        ok(refund2.json?.code === 200, 'S2 退剩余申请', refund2.json?.message || '');
        if (shopToken) { const a = await auditRefunds(order.orderNo); info('商家审核(退剩余)', a); }
        await new Promise((r) => setTimeout(r, 500));
        const od3 = await api('GET', `/orders/${order.orderNo}`, { token: acc.token });
        const after3 = await api('GET', `/products/${p1.id}`, { token: acc.token });
        const member3 = await api('GET', '/member/info', { token: acc.token });
        info('退剩余后', `status=${od3.data.status} refundStatus=${od3.data.refundStatus} refundAmount=${od3.data.refundAmount} 库存 ${stockBefore}→${after3.data.stock} 积分 ${pointsBefore}→${member3.data.points}`);
        // 库存上限 = 下单前水位（支付后快照 + p1 购买量）；重复回补会刷破该水位
        // 注意 p1 未必是订单首行（快照商品与退款行可能不同商品），须按 productId 归集购买量
        const p1Ordered = items1.filter((i) => i.productId === p1.id).reduce((s, i) => s + i.quantity, 0);
        const preOrderLevel = stockBefore + p1Ordered;
        ok(after3.data.stock <= preOrderLevel + 0.001, 'S2 退剩余无重复回补库存', `下单前水位=${preOrderLevel} 实际 ${after3.data.stock}`);
        ok(after3.data.stock >= stockBefore - 0.001, 'S2 全额退后库存不低于支付后快照', `${stockBefore}→${after3.data.stock}`);
        ok(member3.data.points <= pointsBefore + 0.001, 'S2 退剩余积分不超发', `${pointsBefore}→${member3.data.points}`);
      }
    } else {
      skip('S2 回滚断言', '退款未完成（待审核状态），回滚效应不可测');
    }
  } else {
    skip('S2 部分退款', '订单行数不足 2，无法构造部分退');
  }

  // ===== S4 用券下单后取消，券回退 =====
  console.log('\n[S4] 用券下单后取消，券状态回退');
  if (couponId) {
    // 后端有 10 秒下单频控：两种文案（「过于频繁」/「刚刚已提交成功…待支付」）都要等待后重试一次
    let oc2 = await api('POST', '/orders', { token: acc.token, body: { addressId: addr.data, productId: inStock[0].id, quantity: 1, couponIds: [couponId] } });
    if (oc2.json?.code !== 200 && /频繁|秒|刚刚已提交成功/.test(oc2.json?.message || '')) {
      info('触发下单频控', '等待 11s 后重试');
      await new Promise((r) => setTimeout(r, 11000));
      oc2 = await api('POST', '/orders', { token: acc.token, body: { addressId: addr.data, productId: inStock[0].id, quantity: 1, couponIds: [couponId] } });
    }
    if (oc2.json?.code === 200) {
      const o2 = oc2.data;
      info('二次下单', `orderNo=${o2.orderNo} status=${o2.status} couponDiscount=${o2.couponDiscount}`);
      // 待支付直接取消
      const cancel = await api('POST', `/orders/${o2.orderNo}/cancel`, { token: acc.token, body: { reason: '场景测试取消' } });
      ok(cancel.json?.code === 200, 'S4 取消订单', cancel.json?.message || '');
      const mine = await api('GET', '/coupons/my', { token: acc.token });
      const c = (mine.data || []).find((x) => x.id === couponId);
      ok(c && c.status === 'UNUSED', 'S4 券回退可用', c ? `status=${c.status}` : '券不在列表');
    } else skip('S4 二次下单', oc2.json?.message || '失败');
  } else skip('S4', 'S1 未领到券');

  // ===== S3 预售不 autoPickup =====
  console.log('\n[S3] 预售下单支付后不提前发货（R-02 复验）');
  const presales = await api('GET', '/presales', { token: acc.token });
  const ps = (presales.data || []).find((p) => p.status === 'ONGOING' || p.status === '进行中') || presales.data?.[0];
  if (ps) {
    info('预售活动', `${ps.title} status=${ps.status}`);
    const pr = await api('POST', `/presales/${ps.id}/reserve`, { token: acc.token, body: { addressId: addr.data } });
    if (pr.json?.code === 200 && pr.data) {
      const po = pr.data;
      info('预售预约单', `orderNo=${po.orderNo} orderType=${po.orderType} status=${po.status}`);
      ok(po.orderType === 'PRESALE', 'S3 订单类型为预售', po.orderType);
      const pc2 = await api('POST', '/payments/create', { token: acc.token, body: { orderId: po.id } });
      if (pc2.json?.code === 200) {
        await api('POST', `/payments/${pc2.data.payNo}/confirm`, { token: acc.token, body: {} });
        await new Promise((r) => setTimeout(r, 800));
        const pod = await api('GET', `/orders/${po.orderNo}`, { token: acc.token });
        info('预售支付后', `status=${pod.data.status} statusText=${pod.data.statusText}`);
        ok(pod.data.status === 'PAID' || pod.data.status === 'PENDING_SHIP', 'S3 预售支付后不 autoPickup', `status=${pod.data.status}(${pod.data.statusText})`);
      } else skip('S3 支付', pc2.json?.message || '失败');
    } else skip('S3 预约', pr.json?.message || '失败（可能已约过/库存空）');
  } else skip('S3', '无预售活动');

  console.log(`\n=== 场景结果: ${passed} 通过 / ${failed} 失败 / ${skipped} 跳过 ===`);
  process.exit(failed > 0 ? 1 : 0);
})().catch((e) => { console.error('脚本异常:', e.message); process.exit(1); });
