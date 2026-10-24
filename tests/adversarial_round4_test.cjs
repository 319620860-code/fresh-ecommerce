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
const sleep = (ms) => new Promise(r => setTimeout(r, ms));
(async () => {
  console.log('== 第四轮：状态机越级/越权/隔离/幽灵引用 ==');
  const user = (await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } })).json.data;
  const admin = (await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } })).json.data;
  const shop = (await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } })).json.data;
  // 第二消费者：短信注册（独立频控窗口）
  const P2 = '13700001111';
  const s2 = await api('POST', '/api/auth/sms/send', { body: { phone: P2, scene: 'LOGIN' } });
  const u2 = (await api('POST', '/api/auth/sms/login', { body: { phone: P2, code: s2.json.data.code } })).json.data;
  const a2 = await api('POST', '/api/addresses', { token: u2.token, body: { receiver: '对抗B', phone: P2, province: '四川省', city: '成都市', district: '高新区', detail: '对抗路 2 号', inColdZone: 1 } });
  const addr2 = a2.json.data;
  ok(addr2 > 0, 'u2 创建地址');
  const addr1 = (await api('GET', '/api/addresses', { token: user.token })).json.data[0];

  // ---- 1) 支付已取消订单（状态机越级） ----
  const o1 = await api('POST', '/api/orders', { token: user.token, body: { addressId: addr1.id, productId: 1, quantity: 1, remark: '状态机1' } });
  await api('POST', '/api/orders/' + o1.json.data.orderNo + '/cancel?reason=x', { token: user.token });
  const pay1 = await api('POST', '/api/payments/create', { token: user.token, body: { orderId: o1.json.data.id } });
  ok(pay1.json.code !== 200, '已取消订单不能创建支付单', JSON.stringify(pay1.json).slice(0, 90));
  const o1b = await api('POST', '/api/orders', { token: u2.token, body: { addressId: addr2, productId: 1, quantity: 1, remark: '状态机1b' } });
  const pay1b = await api('POST', '/api/payments/create', { token: u2.token, body: { orderId: o1b.json.data.id } });
  await api('POST', '/api/orders/' + o1b.json.data.orderNo + '/cancel?reason=x', { token: u2.token });
  const pay1c = await api('POST', '/api/payments/' + pay1b.json.data.payNo + '/confirm', { token: u2.token });
  ok(pay1c.json.code !== 200, '已取消订单的支付单不能确认', JSON.stringify(pay1c.json).slice(0, 90));

  // ---- 2) 发货后取消拒绝 ----
  await sleep(10500); // u2 下单 10s 频控
  const o2 = await api('POST', '/api/orders', { token: u2.token, body: { addressId: addr2, productId: 1, quantity: 1, remark: '状态机2' } });
  const pay2 = await api('POST', '/api/payments/create', { token: u2.token, body: { orderId: o2.json.data.id } });
  await api('POST', '/api/payments/' + pay2.json.data.payNo + '/confirm', { token: u2.token });
  const sh1 = await api('POST', '/api/orders/' + o2.json.data.orderNo + '/ship', { token: shop.token });
  ok(sh1.json.code === 200, '商家发货成功');
  const c2 = await api('POST', '/api/orders/' + o2.json.data.orderNo + '/cancel?reason=x', { token: u2.token });
  ok(c2.json.code !== 200, '已发货订单不能取消', JSON.stringify(c2.json).slice(0, 90));

  // ---- 3) 商家数据隔离：shop2 审核通过后只见自己的订单，且不能发他人的货 ----
  const merchants = (await api('GET', '/api/admin/merchants?auditStatus=PENDING', { token: admin.token })).json.data;
  const m2 = Array.isArray(merchants) ? merchants[0] : (merchants.records || []).find(m => true);
  if (m2 && m2.id != null) {
    const ap = await api('PUT', '/api/admin/merchants/' + m2.id + '/audit?action=approve&remark=ok', { token: admin.token });
    ok(ap.json.code === 200, '管理员通过 shop2 入驻审核');
    const shop2 = (await api('POST', '/api/auth/login', { body: { username: 'shop2', password: '123456' } })).json.data;
    const mo = (await api('GET', '/api/merchant/orders?size=50', { token: shop2.token })).json.data;
    const moTotal = mo.total != null ? mo.total : (mo.records || []).length;
    ok(moTotal === 0, 'shop2 只能看到自己的订单（隔离）', 'total=' + moTotal);
    const xship = await api('POST', '/api/orders/' + o2.json.data.orderNo + '/ship', { token: shop2.token });
    ok(xship.json.code !== 200, 'shop2 不能发货他人的订单', JSON.stringify(xship.json).slice(0, 90));
  } else { console.log('  - 无待审核商家，跳过隔离测试'); }

  // ---- 4) 地址越权：u2 改/删/设默认 user 的地址 ----
  const upX = await api('PUT', '/api/addresses/' + addr1.id, { token: u2.token, body: { receiver: '黑客', detail: '篡改' } });
  ok(upX.json.code !== 200, '他人不能修改我的地址', JSON.stringify(upX.json).slice(0, 80));
  const delX = await api('DELETE', '/api/addresses/' + addr1.id, { token: u2.token });
  ok(delX.json.code !== 200, '他人不能删除我的地址', JSON.stringify(delX.json).slice(0, 80));
  const defX = await api('PUT', '/api/addresses/' + addr1.id + '/default', { token: u2.token });
  ok(defX.json.code !== 200, '他人不能设我的默认地址', JSON.stringify(defX.json).slice(0, 80));
  const addrStill = (await api('GET', '/api/addresses', { token: user.token })).json.data.find(a => a.id === addr1.id);
  ok(addrStill && addrStill.receiver !== '黑客', '地址数据未被篡改');

  // ---- 5) 商品删除后的幽灵引用 ----
  await sleep(10500); // u2 下单 10s 频控
  const shopProd = await api('POST', '/api/merchant/products', { token: shop.token, body: { name: '幽灵引用测试品', categoryId: 11, price: 59.9, stock: 30, unit: '盒', shelfLifeDays: 5, freshnessLevel: 'FRESH' } });
  const gpid = shopProd.json.data.id;
  await api('PUT', '/api/merchant/products/' + gpid + '/status?status=1', { token: shop.token });
  const og = await api('POST', '/api/orders', { token: u2.token, body: { addressId: addr2, productId: gpid, quantity: 1, remark: '幽灵引用' } });
  ok(og.json.code === 200, '幽灵测试下单成功');
  const payg = await api('POST', '/api/payments/create', { token: u2.token, body: { orderId: og.json.data.id } });
  await api('POST', '/api/payments/' + payg.json.data.payNo + '/confirm', { token: u2.token });
  const del = await api('DELETE', '/api/merchant/products/' + gpid, { token: shop.token });
  ok(del.json.code === 200, '商家删除商品（含在途订单）');
  const odAfter = await api('GET', '/api/orders/' + og.json.data.orderNo, { token: u2.token });
  ok(odAfter.json.code === 200 && odAfter.json.data.items && odAfter.json.data.items[0].productName === '幽灵引用测试品', '删除商品后订单详情快照完好', JSON.stringify(odAfter.json).slice(0, 90));

  // ---- 6) 重复退款申请 ----
  const rf1 = await api('POST', '/api/orders/' + og.json.data.orderNo + '/refund/apply', { token: u2.token, body: { reason: '重复退款测试' } });
  ok(rf1.json.code === 200, '首次申请退款成功');
  const rf2 = await api('POST', '/api/orders/' + og.json.data.orderNo + '/refund/apply', { token: u2.token, body: { reason: '重复退款测试' } });
  ok(rf2.json.code !== 200, '重复申请退款被拒绝', JSON.stringify(rf2.json).slice(0, 90));

  console.log('\n第四轮对抗: ' + pass + ' 通过 / ' + fail + ' 失败');
  if (fails.length) console.log('疑似缺陷: ' + fails.join(' | '));
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
