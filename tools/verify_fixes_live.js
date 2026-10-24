'use strict';
// 线上只读验证：确认高危点已闭合（不写业务数据；告警端点已禁用，失败即无副作用）
// 分享码是站点的访问凭证，不写进仓库：SITE_BASE / SHARECODE 必须由环境注入。
//   SITE_BASE=https://<host> SHARECODE=<code> node tools/verify_fixes_live.js
const http = require('http');
const crypto = require('crypto');

const BASE = process.env.SITE_BASE;
const SHARECODE = process.env.SHARECODE;
if (!BASE || !SHARECODE) {
  console.error('缺少环境变量 SITE_BASE / SHARECODE（分享码不入库，请显式注入）');
  process.exit(2);
}

let COOKIE = '';
function req(method, path, body, headers) {
  return (async () => {
    const sep = path.includes('?') ? '&' : '?';
    const url = BASE + path + sep + 'sharecode=' + encodeURIComponent(SHARECODE);
    const data = body ? JSON.stringify(body) : null;
    const h = Object.assign({ 'Content-Type': 'application/json' }, headers || {});
    if (COOKIE) h['Cookie'] = COOKIE;
    const res = await fetch(url, { method, headers: h, body: data, redirect: 'manual' });
    const sc = res.headers.get('set-cookie');
    if (sc) COOKIE = sc.split(';')[0];
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch (e) {}
    return { status: res.status, json };
  })();
}

function b64url(buf) {
  return Buffer.from(buf).toString('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
}
function forgeOld(payload) {
  const secret = 'fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod';
  const header = { alg: 'HS256', typ: 'JWT' };
  const now = Date.now();
  const body = Object.assign({ iatMs: now, iat: Math.floor(now / 1000), exp: Math.floor((now + 86400000) / 1000) }, payload);
  const data = `${b64url(JSON.stringify(header))}.${b64url(JSON.stringify(body))}`;
  const sig = crypto.createHmac('sha256', secret).update(data).digest('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
  return `${data}.${sig}`;
}

async function main() {
  const out = [];
  const ok = (n, p, d) => out.push({ n, p, d });

  // 1. 旧硬编码密钥伪造 ADMIN → 线上必须拒绝
  const forged = forgeOld({ username: 'admin', userId: 1, role: 'ADMIN' });
  let r = await req('GET', '/api/admin/overview', null, { Authorization: 'Bearer ' + forged });
  const blocked = !(r.json && r.json.code === 200 && r.json.data && typeof r.json.data.totalUsers === 'number');
  ok('线上·旧密钥伪造令牌被拒', blocked, `code=${r.json && r.json.code}, msg=${r.json && r.json.message}`);

  // 2. 无 token 访问 admin → 拒绝
  r = await req('GET', '/api/admin/overview');
  ok('线上·未授权访问被拒', r.json && r.json.code === 401, `code=${r.json && r.json.code}`);

  // 3. 内部告警端点（用旧硬编码令牌）→ 必须禁用(401)
  r = await req('POST', '/api/internal/alerts/dispatch', { title: 't', content: 'c' }, { 'x-alert-token': 'fresh-demo-alert-token' });
  ok('线上·内部告警端点已禁用', r.status === 401 || (r.json && r.json.code === 401), `status=${r.status}, code=${r.json && r.json.code}`);

  // 4. 真实管理员登录（密码已迁移为哈希）仍可用
  r = await req('POST', '/api/auth/login', { username: 'admin', password: '123456' });
  const tok = r.json && r.json.data && r.json.data.token;
  ok('线上·真实管理员登录正常', !!tok && r.json.code === 200, `code=${r.json && r.json.code}`);

  // 5. 导出密码脱敏
  if (tok) {
    r = await req('GET', '/api/system/export', null, { Authorization: 'Bearer ' + tok });
    const users = (r.json && r.json.data && r.json.data.users) || [];
    const anyPw = users.some((u) => u && u.password);
    ok('线上·导出密码脱敏', users.length > 0 && !anyPw, `users=${users.length}, anyPw=${anyPw}`);
  }

  console.log('\n===== 线上修复验证结果 =====');
  let all = true;
  for (const x of out) { console.log(`${x.p ? 'PASS' : 'FAIL'}  ${x.n} — ${x.d}`); if (!x.p) all = false; }
  console.log('============================');
  console.log(all ? 'ALL_PASS' : 'HAS_FAILURE');
  process.exit(all ? 0 : 1);
}
main().catch((e) => { console.error('ERR', e); process.exit(2); });
