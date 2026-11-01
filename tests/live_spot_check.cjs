const B = process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host';
async function api(method, path, token, body) {
  const h = { 'Content-Type': 'application/json' };
  if (token) h['X-Auth-Token'] = token;
  const sep = path.includes('?') ? '&' : '?';
  const r = await fetch(B + path + sep + require('./lib/live-site.cjs').scParam(), { method, headers: h, body: body ? JSON.stringify(body) : undefined });
  let j = null;
  try { j = await r.json(); } catch (e) {}
  return j;
}
(async () => {
  const uTok = (await api('POST', '/api/auth/login', null, { username: 'user', password: '123456' })).data.token;
  const sTok = (await api('POST', '/api/auth/login', null, { username: 'shop', password: '123456' })).data.token;
  const aTok = (await api('POST', '/api/auth/login', null, { username: 'admin', password: '123456' })).data.token;
  const checks = [
    ['/api/member/info', uTok, '会员信息'],
    ['/api/coupons/claimable', uTok, '可领券'],
    ['/api/coupons/my', uTok, '我的券'],
    ['/api/merchant/fulfillment/sla', sTok, '商家履约SLA'],
    ['/api/merchant/sla-alerts', sTok, '商家SLA告警'],
    ['/api/admin/stats/analytics', aTok, '运营分析'],
    ['/api/admin/fulfillment/sla', aTok, '平台履约SLA'],
    ['/api/cold-chain/temperature?productId=3', sTok, '温控记录'],
    ['/api/cold-chain/zones', sTok, '温区选项']
  ];
  let pass = 0, fail = 0;
  for (const [p, t, name] of checks) {
    const j = await api('GET', p, t);
    if (j && j.code === 200) { pass++; console.log('  OK ' + name); }
    else { fail++; console.log('  FAIL ' + name + ' -> ' + JSON.stringify(j).slice(0, 90)); }
  }
  console.log('补充抽查: ' + pass + ' 通过 / ' + fail + ' 失败');
})();
