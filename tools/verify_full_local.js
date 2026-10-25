'use strict';
/** 本地隔离实例综合验证：业务可达 + 安全修复未回归 + 新同步 merchant.js 正常 */
const http = require('http');
const crypto = require('crypto');

const BASE = 'http://127.0.0.1:4599';
const OLD = 'fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod';

function b64(x) {
  return Buffer.from(JSON.stringify(x)).toString('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
}
function req(method, path, body, headers) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null;
    const h = Object.assign({ 'Content-Type': 'application/json' }, headers || {});
    const r = http.request(BASE + path, { method, headers: h }, (res) => {
      let buf = '';
      res.on('data', (c) => (buf += c));
      res.on('end', () => {
        let json = null;
        try { json = JSON.parse(buf); } catch (e) {}
        resolve({ status: res.statusCode, json });
      });
    });
    r.on('error', reject);
    if (data) r.write(data);
    r.end();
  });
}
function forgedToken() {
  const header = { alg: 'HS256', typ: 'JWT' };
  const body = { sub: 'admin', role: 'ADMIN', username: 'admin', userId: 1, iat: Math.floor(Date.now() / 1000), exp: Math.floor(Date.now() / 1000) + 86400 };
  const d = b64(header) + '.' + b64(body);
  const sig = crypto.createHmac('sha256', OLD).update(d).digest('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
  return d + '.' + sig;
}

const results = [];
function check(name, cond, detail) {
  results.push({ name, pass: !!cond });
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}  ${detail || ''}`);
}

(async () => {
  let r = await req('GET', '/api/system/diag');
  check('服务可达 diag', r.status === 200 && r.json && r.json.code === 200, `status=${r.status} code=${r.json && r.json.code}`);

  r = await req('POST', '/api/auth/login', { username: 'admin', password: '123456' });
  const adminTok = r.json && r.json.data && r.json.data.token;
  check('管理员登录', r.status === 200 && !!adminTok, `status=${r.status} code=${r.json && r.json.code}`);

  r = await req('GET', '/api/admin/overview', null, adminTok ? { Authorization: 'Bearer ' + adminTok } : null);
  check('管理员概览可访问', r.status === 200 && r.json && r.json.code === 200, `status=${r.status}`);

  // 商家接口（验证新同步的 merchant.js 未破坏）：用 admin 调商家概览
  r = await req('GET', '/api/merchant/overview', null, adminTok ? { Authorization: 'Bearer ' + adminTok } : null);
  check('商家概览接口正常(merchant.js同步)', r.status === 200, `status=${r.status} code=${r.json && r.json.code}`);

  // 安全回归：旧硬编码密钥伪造令牌应被拒
  r = await req('GET', '/api/admin/overview', null, { Authorization: 'Bearer ' + forgedToken() });
  check('旧密钥伪造令牌被拒(401)', r.status === 401, `status=${r.status}`);

  // 安全回归：告警端点未配置令牌应禁用
  r = await req('POST', '/api/internal/alerts/dispatch', { title: 'x', content: 'y' }, { 'x-alert-token': 'fresh-demo-alert-token' });
  check('告警端点未配置即禁用(401)', r.status === 401, `status=${r.status}`);

  // 安全回归：导出密码脱敏
  r = await req('GET', '/api/system/export', null, adminTok ? { Authorization: 'Bearer ' + adminTok } : null);
  const users = r.json && r.json.data && r.json.data.users;
  const masked = users && users.length > 0 && users.every((u) => u.password === null || u.password === undefined);
  check('导出密码脱敏', users && users.length > 0 && masked, `users=${users ? users.length : 0} masked=${masked}`);

  // 业务回归：消费者注册+登录
  const phone = '138' + String(Math.floor(10000000 + Math.random() * 89999999));
  r = await req('POST', '/api/auth/register', { username: 'u_' + phone.slice(-6), phone, password: 'test123', role: 'USER' });
  check('消费者注册', r.status === 200, `status=${r.status} code=${r.json && r.json.code}`);

  const passed = results.filter((x) => x.pass).length;
  console.log(`\n=== ${passed}/${results.length} PASS ===`);
  process.exit(passed === results.length ? 0 : 1);
})().catch((e) => { console.error('ERR', e); process.exit(2); });
