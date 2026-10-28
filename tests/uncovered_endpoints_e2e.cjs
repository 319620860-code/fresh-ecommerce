'use strict';
/**
 * 存量体检报告的「未覆盖接口」补齐回归（对运行中的 mock 执行，需 PERSIST=0 全新种子实例）。
 * 覆盖地址/购物车/通知/供应商/采购入库/库存预警/商家订单/评价/发票/管理端审核/SLA/短信确认/配送地图。
 * 用法: node tests/uncovered_endpoints_e2e.cjs [baseUrl]
 */
const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3121';

let PASS = 0;
let FAIL = 0;
const failures = [];

function ok(cond, name, extra = '') {
  if (cond) { PASS++; console.log(`  ✔ ${name}`); }
  else { FAIL++; failures.push(name); console.log(`  ✘ ${name} ${extra}`); }
}

async function api(method, path, { body, token } = {}) {
  const h = {};
  if (token) h.Authorization = `Bearer ${token}`;
  let payload;
  if (body !== undefined) {
    payload = JSON.stringify(body);
    h['Content-Type'] = 'application/json';
  }
  const res = await fetch(BASE + path, { method, headers: h, body: payload });
  let json = null;
  try { json = await res.json(); } catch { /* ignore */ }
  return { status: res.status, json };
}

const section = (name) => console.log(`\n== ${name} ==`);
const uniq = () => `${Date.now()}${Math.floor(Math.random() * 1000)}`;

