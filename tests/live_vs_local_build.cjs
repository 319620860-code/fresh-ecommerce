/**
 * 线上（WorkBuddy 共享链接）与本地后端的构建差异对比。
 * 用法：node tests/live_vs_local_build.cjs [sharecode]
 * sharecode 缺省读环境变量 SHARECODE。
 */
const SC = process.argv[2] || process.env.SHARECODE || '';
const TARGETS = { live: 'https://fresh-ecommerce.app.workbuddy.host', local: 'http://127.0.0.1:8081' };
const ACCOUNTS = { shop: 'shop', user: 'user', admin: 'admin' };
const PASSWORD = '123456';

const CASES = [
  ['user', '/api/orders?page=1&size=3', 'phase4 waybillNo in OrderVO'],
  ['user', '/api/orders/FDEMO0001SHIP/cold-chain', 'phase4 order cold-chain endpoint'],
  ['shop', '/api/merchant/suppliers', 'phase2 supplier list'],
  ['shop', '/api/merchant/purchases/batches', 'phase1 batch view'],
  ['shop', '/api/merchant/overview', 'merchant overview baseline'],
];

function withCode(url) {
  if (!SC || TARGETS[url.host] === TARGETS.local) return url.href;
  return url.href + (url.search ? '&' : '?') + 'sharecode=' + SC;
}

async function call(base, path, token) {
  const url = new URL(base + path);
  if (base.includes('workbuddy') && SC) url.search += (url.search ? '&' : '?') + 'sharecode=' + SC;
  const headers = {};
  if (token) headers.Cookie = 'token=' + token;
  const res = await fetch(url, { headers });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch (e) { /* non-JSON */ }
  return { http: res.status, code: json ? json.code : null, json, text };
}

async function login(base, role) {
  const url = base + '/api/auth/login' + (base.includes('workbuddy') && SC ? '?sharecode=' + SC : '');
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: ACCOUNTS[role], password: PASSWORD }),
  }).then(r => r.json()).catch(() => null);
  return res && res.data && res.data.token;
}

function shape(path, r) {
  if (r.http === 404 && r.code === 404) return 'ROUTE_ABSENT(404)';
  if (r.code === 401) return 'AUTH_REJECTED(401)';
  if (!r.json) return 'NON_JSON(' + r.http + ')';
  const d = r.json.data;
  let keys = '';
  if (Array.isArray(d)) keys = d[0] ? Object.keys(d[0]).join(',') : '[]';
  else if (d && d.records) keys = d.records[0] ? Object.keys(d.records[0]).join(',') : '[]';
  else if (d && typeof d === 'object') keys = Object.keys(d).join(',');
  return 'code=' + r.code + ' keys=' + (keys ? keys.slice(0, 220) : String(d).slice(0, 60));
}

(async () => {
  if (!SC && Object.keys(TARGETS).length) console.log('!! sharecode 为空，线上请求将被网关 403 拦截\n');
  const tokens = {};
  for (const [name, base] of Object.entries(TARGETS)) {
    tokens[name] = {};
    for (const role of Object.keys(ACCOUNTS)) {
      tokens[name][role] = await login(base, role);
      console.log(`login ${name}/${role}: ${tokens[name][role] ? 'OK' : 'FAIL'}`);
    }
  }
  console.log('');
  for (const [role, path, note] of CASES) {
    const out = {};
    for (const [name, base] of Object.entries(TARGETS)) {
      out[name] = shape(path, await call(base, path, tokens[name][role]));
    }
    const same = out.live === out.local;
    console.log((same ? 'SAME  ' : 'DIFF  ') + path + '   [' + note + ']');
    console.log('      live : ' + out.live);
    console.log('      local: ' + out.local);
  }
})().catch(e => console.error('FATAL', e.message));
