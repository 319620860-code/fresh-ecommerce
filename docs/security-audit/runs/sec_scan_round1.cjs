'use strict';
/**
 * 安全体检探针（隔离实例 :3321，PERSIST=0）：
 * A 越权/IDOR、B 金额篡改、C 并发竞态、E 认证。判据只看 body.code 与读回副作用。
 * 数据前缀：sec_（本轮专用），末尾自清理（取消订单）。
 */
const http = require('http');

const PORT = Number(process.argv[2] || 3321);
let PASS = 0, FAIL = 0;
const failures = [];

function api(method, p, body, token) {
  const data = body ? JSON.stringify(body) : null;
  return new Promise((resolve) => {
    const headers = { 'Content-Type': 'application/json' };
    if (data) headers['Content-Length'] = Buffer.byteLength(data);
    if (token) headers.Authorization = 'Bearer ' + token;
    const r = http.request({ hostname: '127.0.0.1', port: PORT, path: '/api' + p, method, headers, timeout: 30000 }, (res) => {
      const c = [];
      res.on('data', (d) => c.push(d));
      res.on('end', () => {
        let j = null;
        try { j = JSON.parse(Buffer.concat(c).toString('utf8')); } catch (e) { }
        resolve({ status: res.statusCode, json: j });
      });
    });
    r.on('error', () => resolve({ status: 'ERR', json: null }));
    r.end(data);
  });
}

const ok = (name, cond, detail) => {
  if (cond) { PASS++; console.log('PASS ' + name); }
  else { FAIL++; failures.push(name); console.log('FAIL ' + name + '  ' + (detail || '')); }
};

