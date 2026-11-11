#!/usr/bin/env node
/**
 * probe_cart_order_mapping.cjs — 聚焦探针：购物车 → 订单行的 productId/quantity 映射
 * 背景：场景脚本发现 购物车(苹果×1+鸡蛋×2) 下单后订单行变成(苹果×2+鸡蛋×1)，疑似错位。
 * 方法：两商品加不同数量，逐步快照两商品库存 + 订单行明细。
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
(async () => {
  const u = 'pt' + rnd();
  const reg = await api('POST', '/auth/register', { body: { username: u, password: 'test123456', nickname: '探针', phone: '138' + String(Date.now()).slice(-8), role: 'USER' } });
  const l = await api('POST', '/auth/login', { body: { username: u, password: 'test123456' } });
  const token = l.data.token;

  const pl = await api('GET', '/products?page=1&size=20', { token });
  const prods = (pl.data?.records || []).filter((p) => (p.stock || 0) > 10 && p.coldChainRequired === 0);
  const [A, B] = prods;
  console.log(`商品A: id=${A.id} ${A.name} 库存=${A.stock}`);
  console.log(`商品B: id=${B.id} ${B.name} 库存=${B.stock}`);

  const snap = async () => {
    const [a, b] = await Promise.all([api('GET', `/products/${A.id}`, { token }), api('GET', `/products/${B.id}`, { token })]);
    return `A库存=${a.data.stock} A销量=${a.data.sales} | B库存=${b.data.stock} B销量=${b.data.sales}`;
  };
  console.log('下单前:', await snap());

  // 明确不同数量：A×1，B×3
  const c1 = await api('POST', '/cart', { token, body: { productId: A.id, quantity: 1 } });
  const c2 = await api('POST', '/cart', { token, body: { productId: B.id, quantity: 3 } });
  console.log('加购A×1:', c1.json?.code, c1.json?.message || '');
  console.log('加购B×3:', c2.json?.code, c2.json?.message || '');
  const cart = await api('GET', '/cart', { token });
  console.log('购物车行:', (cart.data || []).map((i) => `productId=${i.productId} name=${i.productName} qty=${i.quantity}`).join(' | '));

  const addr = await api('POST', '/addresses', { token, body: { receiver: '探针', phone: '13800000000', province: '浙江省', city: '杭州市', district: '西湖区', detail: '文一西路 1 号', inColdZone: 0 } });
  const oc = await api('POST', '/orders', { token, body: { addressId: addr.data, cartItemIds: (cart.data || []).map((i) => i.id), usePoints: false } });
  if (oc.json?.code !== 200) { console.log('下单失败:', JSON.stringify(oc.json)); return; }
  console.log('下单后:', await snap());
  const od = await api('GET', `/orders/${oc.data.orderNo}`, { token });
  console.log('订单行:', (od.data.items || []).map((i) => `itemId=${i.id} productId=${i.productId} name=${i.productName} qty=${i.quantity}`).join('\n         '));
})().catch((e) => { console.error('探针异常:', e.message); process.exit(1); });
