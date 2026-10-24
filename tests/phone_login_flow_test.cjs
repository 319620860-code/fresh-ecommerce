const B = 'http://127.0.0.1:8081';
let pass = 0, fail = 0;
function ok(c, name, extra) { if (c) { pass++; console.log('  ✔ ' + name); } else { fail++; console.log('  ✘ ' + name + (extra ? ' | ' + extra : '')); } }
async function api(method, path, opts = {}) {
  const h = { 'Content-Type': 'application/json' };
  if (opts.token) h['Authorization'] = 'Bearer ' + opts.token;
  const r = await fetch(B + path, { method, headers: h, body: opts.body ? JSON.stringify(opts.body) : undefined });
  let j = null; try { j = await r.json(); } catch (e) {}
  return { status: r.status, json: j };
}
(async () => {
  console.log('== 手机号+密码登录 全链路测试 ==');
  const PHONE = '13900001234', PWD = 'test123456';
  // 1) 短信验证码登录（自动注册）
  const s1 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE, scene: 'LOGIN' } });
  ok(s1.json.code === 200 && s1.json.data.code, '发送登录验证码');
  const l1 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE, code: s1.json.data.code } });
  ok(l1.json.code === 200 && l1.json.data.token, '验证码登录并自动注册');
  ok(l1.json.data.user.username === 'sms_' + PHONE, '自动注册用户名为 sms_手机号', l1.json.data.user.username);
  // 2) 设置密码（CHANGE 场景）
  const s2 = await api('POST', '/api/auth/sms/send', { token: l1.json.data.token, body: { phone: PHONE, scene: 'CHANGE' } });
  ok(s2.json.code === 200, '获取改密验证码');
  const ch = await api('POST', '/api/auth/sms/change', { token: l1.json.data.token, body: { code: s2.json.data.code, newPassword: PWD } });
  ok(ch.json.code === 200, '设置密码成功');
  // 3) 手机号 + 密码登录（新能力）
  const l2 = await api('POST', '/api/auth/login', { body: { username: PHONE, password: PWD } });
  ok(l2.json.code === 200 && l2.json.data.token, '手机号 + 密码登录成功');
  ok(l2.json.data.user.id === l1.json.data.user.id, '登录的是同一账号');
  // 4) 用户名 + 密码登录（同样可用）
  const l3 = await api('POST', '/api/auth/login', { body: { username: 'sms_' + PHONE, password: PWD } });
  ok(l3.json.code === 200 && l3.json.data.token, '用户名 + 密码登录成功');
  // 5) 错误密码仍被拦截
  const l4 = await api('POST', '/api/auth/login', { body: { username: PHONE, password: 'wrong-password' } });
  ok(l4.json.code !== 200, '错误密码被拒绝');
  // 6) 原有用户名登录不受影响
  const l5 = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
  ok(l5.json.code === 200, '原有用户名登录不受影响');
  console.log('\n测试结果: ' + pass + ' 通过 / ' + fail + ' 失败');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
