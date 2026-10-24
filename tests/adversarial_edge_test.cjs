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
  console.log('== 交易链路边界对抗测试 ==');
  // 两个消费者 + 商家 + 管理员
  const u1 = (await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } })).json.data;
  // 注册接口按契约只返回新用户 id（与 Spring 一致，不直接下发 token），因此注册后再登录拿 token
  await api('POST', '/api/auth/register', { body: { username: 'adv_user1', password: 'adv123456', nickname: '对抗测试A' } });
  const u2 = (await api('POST', '/api/auth/login', { body: { username: 'adv_user1', password: 'adv123456' } })).json.data;
  const shop = (await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } })).json.data;
  const admin = (await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } })).json.data;
  ok(!!u1.token && !!u2.token && !!shop.token && !!admin.token, '四角色登录就绪');
  const addr1 = (await api('GET', '/api/addresses', { token: u1.token })).json.data[0];

  // ---- 1) 购物车边界 ----
  const c1 = await api('POST', '/api/cart', { token: u1.token, body: { productId: 999, quantity: 1 } });
  ok(c1.json.code !== 200, '购物车拒绝不存在商品', JSON.stringify(c1.json).slice(0, 80));
  // 数量 0/负数：两端契约均为“纠正为 1”，断言重点是不能落库为 0 或负数
  const cartQty = async () => {
    const r = (await api('GET', '/api/cart', { token: u1.token })).json.data || [];
    const it = (Array.isArray(r) ? r : r.items || []).find((x) => x.productId === 1);
    return it ? it.quantity : null;
  };
  await api('POST', '/api/cart', { token: u1.token, body: { productId: 1, quantity: 0 } });
  ok((await cartQty()) >= 1, '购物车 0 数量被纠正为 1（不落库为 0）');
  await api('POST', '/api/cart', { token: u1.token, body: { productId: 1, quantity: -5 } });
  ok((await cartQty()) >= 1, '购物车负数量被纠正为 1（不落库为负）');
  // 超库存：要么拒绝，要么封顶到库存，绝不允许超过库存
  const stockOf1 = (await api('GET', '/api/products/1')).json.data.stock;
  await api('POST', '/api/cart', { token: u1.token, body: { productId: 1, quantity: 999999 } });
  ok((await cartQty()) <= stockOf1, '购物车超库存被拒绝或封顶（不超库存）', `qty=${await cartQty()} stock=${stockOf1}`);
  const c5 = await api('POST', '/api/cart', { body: { productId: 1, quantity: 1 } });
  ok(c5.json.code !== 200, '未登录不能加购物车');

  // ---- 2) 订单边界 ----
  const o1 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: addr1.id, productId: 1, quantity: 0 } });
  // 契约：0 数量被纠正为 1（Spring 同口径）；断言不能生成 0/负数数量的订单
  ok(o1.json.code !== 200 || (o1.json.data && o1.json.data.items && o1.json.data.items.every((i) => i.quantity >= 1)), '下单不产生 0 数量订单');
  const o2 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: addr1.id, productId: 1, quantity: -3 } });
  // 契约：负数量同 0 数量一样纠正为 1；断言重点是绝不产生负数数量的订单
  ok(o2.json.code !== 200 || (o2.json.data && o2.json.data.items && o2.json.data.items.every((i) => i.quantity >= 1)), '下单不产生负数量订单');
  await new Promise((r) => setTimeout(r, 10500)); // 等过下单 10 秒频控
  const o3 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: addr1.id, productId: 1, quantity: 99999 } });
  ok(o3.json.code !== 200, '下单拒绝超库存', JSON.stringify(o3.json).slice(0, 80));
  const o4 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: 99999, productId: 1, quantity: 1 } });
  ok(o4.json.code !== 200, '下单拒绝不存在的地址');
  // 越权：u2 取消 u1 的订单
  // 用 39.9 元商品：9.9 元菠菜会员折后低于 29 元起送价会被平台规则拒绝（非缺陷）
  const o5 = await api('POST', '/api/orders', { token: u1.token, body: { addressId: addr1.id, productId: 1, quantity: 1, remark: '越权测试单' } });
  ok(o5.json.code === 200, '正常下单成功');
  const orderNo = o5.json.data.orderNo;
  const o6 = await api('POST', '/api/orders/' + orderNo + '/cancel?reason=越权', { token: u2.token });
  ok(o6.json.code !== 200, '他人不能取消我的订单', JSON.stringify(o6.json).slice(0, 80));
  const o7 = await api('GET', '/api/orders/' + orderNo, { token: u2.token });
  ok(o7.json.code !== 200 || o7.json.data == null, '他人不能查看我的订单详情', JSON.stringify(o7.json).slice(0, 80));

  // ---- 3) 支付边界 ----
  const pay1 = await api('POST', '/api/payments/create', { token: u1.token, body: { orderId: o5.json.data.id } });
  const payNo = pay1.json.data && pay1.json.data.payNo;
  ok(!!payNo, '创建支付单');
  const pay2 = await api('POST', '/api/payments/' + payNo + '/confirm', { token: u2.token });
  ok(pay2.json.code !== 200, '他人不能确认我的支付单', JSON.stringify(pay2.json).slice(0, 80));
  const pay3 = await api('POST', '/api/payments/create', { token: u1.token, body: { orderId: 999999 } });
  ok(pay3.json.code !== 200, '拒绝为不存在的订单创建支付单');
  // 重复取消已支付订单
  const pay4 = await api('POST', '/api/payments/' + payNo + '/confirm', { token: u1.token });
  ok(pay4.json.code === 200, '本人确认支付成功');
  const pay5 = await api('POST', '/api/orders/' + orderNo + '/cancel?reason=test', { token: u1.token });
  ok(pay5.json.code !== 200, '已支付订单不能直接取消', JSON.stringify(pay5.json).slice(0, 80));

  // ---- 4) 优惠券边界 ----
  const cl = await api('GET', '/api/coupons/claimable', { token: u2.token });
  const tpl = cl.json.data && cl.json.data[0];
  let couponDefect = '';
  if (tpl) {
    const cc1 = await api('POST', '/api/coupons/claim', { token: u2.token, body: { templateId: tpl.id } });
    const cc2 = await api('POST', '/api/coupons/claim', { token: u2.token, body: { templateId: tpl.id } });
    const limited = (tpl.limitPerUser || tpl.limit_per_user || 1);
    const mineAfter = (await api('GET', '/api/coupons/my', { token: u2.token })).json.data || [];
    const mineCnt = mineAfter.filter(c => c.templateId === tpl.id || (c.name && c.name === tpl.name)).length;
    ok(mineCnt <= limited, '优惠券限领数量约束生效', `领取${mineCnt}次/限${limited}`);
  } else { console.log('  - 无可领券模板，跳过限领测试'); }

  // ---- 5) 秒杀边界 ----
  const sk = (await api('GET', '/api/seckills')).json.data;
  const ended = sk.find(s => new Date(s.endTime) < new Date());
  const active = sk.find(s => new Date(s.startTime) <= new Date() && new Date(s.endTime) >= new Date());
  if (ended) {
    const k1 = await api('POST', '/api/seckills/' + ended.id + '/kill?addressId=' + addr1.id, { token: u2.token });
    ok(k1.json.code !== 200, '已结束秒杀不能抢购', JSON.stringify(k1.json).slice(0, 80));
  }
  if (active) {
    // 连抢超过限购
    let limitHit = false;
    for (let i = 0; i < 5; i++) {
      const k = await api('POST', '/api/seckills/' + active.id + '/kill?addressId=' + addr1.id, { token: u2.token });
      if (k.json.code !== 200) { limitHit = true; break; }
    }
    ok(limitHit, '秒杀限购/库存约束生效（连抢被拦）');
  }

  // ---- 6) 评价边界 ----
  // u2 评价不属于自己的订单商品
  const myOrders = (await api('GET', '/api/orders?size=5', { token: u1.token })).json.data.records || [];
  let itemOfU1 = null;
  for (const o of myOrders) {
    const d = (await api('GET', '/api/orders/' + o.orderNo, { token: u1.token })).json.data;
    const it = d && d.items && d.items[0];
    if (it && o.status === 'COMPLETED') { itemOfU1 = it; break; }
  }
  if (itemOfU1) {
    const r1 = await api('POST', '/api/reviews', { token: u2.token, body: { orderItemId: itemOfU1.id, rating: 5, content: '越权评价测试' } });
    ok(r1.json.code !== 200, '不能评价他人的订单商品', JSON.stringify(r1.json).slice(0, 80));
  } else { console.log('  - u1 无已完成订单商品，跳过越权评价'); }

  // ---- 7) 商家提现边界 ----
  const f1 = await api('POST', '/api/merchant/funds/withdraw', { token: shop.token, body: { amount: 99999999 } });
  ok(f1.json.code !== 200, '提现拒绝超额', JSON.stringify(f1.json).slice(0, 80));
  const f2 = await api('POST', '/api/merchant/funds/withdraw', { token: shop.token, body: { amount: -100 } });
  ok(f2.json.code !== 200, '提现拒绝负数');
  const f3 = await api('POST', '/api/merchant/funds/withdraw', { token: u1.token, body: { amount: 10 } });
  ok(f3.json.code !== 200, '消费者不能调用商家提现', JSON.stringify(f3.json).slice(0, 80));

  // ---- 8) 管理端越权 ----
  const a1 = await api('POST', '/api/admin/withdrawals/1/audit', { token: shop.token, body: { action: 'approve' } });
  ok(a1.json.code !== 200, '商家不能审核提现');
  const a2 = await api('PUT', '/api/admin/users/3/status?status=0', { token: u1.token });
  ok(a2.json.code !== 200, '消费者不能封禁用户');

  console.log('\n对抗测试: ' + pass + ' 通过 / ' + fail + ' 失败');
  if (fails.length) console.log('疑似缺陷: ' + fails.join(' | '));
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
