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
  console.log('== 同类体验缺陷排查验证 ==');
  // ---- 缺陷 A：注销死胡同（验证码注册账号可用短信验证码注销） ----
  const PHONE_A = '13911112222', PWD_A = 'test111111';
  const s1 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE_A, scene: 'LOGIN' } });
  const l1 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE_A, code: s1.json.data.code } });
  const tokA = l1.json.data.token;
  // 不设置密码，直接注销：先拿 CHANGE 验证码，用它当凭证
  const s2 = await api('POST', '/api/auth/sms/send', { token: tokA, body: { phone: PHONE_A, scene: 'CHANGE' } });
  const d1 = await api('POST', '/api/auth/deactivate', { token: tokA, body: { password: s2.json.data.code } });
  ok(d1.json.code === 200, 'A1 未设密码账号可用短信验证码注销');
  const d2 = await api('POST', '/api/auth/login', { body: { username: PHONE_A, password: 'x' } });
  ok(d2.json.code !== 200, 'A2 注销后无法再登录');
  // 密码路径回归：设置密码后用密码注销
  const PHONE_A2 = '13911113333';
  const s3 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE_A2, scene: 'LOGIN' } });
  const l3 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE_A2, code: s3.json.data.code } });
  const tokB = l3.json.data.token;
  const s4 = await api('POST', '/api/auth/sms/send', { token: tokB, body: { phone: PHONE_A2, scene: 'CHANGE' } });
  await api('POST', '/api/auth/sms/change', { token: tokB, body: { code: s4.json.data.code, newPassword: PWD_A } });
  // 改密会吊销全部旧令牌（正确行为）：重新登录后再注销
  const l3b = await api('POST', '/api/auth/login', { body: { username: PHONE_A2, password: PWD_A } });
  const d3 = await api('POST', '/api/auth/deactivate', { token: l3b.json.data.token, body: { password: PWD_A } });
  ok(d3.json.code === 200, 'A3 密码注销路径不受影响');
  // ---- 缺陷 B：换绑手机号后自动用户名跟随 ----
  const PHONE_B1 = '13922223333', PHONE_B2 = '13922224444';
  const s5 = await api('POST', '/api/auth/sms/send', { body: { phone: PHONE_B1, scene: 'LOGIN' } });
  const l5 = await api('POST', '/api/auth/sms/login', { body: { phone: PHONE_B1, code: s5.json.data.code } });
  const tokC = l5.json.data.token;
  ok(l5.json.data.user.username === 'sms_' + PHONE_B1, 'B1 初始用户名 = sms_手机号');
  const s6 = await api('POST', '/api/auth/sms/send', { token: tokC, body: { phone: PHONE_B2, scene: 'BIND' } });
  const bp = await api('POST', '/api/auth/phone/bind', { token: tokC, body: { phone: PHONE_B2, code: s6.json.data.code } });
  ok(bp.json.code === 200, 'B2 换绑手机号成功');
  const p1 = await api('GET', '/api/auth/profile', { token: tokC });
  ok(p1.json.data.username === 'sms_' + PHONE_B2, 'B3 用户名自动跟随新手机号', p1.json.data.username);
  ok(p1.json.data.phone === PHONE_B2, 'B4 档案手机号已更新');
  // 用户名密码登录用新号用户名
  const s7 = await api('POST', '/api/auth/sms/send', { token: tokC, body: { phone: PHONE_B2, scene: 'CHANGE' } });
  await api('POST', '/api/auth/sms/change', { token: tokC, body: { code: s7.json.data.code, newPassword: 'test2222' } });
  const l6 = await api('POST', '/api/auth/login', { body: { username: PHONE_B2, password: 'test2222' } });
  ok(l6.json.code === 200, 'B5 新手机号 + 密码登录成功');
  // ---- 缺陷 C：RESET 发码时拦截未注册手机号 ----
  const s8 = await api('POST', '/api/auth/sms/send', { body: { phone: '13999990000', scene: 'RESET' } });
  ok(s8.json.code !== 200 && s8.json.message.includes('未注册'), 'C1 RESET 发码即拦截未注册手机号', JSON.stringify(s8.json).slice(0, 80));
  const s9 = await api('POST', '/api/auth/sms/send', { body: { phone: '13800000003', scene: 'RESET' } });
  ok(s9.json.code === 200, 'C2 已注册手机号 RESET 发码正常');
  console.log('\n排查验证: ' + pass + ' 通过 / ' + fail + ' 失败');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
