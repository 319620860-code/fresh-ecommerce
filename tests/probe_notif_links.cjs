#!/usr/bin/env node
/** probe_notif_links.cjs — 诊断 journey J1.3/J1.5/J2 失败：dump 三账号通知的 type/title/link */
const BASE = 'http://127.0.0.1:8081';
async function api(method, p, token, body) {
  const r = await fetch(BASE + p, { method, headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) }, body: body ? JSON.stringify(body) : undefined });
  return r.json();
}
(async () => {
  for (const u of ['user', 'admin', 'shop']) {
    const l = await api('POST', '/api/auth/login', null, { username: u, password: '123456' });
    const d = await api('GET', '/api/notifications', l.data.token);
    const list = d.data?.records || d.data || [];
    console.log(`\n=== ${u}: ${list.length} 条（显示前 25）===`);
    for (const n of list.slice(0, 25)) console.log(`  [${n.type}] ${n.title} → ${n.link}`);
  }
})();
