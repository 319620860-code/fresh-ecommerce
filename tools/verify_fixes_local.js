'use strict';
// 本地修复验证脚本（只读/无破坏）：确认 4 个高危点已闭合
const http = require('http');
const crypto = require('crypto');

const BASE = 'http://127.0.0.1:4599';

function req(method, path, body, headers) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null;
    const u = new URL(BASE + path);
    const h = Object.assign({ 'Content-Type': 'application/json' }, headers || {});
    const r = http.request(u, { method, headers: h }, (res) => {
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

function b64url(buf) {
  return Buffer.from(buf).toString('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
}
function forgeTokenOldSecret(payload) {
  const secret = 'fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod';
  const header = { alg: 'HS256', typ: 'JWT' };
  const now = Date.now();
  const body = Object.assign({ iatMs: now, iat: Math.floor(now / 1000), exp: Math.floor((now + 86400000) / 1000) }, payload);
  const data = `${b64url(JSON.stringify(header))}.${b64url(JSON.stringify(body))}`;
  const sig = crypto.createHmac('sha256', secret).update(data).digest('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
  return `${data}.${sig}`;
}

async function main() {
  const results = [];
  const ok = (name, pass, detail) => results.push({ name, pass, detail });

  let r = await req('POST', '/api/auth/login', { username: 'admin', password: '123456' });
  const adminToken = r.json && r.json.data && r.json.data.token;
  ok('真实管理员登录(admin/123456)', !!adminToken && r.json.code === 200, `code=${r.json && r.json.code}, hasToken=${!!adminToken}`);

  r = await req('GET', '/api/admin/overview', null, { Authorization: 'Bearer ' + adminToken });
  const overviewOk = r.json && r.json.code === 200 && r.json.data && typeof r.json.data.totalUsers === 'number';
  ok('真实管理员访问 overview', overviewOk, `code=${r.json && r.json.code}`);

  const forged = forgeTokenOldSecret({ username: 'admin', userId: 1, role: 'ADMIN' });
  r = await req('GET', '/api/admin/overview', null, { Authorization: 'Bearer ' + forged });
  const forgedBlocked = !(r.json && r.json.code === 200 && r.json.data && typeof r.json.data.totalUsers === 'number');
  ok('旧密钥伪造令牌被拒绝(核心修复)', forgedBlocked, `code=${r.json && r.json.code}, msg=${r.json && r.json.message}`);

  r = await req('POST', '/api/internal/alerts/dispatch', { title: 'x', content: 'y' }, { 'x-alert-token': 'whatever' });
  const alertBlocked = r.status === 401 || (r.json && r.json.code === 401);
  ok('内部告警端点未配置即禁用', alertBlocked, `status=${r.status}, code=${r.json && r.json.code}`);

  r = await req('GET', '/api/system/export', null, { Authorization: 'Bearer ' + adminToken });
  const users = (r.json && r.json.data && r.json.data.users) || [];
  const anyPassword = users.some((u) => u && u.password);
  ok('导出密码脱敏(均为null)', users.length > 0 && !anyPassword, `users=${users.length}, anyPassword=${anyPassword}`);

  r = await req('POST', '/api/auth/login', { username: 'user', password: '123456' });
  ok('消费者登录(user/123456)正常', r.json && r.json.code === 200 && r.json.data && r.json.data.token, `code=${r.json && r.json.code}`);

  console.log('\n========== 本地修复验证结果 ==========');
  let allPass = true;
  for (const x of results) {
    console.log(`${x.pass ? 'PASS' : 'FAIL'}  ${x.name} — ${x.detail}`);
    if (!x.pass) allPass = false;
  }
  console.log('=====================================');
  console.log(allPass ? 'ALL_PASS' : 'HAS_FAILURE');
  process.exit(allPass ? 0 : 1);
}

main().catch((e) => { console.error('ERR', e); process.exit(2); });