(async () => {
  const userLogin = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
  const shopLogin = await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } });
  const adminLogin = await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } });
  const userToken = userLogin.json?.data?.token;
  const shopToken = shopLogin.json?.data?.token;
  const adminToken = adminLogin.json?.data?.token;
  const userId = userLogin.json?.data?.user?.id;
  if (!userToken || !shopToken || !adminToken) {
    console.error('三种角色登录失败，终止');
    process.exit(1);
  }

  section('短信确认登录');
  {
    const send = await api('POST', '/api/auth/sms/send', { body: { phone: '13800000003', scene: 'LOGIN' } });
    ok(send.json?.code === 200 && /^\d{6}$/.test(send.json?.data?.code), '下发登录验证码');
    const confirm = await api('POST', '/api/auth/sms/login/confirm', {
      body: { phone: '13800000003', code: send.json?.data?.code, userId }
    });
    ok(confirm.json?.code === 200 && !!confirm.json?.data?.token, 'POST /auth/sms/login/confirm 换发令牌');
    ok(confirm.json?.data?.user?.id === userId, '确认登录返回同一账号');
  }

  section('地址管理');
  const addrIds = [];
  {
    const list = await api('GET', '/api/addresses', { token: userToken });
    const rows = list.json?.data || [];
    ok(list.json?.code === 200 && rows.length >= 3, '地址列表', `count=${rows.length}`);
    addrIds.push(...rows.map((a) => a.id));

    const upd = await api('PUT', `/api/addresses/${addrIds[0]}`, {
      token: userToken,
      body: { receiver: 'E2E张三', detail: '科华北路 88 号 E2E' }
    });
    ok(upd.json?.code === 200, 'PUT /addresses/{id} 更新地址');
    const after = await api('GET', '/api/addresses', { token: userToken });
    const edited = (after.json?.data || []).find((a) => a.id === addrIds[0]);
    ok(edited?.receiver === 'E2E张三' && edited?.detail.includes('E2E'), '地址更新已落库');

    const defaultAddrId = addrIds[1];
    const def = await api('PUT', `/api/addresses/${defaultAddrId}/default`, { token: userToken });
    ok(def.json?.code === 200, 'PUT /addresses/{id}/default 设默认');
    const afterDef = await api('GET', '/api/addresses', { token: userToken });
    const target = (afterDef.json?.data || []).find((a) => a.id === addrIds[1]);
    const old = (afterDef.json?.data || []).find((a) => a.id === addrIds[0]);
    ok(target?.isDefault === 1 && old?.isDefault === 0, '默认地址互斥切换');

    const created = await api('POST', '/api/addresses', {
      token: userToken,
      body: { receiver: 'E2E临时', phone: '13900001111', province: '四川省', city: '成都市', district: '武侯区', detail: 'E2E 路 1 号' }
    });
    ok(created.json?.code === 200 && created.json?.data > 0, '创建临时地址（用于删除）', `id=${created.json?.data}`);
    const del = await api('DELETE', `/api/addresses/${created.json?.data}`, { token: userToken });
    ok(del.json?.code === 200, 'DELETE /addresses/{id} 删除地址');
    const finalList = await api('GET', '/api/addresses', { token: userToken });
    ok(!(finalList.json?.data || []).some((a) => a.id === created.json?.data), '删除后地址不再返回');
  }

  section('购物车商品级操作');
  {
    const cart = await api('GET', '/api/cart', { token: userToken });
    const item = (cart.json?.data || [])[0];
    ok(cart.json?.code === 200 && !!item, '购物车有种子条目', `count=${(cart.json?.data || []).length}`);
    const put = await api('PUT', `/api/cart/${item.id}`, { token: userToken, body: { quantity: 2 } });
    ok(put.json?.code === 200, 'PUT /cart/{id} 修改数量');
    const after = await api('GET', '/api/cart', { token: userToken });
    ok((after.json?.data || []).find((c) => c.id === item.id)?.quantity === 2, '数量已更新为 2');
    const del = await api('DELETE', `/api/cart/${item.id}`, { token: userToken });
    ok(del.json?.code === 200, 'DELETE /cart/{id} 删除条目');
    const final = await api('GET', '/api/cart', { token: userToken });
    ok(!(final.json?.data || []).some((c) => c.id === item.id), '删除后购物车不再返回该条目');
  }

  section('通知已读');
  {
    const unreadBefore = await api('GET', '/api/notifications?unreadOnly=true', { token: userToken });
    const notify = (unreadBefore.json?.data || [])[0];
    ok(unreadBefore.json?.code === 200 && !!notify, '存在未读通知', `count=${(unreadBefore.json?.data || []).length}`);
    const beforeCount = (await api('GET', '/api/notifications/unread-count', { token: userToken })).json?.data;
    const read = await api('PUT', `/api/notifications/${notify.id}/read`, { token: userToken });
    ok(read.json?.code === 200, 'PUT /notifications/{id}/read 标记已读');
    const unreadAfter = await api('GET', '/api/notifications?unreadOnly=true', { token: userToken });
    const afterCount = (await api('GET', '/api/notifications/unread-count', { token: userToken })).json?.data;
    ok(!(unreadAfter.json?.data || []).some((n) => n.id === notify.id) && afterCount === beforeCount - 1, '未读数减 1', `${beforeCount}→${afterCount}`);

    const shopNotifies = await api('GET', '/api/merchant/notifications?limit=20', { token: shopToken });
    const shopUnread = (shopNotifies.json?.data || []).find((n) => n.readFlag === 0);
    ok(shopNotifies.json?.code === 200 && !!shopUnread, '商家通知存在未读项');
    const shopRead = await api('PUT', `/api/merchant/notifications/${shopUnread.id}/read`, { token: shopToken });
    ok(shopRead.json?.code === 200, 'PUT /merchant/notifications/{id}/read 商家标记已读');
    const shopAfter = await api('GET', '/api/merchant/notifications?limit=20', { token: shopToken });
    ok((shopAfter.json?.data || []).find((n) => n.id === shopUnread.id)?.readFlag === 1, '商家通知已读状态落库');
  }

  section('供应商管理');
  {
    const name = `E2E供应商${uniq()}`;
    const created = await api('POST', '/api/merchant/suppliers', {
      token: shopToken,
      body: { name, contact: '李四', phone: '13900002222', remark: 'e2e' }
    });
    const sid = created.json?.data?.id;
    ok(created.json?.code === 200 && sid > 0, 'POST /merchant/suppliers 新建供应商', `id=${sid}`);
    const upd = await api('PUT', `/api/merchant/suppliers/${sid}`, {
      token: shopToken,
      body: { name, contact: '王五', phone: '13900003333', remark: 'e2e-updated' }
    });
    ok(upd.json?.code === 200 && upd.json?.data?.contact === '王五', 'PUT /merchant/suppliers/{id} 更新供应商');
    const del = await api('DELETE', `/api/merchant/suppliers/${sid}`, { token: shopToken });
    ok(del.json?.code === 200, 'DELETE /merchant/suppliers/{id} 删除供应商');
    const page = await api('GET', '/api/merchant/suppliers/page?page=1&size=100', { token: shopToken });
    ok(!(page.json?.data?.records || []).some((s) => s.id === sid), '删除后供应商列表不再返回');
  }

  section('采购收货');
  {
    const products = await api('GET', '/api/merchant/products?page=1&size=50', { token: shopToken });
    const product = (products.json?.data?.records || [])[0];
    ok(products.json?.code === 200 && !!product, '商家商品可用于采购', product?.name || '');
    const created = await api('POST', '/api/merchant/purchases', {
      token: shopToken,
      body: {
        productId: product.id, quantity: 1, supplierId: 1, unitPrice: 5.5,
        batchNo: `E2E${uniq()}`, producedAt: '2026-10-20', expiresAt: '2026-11-20', remark: 'e2e'
      }
    });
    const pid = created.json?.data?.id;
    ok(created.json?.code === 200 && created.json?.data?.status === 'PENDING', '创建待入库采购单', `id=${pid}`);
    const upd = await api('PUT', `/api/merchant/purchases/${pid}`, {
      token: shopToken,
      body: { supplierId: null, unitPrice: 6 }
    });
    ok(upd.json?.code === 200 && upd.json?.data?.supplierId === null && upd.json?.data?.unitPrice === 6,
      'PUT /merchant/purchases/{id} 修改待入库单供应商/单价');
    const receive = await api('POST', `/api/merchant/purchases/${pid}/receive`, { token: shopToken });
    ok(receive.json?.code === 200 && receive.json?.data?.status === 'STOCKED', 'POST /merchant/purchases/{id}/receive 收货入库');
    const list = await api('GET', '/api/merchant/purchases?page=1&size=50', { token: shopToken });
    ok((list.json?.data?.records || []).find((p) => p.id === pid)?.status === 'STOCKED', '入库状态已持久化');
  }

  section('库存预警处理');
  {
    const pending = await api('GET', '/api/stock-alerts?status=PENDING&size=20', { token: shopToken });
    const alert = (pending.json?.data?.records || [])[0];
    ok(pending.json?.code === 200 && !!alert, '存在待处理预警', `id=${alert?.id} type=${alert?.alertType}`);
    const handle = await api('POST', `/api/stock-alerts/${alert.id}/handle`, { token: shopToken });
    ok(handle.json?.code === 200, 'POST /stock-alerts/{id}/handle 处理预警');
    const handled = await api('GET', '/api/stock-alerts?status=HANDLED&size=50', { token: shopToken });
    ok((handled.json?.data?.records || []).some((a) => a.id === alert.id), '预警状态变为已处理');
  }

  section('商家订单详情与取消');
  {
    const demoOrderNo = 'FDEMO0004RFAP';
    const detail = await api('GET', `/api/merchant/orders/${demoOrderNo}`, { token: shopToken });
    ok(detail.json?.code === 200 && detail.json?.data?.orderNo === demoOrderNo && detail.json?.data?.items?.length >= 1, 'GET /merchant/orders/{no} 订单详情');
    const list = await api('GET', '/api/merchant/orders?page=1&size=50', { token: shopToken });
    const cancellable = (list.json?.data?.records || []).find((o) => o.status === 'CREATED');
    ok(!!cancellable, '找到待取消订单', cancellable?.orderNo || '');
    if (cancellable) {
      const cancel = await api('POST', `/api/merchant/orders/${cancellable.orderNo}/cancel`, {
        token: shopToken, body: { reason: 'E2E 缺货关单' }
      });
      ok(cancel.json?.code === 200, 'POST /merchant/orders/{no}/cancel 取消订单');
      const after = await api('GET', `/api/merchant/orders/${cancellable.orderNo}`, { token: shopToken });
      ok(after.json?.data?.status === 'CANCELLED', '取消后订单状态为 CANCELLED');
    }
  }

  section('商品评价');
  {
    const product = await api('GET', '/api/reviews/product/1');
    ok(product.json?.code === 200 && product.json?.data?.summary?.totalCount >= 1 && product.json?.data?.records?.length >= 1, 'GET /reviews/product/{id} 评价汇总与列表');
    const item = await api('GET', '/api/reviews/order-item/1', { token: userToken });
    ok(item.json?.code === 200 && item.json?.data?.rating >= 1, 'GET /reviews/order-item/{id} 命中评价');
    const empty = await api('GET', '/api/reviews/order-item/999999', { token: userToken });
    ok(empty.json?.code === 200 && empty.json?.data === null, '未评价条目返回 null');
  }

  section('商家评价回复');
  {
    const pending = await api('GET', '/api/merchant/reviews?hasReply=0&page=1&size=20', { token: shopToken });
    const target = (pending.json?.data?.records || [])[0];
    ok(pending.json?.code === 200 && !!target, '商家评价列表有未回复项', `id=${target?.id}`);
    if (target) {
      const replyId = target.id;
      const text = `E2E 商家回复 ${Date.now()}`;
      const reply = await api('POST', `/api/merchant/reviews/${replyId}/reply`, { token: shopToken, body: { content: text } });
      ok(reply.json?.code === 200, 'POST /merchant/reviews/{id}/reply 回复评价');
      const after = await api('GET', '/api/merchant/reviews?hasReply=1&page=1&size=50', { token: shopToken });
      ok((after.json?.data?.records || []).some((r) => r.id === replyId && r.reply === text), '回复内容已落库');
    }
  }

  section('支付单详情');
  {
    const payNo = 'PDEMO0001SHIP';
    const pay = await api('GET', `/api/payments/${payNo}`, { token: userToken });
    ok(pay.json?.code === 200 && pay.json?.data?.payNo === payNo && pay.json?.data?.status === 'SUCCESS', 'GET /payments/{payNo} 支付单详情');
    const other = await api('GET', `/api/payments/${payNo}`, { token: shopToken });
    ok(other.json?.code === 500, '非本人支付单被拒');
  }

  section('配送地图');
  {
    const dispatchOrderNo = 'FDEMO0001SHIP';
    const map = await api('GET', `/api/orders/${dispatchOrderNo}/dispatch-map`, { token: userToken });
    const d = map.json?.data;
    ok(map.json?.code === 200 && d?.distanceKm > 0 && !!d?.merchant?.name && !!d?.address?.text && !!d?.rider?.name, 'GET /orders/{no}/dispatch-map 返回配送地图数据');
  }

  section('订单发票入口 + 红冲');
  {
    const invoiceOrderNo = 'FDEMO0004RFAP';
    const byOrder = await api('GET', `/api/invoices/order/${invoiceOrderNo}`, { token: userToken });
    ok(byOrder.json?.code === 200 && byOrder.json?.data?.status === 'APPLIED', 'GET /invoices/order/{no} 返回申请中的发票');
    const invId = byOrder.json?.data?.id;
    const issue = await api('POST', `/api/admin/invoices/${invId}/issue`, { token: adminToken });
    ok(issue.json?.code === 200 && issue.json?.data?.status === 'ISSUED', '前置：开具发票');
    const cancel = await api('POST', `/api/admin/invoices/${invId}/cancel`, { token: adminToken, body: { reason: 'E2E 红冲' } });
    ok(cancel.json?.code === 200, 'POST /admin/invoices/{id}/cancel 红冲');
    const after = await api('GET', '/api/invoices/my', { token: userToken });
    ok((after.json?.data || []).find((i) => i.id === invId)?.status === 'CANCELLED', '红冲后发票状态为 CANCELLED');
    const byOrderAfter = await api('GET', `/api/invoices/order/${invoiceOrderNo}`, { token: userToken });
    ok(byOrderAfter.json?.code === 200 && byOrderAfter.json?.data === null, '红冲后订单发票入口不再返回（需重新申请）');
  }

  section('管理端审核');
  {
    const merchants = await api('GET', '/api/admin/merchants?page=1&size=50', { token: adminToken });
    const pending = (merchants.json?.data?.records || []).find((m) => m.auditStatus === 'PENDING');
    ok(merchants.json?.code === 200 && !!pending, '存在待审核商家', `id=${pending?.id}`);
    if (pending) {
      const audit = await api('PUT', `/api/admin/merchants/${pending.id}/audit?action=approve`, { token: adminToken });
      ok(audit.json?.code === 200, 'PUT /admin/merchants/{id}/audit 审核通过');
      const after = await api('GET', '/api/admin/merchants?page=1&size=50', { token: adminToken });
      ok((after.json?.data?.records || []).find((m) => m.id === pending.id)?.auditStatus === 'APPROVED', '商家审核状态已更新');
    }

    const withdrawals = await api('GET', '/api/admin/withdrawals?page=1&size=50', { token: adminToken });
    const wRows = withdrawals.json?.data?.records || withdrawals.json?.data || [];
    const applied = wRows.find((w) => w.status === 'APPLIED');
    ok(withdrawals.json?.code === 200 && !!applied, '存在待审核提现单', `id=${applied?.id}`);
    if (applied) {
      const audit = await api('POST', `/api/admin/withdrawals/${applied.id}/audit`, { token: adminToken, body: { approve: true } });
      ok(audit.json?.code === 200, 'POST /admin/withdrawals/{id}/audit 通过提现');
      const after = await api('GET', '/api/admin/withdrawals?page=1&size=50', { token: adminToken });
      const afterRows = after.json?.data?.records || after.json?.data || [];
      ok(afterRows.find((w) => w.id === applied.id)?.status === 'PAID', '提现单状态为已打款');
    }
  }

  section('SLA 告警处理');
  {
    const pending = await api('GET', '/api/merchant/sla-alerts?status=PENDING', { token: shopToken });
    const alert = (pending.json?.data || [])[0];
    ok(pending.json?.code === 200 && !!alert, '存在待处理 SLA 告警', `id=${alert?.id} ${alert?.orderNo || ''}`);
    if (alert) {
      const handle = await api('PUT', `/api/merchant/sla-alerts/${alert.id}/handle`, { token: shopToken });
      ok(handle.json?.code === 200, 'PUT /merchant/sla-alerts/{id}/handle 商家处理');
      const pendingAfter = await api('GET', '/api/merchant/sla-alerts?status=PENDING', { token: shopToken });
      ok(!(pendingAfter.json?.data || []).some((a) => a.id === alert.id), '商家待处理列表已移除该告警');
      // 同一告警已处理，管理端再处理应被状态机拒绝（成功路径由 sla_alert_page_verify.cjs 覆盖）
      const adminAgain = await api('PUT', `/api/admin/sla-alerts/${alert.id}/handle`, { token: adminToken });
      ok(adminAgain.json?.code === 500 && /已处理/.test(adminAgain.json?.message || ''), 'PUT /admin/sla-alerts/{id}/handle 拒绝重复处理');
    }
  }

  console.log(`\n== 未覆盖接口补齐回归: ${PASS} 通过 / ${FAIL} 失败 ==`);
  if (FAIL) console.log('失败项: ' + failures.join(' | '));
  process.exit(FAIL === 0 ? 0 : 1);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
