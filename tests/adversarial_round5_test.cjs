'use strict';
// 第五轮对抗：退款重复打款 + 商品图路径穿越
const B = process.env.API_BASE || 'http://127.0.0.1:8081';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

let pass = 0, fail = 0;
const check = (name, cond, extra = '') => {
  if (cond) { pass++; console.log(`✔ ${name}`); }
  else { fail++; console.log(`✘ ${name} ${extra}`); }
};

async function j(method, path, token, body) {
  const h = { 'Content-Type': 'application/json' };
  if (token) h['X-Auth-Token'] = token;
  const r = await fetch(B + path, { method, headers: h, body: body ? JSON.stringify(body) : undefined });
  let d = null; try { d = await r.json(); } catch (e) {}
  return { status: r.status, code: d && d.code, data: d && d.data, message: d && d.message, raw: d };
}

(async () => {
  // 登录
  const user = (await j('POST', '/api/auth/login', null, { username: 'user', password: '123456' })).data;
  const shop = (await j('POST', '/api/auth/login', null, { username: 'shop', password: '123456' })).data;
  const addr = (await j('GET', '/api/addresses', user.token)).data[0];
  const mkOrder = async (pid, qty, remark) => {
    const r = await j('POST', '/api/orders', user.token, { addressId: addr.id, productId: pid, quantity: qty, remark });
    return r;
  };
  const pay = async (orderId) => {
    const c = (await j('POST', '/api/payments/create', user.token, { orderId })).data;
    await j('POST', `/api/payments/${c.payNo}/confirm`, user.token);
  };
  const applyRefund = (orderNo, lines) => j('POST', `/api/orders/${orderNo}/refund/apply`, user.token, lines ? { reason: '测试', lines } : { reason: '测试' });
  const auditRefund = (orderNo, approve) => j('POST', `/api/merchant/orders/${orderNo}/refund/audit`, shop.token, { approve });

  // ---- 场景 A：全额退款后再申请 → 二次打款 ----
  const sp = (await j('POST', '/api/merchant/products', shop.token, { name: '退款复测品', categoryId: 11, price: 39.9, stock: 20, unit: '盒' })).data;
  await j('PUT', `/api/merchant/products/${sp.id}/status?status=1`, shop.token); // 上架以便下单
  await sleep(10500);
  const o1 = (await mkOrder(sp.id, 1, '退款复测A')).data;
  await pay(o1.id);
  const a1 = await applyRefund(o1.orderNo);
  const au1 = await auditRefund(o1.orderNo, true); // 第一次退款通过 → REFUNDED
  const a2 = await applyRefund(o1.orderNo); // 再申请一次
  check('A. 全额退款后再次申请被拦截', a2.code !== 200, `(code=${a2.code}, msg=${a2.message})`);

  // ---- 场景 B：部分退款同商品重复退（退超数量）→ 多退 ----
  await sleep(10500);
  const o2 = (await mkOrder(sp.id, 1, '退款复测B')).data; // 1 件
  await pay(o2.id);
  const itemB = (await j('GET', `/api/orders/${o2.orderNo}`, user.token)).data.items[0];
  const b1 = await applyRefund(o2.orderNo, [{ orderItemId: itemB.id, quantity: 1 }]); // 退 1 件（已退全部）
  const bu1 = await auditRefund(o2.orderNo, true); // PARTIAL_REFUNDED
  const b2 = await applyRefund(o2.orderNo, [{ orderItemId: itemB.id, quantity: 1 }]); // 再退同 1 件 → 超退
  check('B. 部分退款同商品超额再退被拦截', b2.code !== 200, `(code=${b2.code}, msg=${b2.message})`);

  // ---- 场景 C：商品图路径穿越 ----
  const c1 = await j('POST', '/api/merchant/products', shop.token, { name: '穿越测试品', categoryId: 11, price: 19.9, stock: 5, unit: '盒', mainImage: '/products/../../package.json' });
  check('C. 含 .. 的 mainImage 被拒绝', c1.code !== 200, `(code=${c1.code}, msg=${c1.message})`);
  const c2 = await j('POST', '/api/merchant/products', shop.token, { name: '穿越测试品2', categoryId: 11, price: 19.9, stock: 5, unit: '盒', mainImage: '/products/../../../../etc/passwd' });
  check('C2. 绝对/多级穿越 mainImage 被拒绝', c2.code !== 200, `(code=${c2.code})`);

  // 清理自建商品
  try { await j('DELETE', `/api/merchant/products/${sp.id}`, shop.token); } catch (e) {}

  console.log(`\n=== 第五轮结果：通过 ${pass} / 失败 ${fail} ===`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('FATAL', e); process.exit(2); });
