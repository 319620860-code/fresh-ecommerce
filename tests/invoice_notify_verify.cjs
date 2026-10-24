'use strict';
/**
 * 发票全链路验证：申请 → admin 通知 → 开票 → 用户通知 → 红冲 → 用户通知
 * 用法: node tests/invoice_notify_verify.cjs [baseUrl]
 */
const BASE = process.argv[2] || 'http://127.0.0.1:8081';
let PASS = 0, FAIL = 0;
const failures = [];
function ok(cond, name, extra = '') {
  if (cond) { PASS++; console.log('  \u2714 ' + name); }
  else { FAIL++; failures.push(name); console.log('  \u2718 ' + name + ' ' + extra); }
}
async function api(method, path, { body, token } = {}) {
  const h = {};
  if (token) h.Authorization = 'Bearer ' + token;
  if (body !== undefined) h['Content-Type'] = 'application/json';
  const res = await fetch(BASE + path, { method, headers: h, body: body !== undefined ? JSON.stringify(body) : undefined });
  let json = null;
  try { json = await res.json(); } catch { /* noop */ }
  return { status: res.status, json };
}

(async () => {
  console.log('\n== 发票通知链路验证 ==');
  // 登录
  const u = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
  const ut = u.json.data.token;
  ok(!!ut, 'user 登录');
  const a = await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } });
  const at = a.json.data.token;
  ok(!!at, 'admin 登录');

  // 清空双方未读，避免干扰
  await api('PUT', '/api/notifications/read-all', { token: ut });
  await api('PUT', '/api/notifications/read-all', { token: at });

  // 1. 找一张已支付的订单申请发票
  const po = await api('GET', '/api/orders?page=1&size=20', { token: ut });
  const records = (po.json.data && po.json.data.records) || [];
  const myInvs = await api('GET', '/api/invoices/my', { token: ut });
  const invoicedOrderIds = new Set((myInvs.json.data || []).filter(i => i.status !== 'CANCELLED').map(i => i.orderId));
  const target = records.find(o => ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status) && !invoicedOrderIds.has(o.id));
  ok(!!target, '找到可开票的已支付订单', 'orderNo=' + (target && target.orderNo));
  if (!target) { console.log('FAIL: ' + failures.join('; ')); process.exit(1); }

  // 2. 申请发票
  const apply = await api('POST', '/api/invoices', {
    token: ut,
    body: { orderNo: target.orderNo, type: 'COMPANY', title: '链路验证科技有限公司', taxNo: '91510100MA6LINK01', email: 'link@fresh.local' }
  });
  ok(apply.json.code === 200 && apply.json.data.status === 'APPLIED', '发票申请成功（APPLIED）');
  const invId = apply.json.data.id;

  // 3. admin 收到「新发票待开具」通知
  const aN = (await api('GET', '/api/notifications', { token: at })).json.data || [];
  const n1 = Array.isArray(aN) ? aN.find(x => x.type === 'INVOICE' && x.title === '新发票待开具') : (aN.records || []).find(x => x.type === 'INVOICE' && x.title === '新发票待开具');
  ok(!!n1, 'admin 收到待开票通知', n1 ? n1.content.slice(0, 40) : 'MISSING');
  ok(n1 && n1.link === '/admin/finance', 'admin 通知链接指向 /admin/finance', n1 && String(n1.link));

  // 4. admin 开票
  const issue = await api('POST', '/api/admin/invoices/' + invId + '/issue', { token: at });
  ok(issue.json.code === 200 && issue.json.data.status === 'ISSUED' && issue.json.data.invoiceNo, 'admin 开票成功，生成发票号码 ' + (issue.json.data && issue.json.data.invoiceNo));

  // 5. user 收到「发票已开具」通知
  const uN = (await api('GET', '/api/notifications', { token: ut })).json.data || [];
  const list = Array.isArray(uN) ? uN : (uN.records || []);
  const n2 = list.find(x => x.type === 'INVOICE' && x.title === '发票已开具');
  ok(!!n2, 'user 收到已开票通知', n2 ? n2.content.slice(0, 40) : 'MISSING');
  ok(n2 && n2.link === '/invoices', 'user 通知链接指向 /invoices', n2 && String(n2.link));

  // 6. 红冲 → user 收到红冲通知
  const cancel = await api('POST', '/api/admin/invoices/' + invId + '/cancel', { token: at, body: { reason: '链路验证红冲' } });
  const invAfter = (await api('GET', '/api/invoices/my', { token: ut })).json.data || [];
  const cancelled = invAfter.find(x => x.id === invId);
  ok(cancel.json.code === 200 && cancelled && cancelled.status === 'CANCELLED', '红冲成功');
  const uN2 = (await api('GET', '/api/notifications', { token: ut })).json.data || [];
  const list2 = Array.isArray(uN2) ? uN2 : (uN2.records || []);
  const n3 = list2.find(x => x.type === 'INVOICE' && x.title === '发票已作废');
  ok(!!n3, 'user 收到红冲通知', n3 ? n3.content.slice(0, 40) : 'MISSING');

  // 7. 红冲后可重新申请（该订单不再占用）
  const reapply = await api('POST', '/api/invoices', {
    token: ut,
    body: { orderNo: target.orderNo, type: 'PERSONAL', title: '张三', email: 'link@fresh.local' }
  });
  ok(reapply.json.code === 200, '红冲后同订单可重新申请');

  console.log('\n结果: ' + PASS + ' pass, ' + FAIL + ' fail');
  if (FAIL) { console.log('FAIL: ' + failures.join('; ')); process.exit(1); }
})().catch(e => { console.error('脚本异常:', e.message); process.exit(1); });
