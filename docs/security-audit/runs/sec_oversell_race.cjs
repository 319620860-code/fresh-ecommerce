'use strict';
/** 超卖竞态探针：把商品库存压到 1，两个用户并发下单，只能成功一单；结束恢复库存并取消订单。 */
const http = require('http');
const PORT = Number(process.argv[2] || 3321);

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

(async () => {
  const login = async (u) => (await api('POST', '/auth/login', { username: u, password: '12345' + '6' })).json.data.token;
  const u1 = await login('user');
  const u2 = await login('user01');
  const shop = await login('shop');

  const pid = 9;
  const before = (await api('GET', `/products/${pid}`)).json.data || {};
  const originStock = Number(before.stock);
  const me = (await api('GET', '/merchant/products?page=1&size=100', null, shop)).json.data || {};
  const mine = (me.records || me.list || me.rows || []).find((p) => Number(p.id) === pid);
  console.log('商品 %s 原库存=%s 本店可见=%s', pid, originStock, !!mine);

  const setStock = (v) => api('PUT', `/merchant/products/${pid}`, {
    name: mine.name, price: mine.price, stock: v, categoryId: mine.categoryId,
    freshnessLevel: mine.freshnessLevel, description: mine.description || ''
  }, shop);

  const set = await setStock(1);
  console.log('压库存到 1: code=%s %s', set.json.code, set.json.message || '');
  const now = (await api('GET', `/products/${pid}`)).json.data.stock;
  console.log('读回库存=%s', now);

  const a1 = (await api('GET', '/addresses', null, u1)).json.data[0];
  let a2 = (await api('GET', '/addresses', null, u2)).json.data || [];
  if (!a2.length) {
    await api('POST', '/addresses', { receiver: 'sec_二号', phone: '13711112222', province: '四川省', city: '成都市', district: '武侯区', detail: 'sec_超卖地址', isDefault: 1 }, u2);
    a2 = (await api('GET', '/addresses', null, u2)).json.data;
  }

  const [r1, r2] = await Promise.all([
    api('POST', '/orders', { addressId: a1.id, productId: pid, quantity: 1, remark: 'sec_超卖1' }, u1),
    api('POST', '/orders', { addressId: a2[0].id, productId: pid, quantity: 1, remark: 'sec_超卖2' }, u2)
  ]);
  const succ = [r1, r2].filter((x) => x.json.code === 200);
  const left = (await api('GET', `/products/${pid}`)).json.data.stock;
  console.log('并发结果: u1=%s(%s) u2=%s(%s) 成功=%d 剩余库存=%s',
    r1.json.code, r1.json.message || '', r2.json.code, r2.json.message || '', succ.length, left);
  const oversold = succ.length > 1 || left < 0;
  console.log(oversold ? 'FAIL 超卖竞态（成功 %d 单 / 库存 %s）' : 'PASS 无超卖（成功 %d 单 / 库存 %s）', succ.length, left);

  // 清理：取消成功订单 + 恢复原库存
  for (const r of succ) {
    const no = r.json.data && r.json.data.orderNo;
    if (no) await api('POST', `/orders/${no}/cancel`, { reason: 'sec_清理' }, r === r1 ? u1 : u2);
  }
  const restore = await setStock(originStock);
  console.log('恢复库存=%s: code=%s 读回=%s', originStock, restore.json.code,
    (await api('GET', `/products/${pid}`)).json.data.stock);
})();
