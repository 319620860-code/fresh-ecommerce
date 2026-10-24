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
  console.log('== 资产/状态幂等性对抗测试（第二轮） ==');
  const u1 = (await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } })).json.data;
  const addr1 = (await api('GET', '/api/addresses', { token: u1.token })).json.data[0];
  const shop = (await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } })).json.data;
  const admin = (await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } })).json.data;

  // ---- 1) 支付单重复创建（幂等性） ----
  const o1 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: addr1.id, productId: 1, quantity: 1, remark: '幂等测试1' } });
  ok(o1.json.code === 200, '下单成功');
  const p1 = await api('POST', '/api/payments/create', { token: u1.token, body: { orderId: o1.json.data.id } });
  const p2 = await api('POST', '/api/payments/create', { token: u1.token, body: { orderId: o1.json.data.id } });
  const payNos = [p1.json.data && p1.json.data.payNo, p2.json.data && p2.json.data.payNo];
  ok(payNos[0] === payNos[1], '支付单重复创建幂等（同一支付单）', JSON.stringify(payNos));
  // 同订单已有支付单时再次确认旧单不会双花
  await api('POST', '/api/payments/' + payNos[0] + '/confirm', { token: u1.token });

  // ---- 2) 重复取消 / 重复确认 ----
  await new Promise(res => setTimeout(res, 10500)); // 下单 10s 频控
  const o2 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: addr1.id, productId: 7, quantity: 1, remark: '幂等测试2' } });
  const c1 = await api('POST', '/api/orders/' + o2.json.data.orderNo + '/cancel?reason=x', { token: u1.token });
  ok(c1.json.code === 200, '首次取消成功');
  const stockAfterCancel = (await api('GET', '/api/products/7')).json.data.stock;
  const c2 = await api('POST', '/api/orders/' + o2.json.data.orderNo + '/cancel?reason=x', { token: u1.token });
  ok(c2.json.code !== 200, '重复取消被拒绝', JSON.stringify(c2.json).slice(0, 80));
  const stockAfterCancel2 = (await api('GET', '/api/products/7')).json.data.stock;
  ok(stockAfterCancel === stockAfterCancel2, '重复取消不重复回补库存', `${stockAfterCancel} vs ${stockAfterCancel2}`);

  // ---- 3) 评价重复提交 ----
  // 找一个已完成订单的商品项（种子里有）
  const myO = (await api('GET', '/api/orders?status=COMPLETED&size=10', { token: u1.token })).json.data.records || [];
  let target = null;
  for (const o of myO) {
    const d = (await api('GET', '/api/orders/' + o.orderNo, { token: u1.token })).json.data;
    const it = d && d.items && d.items[0];
    if (it) { target = { orderItemId: it.id, productId: it.productId }; break; }
  }
  if (target) {
    const r1 = await api('POST', '/api/reviews', { token: u1.token, body: { orderItemId: target.orderItemId, productId: target.productId, rating: 5, content: '重复评价测试' } });
    const r2 = await api('POST', '/api/reviews', { token: u1.token, body: { orderItemId: target.orderItemId, productId: target.productId, rating: 1, content: '重复评价测试2' } });
    ok(!(r1.json.code === 200 && r2.json.code === 200), '同一订单项不能重复评价', `r1=${r1.json.code} r2=${r2.json.code}`);
    const revData = (await api('GET', '/api/reviews/product/' + target.productId)).json.data || [];
    const revs = Array.isArray(revData) ? revData : (revData.records || revData.list || []);
    const dup = revs.filter(x => x.orderItemId === target.orderItemId).length;
    ok(dup <= 1, '商品评价列表无重复订单项', `出现${dup}次`);
  } else { console.log('  - 无已完成订单项，跳过评价重复测试'); }

  // ---- 4) 商家提现重复审核 ----
  const funds = (await api('GET', '/api/merchant/funds', { token: shop.token })).json.data;
  const bal = funds.balance != null ? funds.balance : funds.available;
  // 申请一笔小额提现（可用余额范围内）
  const amt = Math.max(1, Math.floor(Number(bal) / 10));
  const w1 = await api('POST', '/api/merchant/funds/withdraw', { token: shop.token, body: { amount: amt } });
  ok(w1.json.code === 200, '商家申请提现成功', JSON.stringify(w1.json).slice(0, 80));
  const wlist = (await api('GET', '/api/merchant/funds/withdrawals', { token: shop.token })).json.data;
  const wrec = Array.isArray(wlist) ? wlist[0] : (wlist.records || [])[0];
  if (wrec && wrec.id != null) {
    const balBefore = (await api('GET', '/api/merchant/funds', { token: shop.token })).json.data;
    const a1 = await api('POST', '/api/admin/withdrawals/' + wrec.id + '/audit', { token: admin.token, body: { action: 'approve' } });
    ok(a1.json.code === 200, '管理员审核通过提现');
    const fundsAfter = (await api('GET', '/api/merchant/funds', { token: shop.token })).json.data;
    const a2 = await api('POST', '/api/admin/withdrawals/' + wrec.id + '/audit', { token: admin.token, body: { action: 'approve' } });
    const fundsAfter2 = (await api('GET', '/api/merchant/funds', { token: shop.token })).json.data;
    const jstr1 = JSON.stringify(fundsAfter), jstr2 = JSON.stringify(fundsAfter2);
    ok(a2.json.code !== 200 || jstr1 === jstr2, '重复审核不重复打款', `a2=${a2.json.code}`);
  } else { console.log('  - 未取到提现单，跳过重复审核测试'); }

  console.log('\n第二轮对抗: ' + pass + ' 通过 / ' + fail + ' 失败');
  if (fails.length) console.log('疑似缺陷: ' + fails.join(' | '));
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
