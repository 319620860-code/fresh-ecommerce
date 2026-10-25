'use strict';
/** 线上综合健康检查：业务可达 + 安全修复回归验证 */
const BASE = 'https://xianda-fresh-37800.app.workbuddy.host';
const SC = process.env.SHARECODE || '';
if (!SC) {
  console.error('请通过环境变量 SHARECODE 提供线上访问码，例如：SHARECODE=xxxx node tools/health_check_live.js');
  process.exit(1);
}
const DEMO_SECRET = 'fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod';
const crypto = require('crypto');

const cookieJar = {};
function setCookie(res) {
  const sc = res.headers.get && res.headers.get('set-cookie');
  if (!sc) return;
  sc.split(',').forEach((c) => {
    const kv = c.split(';')[0];
    const i = kv.indexOf('=');
    if (i > 0) cookieJar[kv.slice(0, i).trim()] = kv.slice(i + 1).trim();
  });
}
function cookieHeader() {
  const p = Object.keys(cookieJar).map((k) => `${k}=${cookieJar[k]}`);
  return p.length ? p.join('; ') : '';
}
async function req(method, path, body, headers) {
  const sep = path.includes('?') ? '&' : '?';
  const url = BASE + path + sep + 'sharecode=' + SC;
  const data = body ? JSON.stringify(body) : null;
  const h = Object.assign({ 'Content-Type': 'application/json', 'Cookie': cookieHeader() }, headers || {});
  const res = await fetch(url, { method, headers: h, body: data });
  setCookie(res);
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch (e) {}
  return { status: res.status, json };
}
function hs256(payload, secret) {
  const b = Buffer.from(JSON.stringify(payload));
  const h = crypto.createHmac('sha256', secret).update(b).digest('base64url');
  return `${b.toString('base64url')}.${h}`;
}
const results = [];
function check(name, cond, detail) {
  results.push({ name, pass: !!cond, detail });
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}  ${detail || ''}`);
}

(async () => {
  // 1. 服务可达
  let r = await req('GET', '/api/system/diag');
  check('服务可达 diag', r.status === 200 && r.json && r.json.code === 0, `status=${r.status}`);

  // 2. 管理员登录
  r = await req('POST', '/api/auth/login', { username: 'admin', password: '123456' });
  const adminTok = r.json && r.json.data && r.json.data.token;
  check('管理员登录', r.status === 200 && !!adminTok, `status=${r.status} code=${r.json && r.json.code}`);

  // 3. 商家列表（验证新同步 merchant.js 未破坏）
  r = await req('GET', '/api/merchant/list', null, adminTok ? { Authorization: 'Bearer ' + adminTok } : null);
  check('商家列表可访问', r.status === 200, `status=${r.status} code=${r.json && r.json.code}`);

  // 4. 安全回归：旧硬编码密钥伪造 ADMIN 令牌应失败
  const forged = hs256({ sub: '1', role: 'ADMIN', username: 'admin', exp: Date.now() + 86400000 }, DEMO_SECRET);
  r = await req('GET', '/api/admin/overview', null, { Authorization: 'Bearer ' + forged });
  check('旧密钥伪造令牌被拒', r.status === 401, `status=${r.status}`);

  // 5. 安全回归：内部告警端点（未配置令牌）应禁用
  r = await req('POST', '/api/internal/alerts/dispatch', { title: 'x', content: 'y' }, { 'x-alert-token': 'fresh-demo-alert-token' });
  check('告警端点未配置即禁用', r.status === 401, `status=${r.status}`);

  // 6. 安全回归：导出密码脱敏
  r = await req('GET', '/api/system/export', null, adminTok ? { Authorization: 'Bearer ' + adminTok } : null);
  const users = r.json && r.json.data && r.json.data.users;
  const masked = users && users.length > 0 && users.every((u) => u.password === null || u.password === undefined);
  check('导出密码脱敏', users && users.length > 0 && masked, `users=${users ? users.length : 0} masked=${masked}`);

  const passed = results.filter((x) => x.pass).length;
  console.log(`\n=== ${passed}/${results.length} PASS ===`);
  process.exit(passed === results.length ? 0 : 1);
})().catch((e) => { console.error('ERR', e); process.exit(2); });
