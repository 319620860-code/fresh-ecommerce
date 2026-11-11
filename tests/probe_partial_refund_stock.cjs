#!/usr/bin/env node
/**
 * probe_partial_refund_stock.cjs — 隔离复测：两笔部分退的库存回补时序
 * 复现场景脚本发现：首笔部分退(apple×1)后库存未回补，第二笔却回补了。
 * 方法：单商品×2 直购 → 支付 → 部分退×1(审核) → 快照 → 退剩余×1(审核) → 快照。
 */
const BASE = process.argv[2] || 'http://127.0.0.1:8081/api';
const rnd = () => Math.random().toString(36).slice(2, 8);
async function api(method, path, { token, body } = {}) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const j = await r.json().catch(() => null);
  return { status: r.status, json: j, data: j?.data };
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
(async () => {
  const u = 'pf' + rnd();
  const reg = await api('POST', '/auth/register', { body: { username: u, password: 'test123456', nickname: '退款探针', phone: '137' + String(Date.now()).slice(-8), role: 'USER' } });
  const l = await api('POST', '/auth/login', { body: { username: u, password: 'test123456' } });
  const token = l.data.token;

  const pl = await api('GET', '/products?page=1&size=20', { token });
  const p = (pl.data?.records || []).find((x) => (x.stock || 0) > 10 && x.coldChainRequired === 0);
  console.log(`目标商品: id=${p.id} ${p.name} 库存=${p.stock}`);

  const addr = await api('POST', '/addresses', { token, body: { receiver: '退款探针', phone: '13700000000', province: '浙江省', city: '杭州市', district: '西湖区', detail: '文一西路 1 号', inColdZone: 0 } });
  const oc = await api('POST', '/orders', { token, body: { addressId: addr.data, productId: p.id, quantity: 2, usePoints: false } });
  if (oc.json?.code !== 200) { console.log('下单失败:', JSON.stringify(oc.json)); return; }
  const order = oc.data;
  console.log(`下单×2: orderNo=${order.orderNo} payAmount=${order.payAmount}`);

  let pc = await api('POST', '/payments/create', { token, body: { orderId: order.id } });
  if (!pc.data && /频繁|秒/.test(pc.json?.message || '')) { await sleep(11000); pc = await api('POST', '/payments/create', { token, body: { orderId: order.id } }); }
  if (!pc.data) { console.log('支付创建失败:', JSON.stringify(pc.json)); return; }
  const pay = await api('POST', `/payments/${pc.data.payNo}/confirm`, { token, body: {} });
  console.log('支付:', pay.json?.code === 200 ? 'OK' : JSON.stringify(pay.json));
  await sleep(600);

  const stockAt = async () => (await api('GET', `/products/${p.id}`, { token })).data.stock;
  const s0 = await stockAt();
  console.log(`支付后库存基线: ${s0}（预期 = 下单前-${2}）`);

  const od1 = await api('GET', `/orders/${order.orderNo}`, { token });
  const line = od1.data.items[0];
  console.log(`订单行: itemId=${line.id} qty=${line.quantity}`);

  const shop = (await api('POST', '/auth/login', { body: { username: 'shop', password: '123456' } })).data?.token;

  // ---- 第一笔：部分退 ×1 ----
  const r1 = await api('POST', `/orders/${order.orderNo}/refund/apply`, { token, body: { reason: '探针部分退1件', lines: [{ orderItemId: line.id, quantity: 1 }] } });
  console.log('部分退申请:', r1.json?.code, r1.json?.message || '');
  const a1 = await api('POST', `/merchant/orders/${order.orderNo}/refund/audit`, { token: shop, body: { approve: true, remark: '探针审核1' } });
  console.log('审核1:', a1.json?.code, a1.json?.message || '');
  await sleep(1200);
  const s1 = await stockAt();
  const od2 = await api('GET', `/orders/${order.orderNo}`, { token });
  console.log(`首笔部分退后: 库存 ${s0}→${s1}（预期 +1 → ${s0 + 1}）refundStatus=${od2.data.refundStatus} partialRefundAmount=${od2.data.partialRefundAmount}`);

  // ---- 第二笔：退剩余 ×1 ----
  const r2 = await api('POST', `/orders/${order.orderNo}/refund/apply`, { token, body: { reason: '探针退剩余1件', lines: [{ orderItemId: line.id, quantity: 1 }] } });
  console.log('退剩余申请:', r2.json?.code, r2.json?.message || '');
  const a2 = await api('POST', `/merchant/orders/${order.orderNo}/refund/audit`, { token: shop, body: { approve: true, remark: '探针审核2' } });
  console.log('审核2:', a2.json?.code, a2.json?.message || '');
  await sleep(1200);
  const s2 = await stockAt();
  const od3 = await api('GET', `/orders/${order.orderNo}`, { token });
  console.log(`退剩余后: 库存 ${s1}→${s2}（预期 +1 → ${s1 + 1}）refundStatus=${od3.data.refundStatus} refundAmount=${od3.data.refundAmount}`);
  console.log(`\n结论: ${s0 === s2 ? '✅ 两笔均正确回补，库存回到基线' : `❌ 净差 ${s2 - s0}（首笔差 ${s1 - s0}，次笔差 ${s2 - s1}）`}`);
})().catch((e) => { console.error('探针异常:', e.message); process.exit(1); });
