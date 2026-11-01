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
    try { j = await r.json(); } catch (e) { await new Promise(res => setTimeout(res, 1500)); }
  }
  return { status: j ? 200 : 0, json: j };
}
(async () => {
  console.log('== 线上验证：同类体验缺陷修复 ==');
  // ---- A：注销支持短信验证码（验证码注册账号不再死胡同） ----
  const PHONE_A = '13955556666';
  const s1 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE_A, scene: 'LOGIN' } });
  const l1 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE_A, code: s1.json.data.code } });
  ok(l1.json.code === 200 && l1.json.data.token, 'A0 验证码登录自动注册');
  const tokA = l1.json.data.token;
  const s2 = await api('POST', '/api/auth/sms/send', { token: tokA, body: { phone: PHONE_A, scene: 'CHANGE' } });
  const d1 = await api('POST', '/api/auth/deactivate', { token: tokA, body: { password: s2.json.data.code } });
  ok(d1.json.code === 200, 'A1 未设密码账号可用短信验证码注销');
  const d2 = await api('POST', '/api/auth/login', { body: { username: PHONE_A, password: 'x' } });
  ok(d2.json.code !== 200, 'A2 注销后无法再登录');
  // ---- B：换绑手机号后用户名跟随 ----
  const PHONE_B1 = '13966667777', PHONE_B2 = '13966668888';
  const s3 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE_B1, scene: 'LOGIN' } });
  const l3 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE_B1, code: s3.json.data.code } });
  const tokC = l3.json.data.token;
  const s4 = await api('POST', '/api/auth/sms/send', { token: tokC, body: { phone: PHONE_B2, scene: 'BIND' } });
  const bp = await api('POST', '/api/auth/phone/bind', { token: tokC, body: { phone: PHONE_B2, code: s4.json.data.code } });
  ok(bp.json.code === 200, 'B1 换绑手机号成功');
  const p1 = await api('GET', '/api/auth/profile', { token: tokC });
  ok(p1.json.data.username === 'sms_' + PHONE_B2, 'B2 用户名自动跟随新手机号', p1.json.data.username);
  // ---- C：RESET 发码即拦截未注册 ----
  const s5 = await api('POST', '/api/auth/sms/send', { body: { phone: '13988889999', scene: 'RESET' } });
  ok(s5.json.code !== 200 && (s5.json.message || '').includes('未注册'), 'C1 RESET 发码即拦截未注册手机号');
  const s6 = await api('POST', '/api/auth/sms/send', { body: { phone: '13800000003', scene: 'RESET' } });
  ok(s6.json.code === 200, 'C2 已注册手机号 RESET 发码正常');
  console.log('\n线上验证: ' + pass + ' 通过 / ' + fail + ' 失败');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
