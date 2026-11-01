const B = process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host';
const SC = require('./lib/live-site.cjs').scParam();
let pass = 0, fail = 0;
function ok(c, name, extra) { if (c) { pass++; console.log('  ✔ ' + name); } else { fail++; console.log('  ✘ ' + name + (extra ? ' | ' + extra : '')); } }
async function api(method, path, opts = {}) {
  const h = { 'Content-Type': 'application/json' };
  if (opts.token) h['X-Auth-Token'] = opts.token;
  const sep = path.includes('?') ? '&' : '?';
  const r = await fetch(B + path + sep + SC, { method, headers: h, body: opts.body ? JSON.stringify(opts.body) : undefined });
  let j = null; try { j = await r.json(); } catch (e) {}
  return { status: r.status, json: j };
}
(async () => {
  console.log('== 线上验证：分类切换 + 改密短信 双修复 ==');
  // 1) 新 bundle 已上线
  const home = await fetch(B + '/?' + SC);
  const html = await home.text();
  ok(html.includes('index-DwJ4AaAa.js'), '新版前端 bundle 已上线', (html.match(/index-[^"]+\.js/) || ['?'])[0]);
  // 2) 登录 user，档案应返回完整手机号（不再脱敏）
  const login = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
  const tok = login.json.data.token;
  ok(!!tok, '消费者登录');
  const prof = await api('GET', '/api/auth/profile', { token: tok });
  const phone = prof.json.data && prof.json.data.phone;
  ok(/^\d{11}$/.test(phone || ''), '档案返回完整手机号（契约对齐）', 'phone=' + phone);
  // 3) 改密验证码发送成功（用档案里的真实手机号，即前端实际行为）
  const s1 = await api('POST', '/api/auth/sms/send', { token: tok, body: { phone, scene: 'CHANGE' } });
  ok(s1.json.code === 200, '修改密码-获取验证码成功', JSON.stringify(s1.json).slice(0, 120));
  ok((s1.json.data.phone || '').includes('****'), '回显仍为脱敏格式（展示安全）', s1.json.data.phone);
  // 4) 兜底：传脱敏号也应成功（登录态解析）
  const masked = phone.slice(0, 3) + '****' + phone.slice(7);
  const s2 = await api('POST', '/api/auth/sms/send', { token: tok, body: { phone: masked, scene: 'CHANGE' } });
  ok(s2.json.code === 200, '传脱敏号时登录态兜底生效', JSON.stringify(s2.json).slice(0, 120));
  // 5) 分类 API（配合前端修复的口径）
  const c1 = await api('GET', '/api/products?categoryId=1&size=50');
  ok(c1.json.data.total === 5, '时令水果分类树过滤 = 5', 'total=' + c1.json.data.total);
  console.log('\n线上验证: ' + pass + ' 通过 / ' + fail + ' 失败');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