(async () => {
  const login = async (u) => (await api('POST', '/auth/login', { username: u, password: '12345' + '6' })).json.data.token;
  const u1 = await login('user');
  const u2 = await login('user02');
  const shop1 = await login('shop');
  const shop2 = await login('shop2');
  const admin = await login('admin');

  const al1 = (await api('GET', '/addresses', null, u1)).json.data || [];
  const addr1 = al1[0];
  let al2 = (await api('GET', '/addresses', null, u2)).json.data || [];
  if (!al2.length) {
    await api('POST', '/addresses', { receiver: 'sec_二号', phone: '13711112222', province: '四川省', city: '成都市', district: '武侯区', detail: 'sec_测试地址', isDefault: 1 }, u2);
    al2 = (await api('GET', '/addresses', null, u2)).json.data || [];
  }
  const addr2 = al2[0];
  console.log('夹具: u1=%s u2=%s addr1=%s addr2=%s', !!u1, !!u2, !!addr1, !!addr2);

  // ---------- A 越权 ----------
  const o1 = await api('POST', '/orders', { addressId: addr1.id, productId: 9, quantity: 1, remark: 'sec_订单' }, u1);
  const order = o1.json.data || {};
  console.log('建单: code=%s orderNo=%s', o1.json.code, order.orderNo);

  const readOther = await api('GET', '/orders/' + order.orderNo, null, u2);
  ok('他人订单不可读（IDOR）', readOther.json.code !== 200, 'code=' + readOther.json.code);

  const cancelOther = await api('POST', `/orders/${order.orderNo}/cancel`, { reason: 'sec_越权' }, u2);
  ok('他人订单不可取消（IDOR）', cancelOther.json.code !== 200, 'code=' + cancelOther.json.code);

  const payOther = await api('POST', '/payments/create', { orderId: order.id, channel: 'WECHAT' }, u2);
  ok('他人订单不可创建支付（IDOR）', payOther.json.code !== 200, 'code=' + payOther.json.code);

  const myPay = await api('POST', '/payments/create', { orderId: order.id, channel: 'WECHAT' }, u1);
  const payNo = myPay.json.data && myPay.json.data.payNo;
  const confirmOther = payNo ? await api('POST', `/payments/${payNo}/confirm`, null, u2) : { json: {} };
  ok('他人支付单不可确认（IDOR）', confirmOther.json.code !== 200, 'code=' + confirmOther.json.code);
  const readPayOther = payNo ? await api('GET', `/payments/${payNo}`, null, u2) : { json: {} };
  ok('他人支付单不可读（IDOR）', readPayOther.json.code !== 200, 'code=' + readPayOther.json.code);

  // 商家越权：shop2 操作 shop1 的订单
  const shipBy2 = await api('POST', `/orders/${order.orderNo}/ship`, null, shop2);
  ok('异商家不可发货（IDOR）', shipBy2.json.code !== 200, 'code=' + shipBy2.json.code);
  const pickingBy2 = await api('POST', `/orders/${order.orderNo}/picking`, null, shop2);
  ok('异商家不可拣货（IDOR）', pickingBy2.json.code !== 200, 'code=' + pickingBy2.json.code);

  // 角色越权：普通用户打管理端
  for (const p of ['/admin/overview', '/admin/users', '/admin/withdrawals', '/admin/card-keys/batches']) {
    const r = await api('GET', p, null, u1);
    ok(`普通用户不可访问 ${p}`, r.json.code !== 200, 'code=' + r.json.code);
  }

  // 未登录访问受保护端点
  for (const p of ['/orders', '/addresses', '/merchant/orders', '/admin/overview']) {
    const r = await api('GET', p, null, null);
    ok(`匿名不可访问 ${p}`, r.json.code !== 200 || r.status === 401, 'status=' + r.status + ' code=' + r.json.code);
  }
  // 伪造 token
  const forged = await api('GET', '/orders', null, 'eyJhbGciOiJIUzI1NiJ9.eyJ1c2VySWQiOjEsInJvbGUiOiJBRE1JTiJ9.fake');
  ok('伪造 JWT 被拒', forged.json.code !== 200 || forged.status === 401, 'status=' + forged.status + ' code=' + forged.json.code);

  // ---------- B 金额篡改 ----------
  await new Promise((r) => setTimeout(r, 11000)); // 下单频控：同一用户 10 秒 1 单
  const tamper = await api('POST', '/orders', {
    addressId: addr1.id, productId: 9, quantity: 1, remark: 'sec_篡改',
    price: 0.01, totalAmount: 0.01, payAmount: 0.01, freightAmount: 0, discountAmount: 999
  }, u1);
  const tampered = tamper.json.data || {};
  console.log('篡改建单: code=%s msg=%s', tamper.json.code, tamper.json.message || '');
  const prod = (await api('GET', '/products/9')).json.data || {};
  const floorPrice = Number(prod.price || 0) * 0.5; // 会员折扣最低 5 折，低于它说明入参被打穿
  ok('下单金额不可篡改', tamper.json.code === 200 ? Number(tampered.payAmount) >= floorPrice : true,
    `payAmount=${tampered.payAmount} 商品价=${prod.price} 下限=${floorPrice.toFixed(2)}`);

  // 支付创建带金额：应忽略，按订单应付
  const payTamper = await api('POST', '/payments/create', { orderId: tamper.json.data.id, channel: 'WECHAT', amount: 0.01, payAmount: 0.01 }, u1);
  ok('支付金额不可篡改', payTamper.json.code !== 200 || Number(payTamper.json.data.amount) === Number(tampered.payAmount),
    `amount=${payTamper.json.data && payTamper.json.data.amount}`);

  // 部分退款超额：申请 > 实付
  await api('POST', `/payments/${payTamper.json.data.payNo}/confirm`, null, u1);
  const over = await api('POST', `/orders/${tamper.json.data.orderNo}/refund/partial`, { amount: 99999, reason: 'sec_超额' }, u1);
  ok('部分退款超额被拒/封顶', over.json.code !== 200, 'code=' + over.json.code + ' ' + (over.json.message || ''));

  // ---------- C 并发竞态 ----------
  // C1 库存并发：库存=1 的商品，两个用户并发下单
  const products = (await api('GET', '/products?page=1&size=50')).json.data;
  const rows = (products && (products.records || products.list || products.rows)) || [];
  const scarce = rows.filter((p) => p.stock === 1)[0];
  if (scarce) {
    const [a, b] = await Promise.all([
      api('POST', '/orders', { addressId: addr1.id, productId: scarce.id, quantity: 1, remark: 'sec_并发1' }, u1),
      api('POST', '/orders', { addressId: addr2.id, productId: scarce.id, quantity: 1, remark: 'sec_并发2' }, u2)
    ]);
    const succ = [a, b].filter((x) => x.json.code === 200).length;
    ok('库存 1 并发下单不超卖', succ <= 1, `成功 ${succ} 单`);
  } else {
    console.log('SKIP 库存并发（无 stock=1 商品）');
  }

  // C2 卡密并发兑换
  const b = await api('POST', '/admin/card-keys/batches', {
    batchNo: 'SEC' + Date.now(), name: 'sec_卡密并发', benefitType: 'POINTS', benefitValue: 5, total: 1, validDays: 7
  }, admin);
  const bid = b.json.data && (b.json.data.id || b.json.data.batchId);
  const codes = await api('GET', `/admin/card-keys/codes?batchId=${bid}&page=1&size=5`, null, admin);
  const cl = codes.json.data || {};
  const codeList = cl.records || cl.rows || cl.list || cl;
  const codeRow = (Array.isArray(codeList) ? codeList : []).find((x) => x.status === 'UNUSED' && (!bid || x.batchId === bid));
  if (codeRow && codeRow.code) {
    const [r1, r2] = await Promise.all([
      api('POST', '/card-keys/redeem', { code: codeRow.code }, u1),
      api('POST', '/card-keys/redeem', { code: codeRow.code }, u2)
    ]);
    ok('卡密并发兑换只成功一次', [r1, r2].filter((x) => x.json.code === 200).length === 1,
      `u1=${r1.json.code}:${r1.json.message} u2=${r2.json.code}:${r2.json.message}`);
  } else {
    console.log('SKIP 卡密并发（未取到 code）');
  }

  // 清理：取消本轮订单
  for (const no of [order.orderNo, tampered.orderNo]) {
    if (no) await api('POST', `/orders/${no}/cancel`, { reason: 'sec_清理' }, u1);
  }

  console.log(`\n结果: PASS=${PASS} FAIL=${FAIL}`);
  if (failures.length) console.log('失败项: ' + failures.join(' | '));
})();
