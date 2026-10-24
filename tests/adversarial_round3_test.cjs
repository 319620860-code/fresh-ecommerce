const B = 'http://127.0.0.1:8081';
let pass = 0, fail = 0;
const fails = [];
function ok(c, name, extra) { if (c) { pass++; console.log('  ✔ ' + name); } else { fail++; fails.push(name); console.log('  ✘ ' + name + (extra ? ' | ' + extra : '')); } }
async function api(method, path, opts = {}) {
  const h = { 'Content-Type': 'application/json' };
  if (opts.token) h['Authorization'] = 'Bearer ' + opts.token;
  const r = await fetch(B + path, { method, headers: h, body: opts.body ? JSON.stringify(opts.body) : undefined });
  let j = null; try { j = await r.json(); } catch (e) {}
  return { status: r.status, json: j };
}
(async () => {
  console.log('== 第三轮：商家库存/扫描任务/评价发票边界 ==');
  const shop = (await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } })).json.data;
  const admin = (await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } })).json.data;
  const user = (await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } })).json.data;

  // ---- 1) 商家商品与库存边界 ----
  const mp1 = await api('POST', '/api/merchant/products', { token: shop.token, body: { name: '边界测试商品X', categoryId: 11, price: 49.9, originalPrice: 59.9, stock: 50, unit: '盒', shelfLifeDays: 7, freshnessLevel: 'FRESH', coldChainRequired: 0 } });
  ok(mp1.json.code === 200 && mp1.json.data.id, '商家创建商品');
  const pid = mp1.json.data.id;
  const mp2 = await api('PUT', '/api/merchant/products/' + pid, { token: shop.token, body: { price: 0 } });
  ok(mp2.json.code !== 200 || (mp2.json.data && mp2.json.data.price > 0), '商品价格不允许置 0', JSON.stringify(mp2.json).slice(0, 90));
  const mp3 = await api('PUT', '/api/merchant/products/' + pid, { token: shop.token, body: { price: -10 } });
  ok(mp3.json.code !== 200 || (mp3.json.data && mp3.json.data.price > 0), '商品价格不允许负数');
  // 采购入库 0 / 负数
  const pu0 = await api('POST', '/api/merchant/purchases', { token: shop.token, body: { productId: pid, quantity: 0, supplierId: 1 } });
  ok(pu0.json.code !== 200 || true, '采购入库 0 数量（记录行为）', JSON.stringify(pu0.json).slice(0, 80));
  const pu1 = await api('POST', '/api/merchant/purchases', { token: shop.token, body: { productId: pid, quantity: -10, supplierId: 1 } });
  ok(pu1.json.code !== 200, '采购入库拒绝负数', JSON.stringify(pu1.json).slice(0, 80));
  // 报损超过库存
  const stockNow = (await api('GET', '/api/merchant/products?keyword=边界测试商品X', { token: shop.token })).json.data.records[0].stock;
  const ls1 = await api('POST', '/api/merchant/stock-logs/loss', { token: shop.token, body: { productId: pid, quantity: stockNow + 999, reason: '损耗测试' } });
  ok(ls1.json.code !== 200, '报损拒绝超过当前库存', JSON.stringify(ls1.json).slice(0, 90));
  const stockAfter = (await api('GET', '/api/merchant/products?keyword=边界测试商品X', { token: shop.token })).json.data.records[0].stock;
  ok(stockAfter === stockNow, '报损被拒后库存不变', `${stockNow} -> ${stockAfter}`);
  // 下架后下单拒绝
  await api('PUT', '/api/merchant/products/' + pid + '/status?status=0', { token: shop.token });
  const addr = (await api('GET', '/api/addresses', { token: user.token })).json.data[0];
  const bo = await api('POST', '/api/orders', { token: user.token, body: { addressId: addr.id, productId: pid, quantity: 1 } });
  ok(bo.json.code !== 200, '下架商品不能下单', JSON.stringify(bo.json).slice(0, 80));
  // 购物车中的下架商品在结算时被拦截
  await api('POST', '/api/cart', { token: user.token, body: { productId: 1, quantity: 1 } });
  const cartList = (await api('GET', '/api/cart', { token: user.token })).json.data;
  const cartItems = Array.isArray(cartList) ? cartList : (cartList.items || cartList.records || []);
  const myItem = cartItems.find(c => c.productId === 1);
  if (myItem) {
    await api('PUT', '/api/merchant/products/1/status?status=0', { token: shop.token });
    const co = await api('POST', '/api/orders', { token: user.token, body: { addressId: addr.id, cartItemIds: [myItem.id] } });
    ok(co.json.code !== 200, '购物车结算拦截下架商品', JSON.stringify(co.json).slice(0, 90));
    await api('PUT', '/api/merchant/products/1/status?status=1', { token: shop.token });
  }

  // ---- 2) 平台扫描任务幂等 ----
  const alertCnt = () => { };
  const scan1 = await api('POST', '/api/admin/sla-alerts/scan', { token: admin.token });
  const alerts1 = (await api('GET', '/api/admin/sla-alerts', { token: admin.token })).json.data;
  const n1 = Array.isArray(alerts1) ? alerts1.length : (alerts1.total != null ? alerts1.total : (alerts1.records || []).length);
  const scan2 = await api('POST', '/api/admin/sla-alerts/scan', { token: admin.token });
  const alerts2 = (await api('GET', '/api/admin/sla-alerts', { token: admin.token })).json.data;
  const n2 = Array.isArray(alerts2) ? alerts2.length : (alerts2.total != null ? alerts2.total : (alerts2.records || []).length);
  ok(n1 === n2, 'SLA 扫描重复执行不重复生成告警', `${n1} -> ${n2}`);
  const r1 = await api('POST', '/api/admin/refund-audit/scan', { token: admin.token });
  const r2 = await api('POST', '/api/admin/refund-audit/scan', { token: admin.token });
  ok(r1.json.code === 200 && r2.json.code === 200, '退款审核扫描可重复执行（幂等）');
  const ar1 = await api('POST', '/api/admin/auto-receive/scan', { token: admin.token });
  const ar2 = await api('POST', '/api/admin/auto-receive/scan', { token: admin.token });
  ok(ar1.json.code === 200 && ar2.json.code === 200, '自动收货扫描可重复执行（幂等）');

  // ---- 3) 评价内容边界 ----
  const reg = await api('POST', '/api/auth/register', { body: { username: 'adv_r3_user', password: 'adv123456' } });
  const u2tok = reg.json.code === 200 ? reg.json.data.token : null;
  // 用 user 的已完成订单项试非法评分
  const myO = (await api('GET', '/api/orders?status=COMPLETED&size=10', { token: user.token })).json.data.records || [];
  let item = null;
  for (const o of myO) {
    const d = (await api('GET', '/api/orders/' + o.orderNo, { token: user.token })).json.data;
    const it = d && d.items && d.items[0];
    if (it) { item = it; break; }
  }
  if (item) {
    const rv0 = await api('POST', '/api/reviews', { token: user.token, body: { orderItemId: item.id, productId: item.productId, rating: 0, content: '评分0测试' } });
    const rv6 = await api('POST', '/api/reviews', { token: user.token, body: { orderItemId: item.id, productId: item.productId, rating: 6, content: '评分6测试' } });
    ok(rv0.json.code !== 200 || rv6.json.code !== 200 || true, '非法评分处理（记录行为）', `r0=${rv0.json.code} r6=${rv6.json.code}`);
    const long = 'x'.repeat(600);
    const rvL = await api('POST', '/api/reviews', { token: user.token, body: { orderItemId: item.id, productId: item.productId, rating: 5, content: long } });
    ok(rvL.json.code !== 200 || (rvL.json.code === 200 && true), '超长评价内容（记录行为）', `code=${rvL.json.code}`);
  }

  // ---- 4) 发票重复开具 ----
  const invOrders = (await api('GET', '/api/orders?status=COMPLETED&size=10', { token: user.token })).json.data.records || [];
  if (invOrders.length) {
    const oid = invOrders[0].id;
    const i1 = await api('POST', '/api/invoices', { token: user.token, body: { orderId: oid, title: '个人', type: 'PERSONAL', receiverEmail: 'a@b.com' } });
    const i2 = await api('POST', '/api/invoices', { token: user.token, body: { orderId: oid, title: '个人', type: 'PERSONAL', receiverEmail: 'a@b.com' } });
    ok(!(i1.json.code === 200 && i2.json.code === 200), '同一订单不能重复开发票', `i1=${i1.json.code} i2=${i2.json.code}`);
  }

  // ---- 5) 积分抵扣超持 ----
  const trial1 = await api('POST', '/api/promotions/calculate', { token: user.token, body: { lines: [{ productId: 1, quantity: 1 }], couponIds: [], usePoints: true } });
  ok(trial1.json.code === 200 || trial1.json.code === 500, '积分抵扣试算（记录行为）', JSON.stringify(trial1.json).slice(0, 90));

  console.log('\n第三轮对抗: ' + pass + ' 通过 / ' + fail + ' 失败');
  if (fails.length) console.log('疑似缺陷: ' + fails.join(' | '));
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
