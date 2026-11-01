const B = process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host';
const SC = require('./lib/live-site.cjs').scParam();
let pass = 0, fail = 0;
function ok(c, name, extra) { if (c) { pass++; console.log('  ✔ ' + name); } else { fail++; console.log('  ✘ ' + name + (extra ? ' | ' + extra : '')); } }
async function api(method, path, opts = {}) {
  const h = { 'Content-Type': 'application/json' };
  if (opts.token) h['X-Auth-Token'] = opts.token;
  const sep = path.includes('?') ? '&' : '?';
  let j = null;
  for (let i = 0; i < 3 && !j; i++) {
    const r = await fetch(B + path + sep + SC, { method, headers: h, body: opts.body ? JSON.stringify(opts.body) : undefined });
    const t = await r.text();
    try { j = JSON.parse(t); } catch (e) { console.log('  [raw ' + method + ' ' + path + '] status=' + r.status + ' ct=' + (r.headers.get('content-type') || '?') + ' body=' + t.slice(0, 120)); await new Promise(res => setTimeout(res, 1500)); }
  }
  return { status: j ? 200 : 0, json: j };
}
(async () => {
  console.log('== 线上验证：手机号+密码登录 全链路 ==');
  const home = await fetch(B + '/' + SC);
  const html = await home.text();
  ok(html.includes('index-B7w4R840.js'), '新版前端 bundle 已上线', (html.match(/index-[^"]+\.js/) || ['?'])[0]);
  const PHONE = '13900005678', PWD = 'test123456';
  const s1 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE, scene: 'LOGIN' } });
  ok(s1.json.code === 200 && s1.json.data.code, '发送登录验证码');
  const l1 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE, code: s1.json.data.code } });
  ok(l1.json.code === 200 && l1.json.data.token, '验证码登录并自动注册');
  const s2 = await api('POST', '/api/auth/sms/send', { token: l1.json.data.token, body: { phone: PHONE, scene: 'CHANGE' } });
  ok(s2.json.code === 200, '获取改密验证码');
  const ch = await api('POST', '/api/auth/sms/change', { token: l1.json.data.token, body: { code: s2.json.data.code, newPassword: PWD } });
  ok(ch.json.code === 200, '设置密码成功');
  const l2 = await api('POST', '/api/auth/login', { body: { username: PHONE, password: PWD } });
  ok(l2.json.code === 200 && l2.json.data.token, '手机号 + 密码登录成功');
  ok(l2.json.data.user.id === l1.json.data.user.id, '登录的是同一账号');
  const l3 = await api('POST', '/api/auth/login', { body: { username: 'sms_' + PHONE, password: PWD } });
  ok(l3.json.code === 200 && l3.json.data.token, '用户名 + 密码登录成功');
  const l4 = await api('POST', '/api/auth/login', { body: { username: PHONE, password: 'wrong-password' } });
  ok(l4.json.code !== 200, '错误密码被拒绝');
  const l5 = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
  ok(l5.json.code === 200, '原有用户名登录不受影响');
  console.log('\n线上验证: ' + pass + ' 通过 / ' + fail + ' 失败');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
