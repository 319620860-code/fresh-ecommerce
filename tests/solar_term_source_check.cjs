'use strict';
/**
 * 节气秒杀来源回归测试（镜像端）
 *
 * 背景：前端「采纳为节气秒杀」把 source='solar-term' 发给 POST /api/merchant/activities，
 * 「我的活动」页的角标与 SOLAR 筛选都只认这个字段。d18 之前 Java 侧实体/VO/建表全没有这列，
 * 真后端把采纳请求里的 source 直接丢掉，SOLAR 页签永远是空表——本 check 与
 * tests/solar_term_seckill_e2e.py（Java/镜像双侧）钉同一套语义，任一侧改坏都会红。
 *
 * 用法：node tests/solar_term_source_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'solar-term-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'solar-term-secret-0123456789abcd';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3163));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}
const at = (min) => {
  const d = new Date(Date.now() + min * 60e3);
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
};

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const call = async (method, p, b, t) => (await (await fetch(B + p, {
    method,
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: b === undefined ? undefined : JSON.stringify(b)
  })).json());
  const post = (p, b, t) => call('POST', p, b, t);
  const put = (p, b, t) => call('PUT', p, b, t);
  const del = (p, t) => call('DELETE', p, undefined, t);
  const get = (p, t) => call('GET', p, undefined, t);

  const shopTok = (await post('/api/auth/login', { username: 'shop', password: '123456', role: 'MERCHANT' })).data.token;
  const adminTok = (await post('/api/auth/login', { username: 'admin', password: '123456' })).data.token;
  check('0 商家 shop / 管理员 admin 登录可用', !!shopTok && !!adminTok);
  if (!shopTok || !adminTok) {
    console.log('\n合计 1 项，PASS 0，FAIL 1');
    setTimeout(() => process.exit(1), 250);
    return;
  }

  const own = db.state.products.filter((p) => p.merchantId === 1 && p.status === 1);
  const pid = own[0] && own[0].id;
  const pid2 = own[1] && own[1].id;
  check('0b 本店在售商品夹具就绪', !!pid && !!pid2, `productIds=${pid}/${pid2}`);
  if (!pid || !pid2) {
    console.log('\n合计 2 项，PASS 1，FAIL 1');
    setTimeout(() => process.exit(1), 250);
    return;
  }

  const form = (extra) => Object.assign({
    type: 'SECKILL', productId: pid, title: '霜降·节气秒杀', price: 9.9, stock: 20,
    limitPerUser: 2, startTime: at(60), endTime: at(150)
  }, extra || {});

  // ---------- I 采纳写入与回显 ----------
  const c1 = await post('/api/merchant/activities', form({ source: 'solar-term' }), shopTok);
  const sid = (c1.data || {}).id;
  check('1 采纳（带 source）创建成功且响应回显 source',
    c1.code === 200 && c1.data.source === 'solar-term', JSON.stringify(c1.data || c1.message).slice(0, 90));
  const listA = ((await get('/api/merchant/activities', shopTok)).data || []);
  const rowA = listA.find((x) => x.id === sid && x.type === 'SECKILL');
  check('2 商家列表透出 source，前端角标有依据', !!rowA && rowA.source === 'solar-term',
    rowA ? `source=${rowA.source}` : '列表里没有这场');
  const solar = listA.filter((x) => x.type === 'SECKILL' && x.source === 'solar-term').map((x) => x.id);
  check('3 SOLAR 页签（ActivityMine 的筛选规则）能命中这场', solar.indexOf(sid) >= 0, `命中 ${solar.length} 行`);

  const c2 = await post('/api/merchant/activities',
    form({ type: 'PRESALE', productId: pid2, price: 12.5, deliveryTime: at(2880), source: 'solar-term' }), shopTok);
  check('4 预售采纳同样写 source（presale_activity 一视同仁）',
    c2.code === 200 && (c2.data || {}).source === 'solar-term', (c2.data || {}).source);

  // ---------- K 归一化与边界 ----------
  const c3 = await post('/api/merchant/activities', form({ title: '商家自建秒杀' }), shopTok);
  check('5 不传 source → null（自建活动不进 SOLAR）',
    c3.code === 200 && c3.data.source === null, `source=${JSON.stringify(c3.data.source)}`);
  const c4 = await post('/api/merchant/activities', form({ title: '空串来源', source: '' }), shopTok);
  check('6 空串 source 归一为 null', c4.code === 200 && c4.data.source === null, `id=${c4.data.id}`);
  const c5 = await post('/api/merchant/activities', form({ title: '空格来源', source: '   ' }), shopTok);
  check('7 纯空格 source 归一为 null（与 Java trim 同口径，不存成 "   "）',
    c5.code === 200 && c5.data.source === null, `source=${JSON.stringify(c5.data.source)}`);
  const c6 = await post('/api/merchant/activities',
    form({ title: '超长来源', source: 'solar-term-超长超长超长超长超长超长超长' }), shopTok);
  check('8 超长 source 被边界拒掉（与 Java @Size(max=20) 同判据）',
    c6.code !== 200 && /来源/.test(String(c6.message || '')), String(c6.message || ''));
  const c7 = await post('/api/merchant/activities', form({ title: '自定义来源', source: 'self-made-tag' }), shopTok);
  check('8b 非枚举 source 被边界拒掉（取值域只有 solar-term，与 Java normalizeSource 同口径）',
    c7.code !== 200 && /来源/.test(String(c7.message || '')), String(c7.message || ''));

  // ---------- L 改期不丢来源 ----------
  const u1 = await put(`/api/merchant/activities/${sid}?type=SECKILL`,
    form({ title: '霜降·节气秒杀·改期', price: 8.8, stock: 12, startTime: at(90), endTime: at(180) }), shopTok);
  check('9 编辑（只改标题/排期）后响应与列表都仍带 source',
    u1.code === 200 && u1.data.source === 'solar-term'
      && (((await get('/api/merchant/activities', shopTok)).data || []).find((x) => x.id === sid) || {}).source === 'solar-term',
    `resp=${u1.data && u1.data.source}`);
  const u2 = await put(`/api/merchant/activities/${c3.data.id}?type=SECKILL`,
    form({ title: '自建活动冒领来源', source: 'solar-term' }), shopTok);
  const rowU = ((await get('/api/merchant/activities', shopTok)).data || []).find((x) => x.id === c3.data.id);
  check('10 PUT 里塞 source 不生效（来源只能由采纳时写入）',
    u2.code === 200 && rowU && rowU.source === null, `列表 source=${JSON.stringify(rowU && rowU.source)}`);

  // ---------- M 消费者端：角标字段与节气专场接口 ----------
  // 口径变更（2026-11-02 消费者端加节气专场页）：source 从「前台不外泄」改成「必须透出」，
  // 卡片角标与专场页只认这个字段。与 Java 的 /api/seckills、/api/seckills/solar-term 同判据。
  const sk = ((await get('/api/seckills')).data || []);
  const skRow = sk.find((x) => x.id === sid);
  check('11 前台能看到这场节气秒杀', !!skRow, `共 ${sk.length} 场`);
  check('12 前台行透出 source=solar-term（卡片节气角标的唯一依据）',
    !!skRow && skRow.source === 'solar-term', `source=${skRow && skRow.source}`);
  const plainRow = sk.find((x) => x.id === c3.data.id);
  check('13 自建场次前台是 null（不会误挂节气角标）',
    !!plainRow && (plainRow.source === null || plainRow.source === undefined),
    `source=${plainRow && JSON.stringify(plainRow.source)}`);

  const page = (await get('/api/seckills/solar-term')).data || {};
  check('14 专场接口免登录可读且页头上下文齐全',
    page.termName && page.season && page.seasonLabel && page.theme && page.tip && page.nextTermName,
    `${page.termName} / ${page.seasonLabel} / 下一 ${page.nextTermName}`);
  check('15 主标题是「节气 · 主题」形态',
    page.displayName === `${page.termName} · ${page.theme}`, page.displayName);
  const items = page.items || [];
  check('16 专场只收 source=solar-term 的场次',
    items.length > 0 && items.every((x) => x.source === 'solar-term'), `${items.length} 行`);
  check('17 专场不收已结束场次',
    items.every((x) => x.activityStatus !== 'ENDED'), items.map((x) => x.activityStatus).join('/'));
  check('18 本场节气秒杀进了专场列表且 matchedCount 对得上',
    items.some((x) => x.id === sid) && page.matchedCount === items.length,
    `matched=${page.matchedCount} items=${items.length}`);
  check('19 专场卡片带抢购三要素（价格/库存/倒计时）',
    items.every((x) => x.seckillPrice != null && x.seckillStock != null && x.remainSeconds != null),
    JSON.stringify(items[0] ? { p: items[0].seckillPrice, s: items[0].seckillStock, t: items[0].remainSeconds } : {}));

  // ---------- N 跨商家隔离 ----------
  const uname = `solar${Date.now() % 1000000}`;
  const reg = await post('/api/auth/register', {
    username: uname, password: '123456', phone: `139${String(Date.now() % 100000000).padStart(8, '0')}`, role: 'MERCHANT'
  });
  const bTok = (await post('/api/auth/login', { username: uname, password: '123456', role: 'MERCHANT' })).data.token;
  const bm = ((await get('/api/admin/merchants?page=1&size=100', adminTok)).data.records || [])
    .find((x) => x.username === uname);
  check('14 B 店自助入驻并可被后台定位', reg.code === 200 && !!bTok && !!bm,
    `merchantId=${bm && bm.id}`);
  if (bm) {
    const aud = await put(`/api/admin/merchants/${bm.id}/audit?action=approve&remark=%E5%9B%9E%E5%BD%92%E6%94%BE%E8%A1%8C`, {}, adminTok);
    const bList = await get('/api/merchant/activities', bTok);
    check('15 放行后 B 店进入商家态（空列表，不含 A 店活动）',
      aud.code === 200 && bList.code === 200 && !(bList.data || []).some((x) => x.id === sid),
      `${bList.code} / ${(bList.data || []).length} 行 / ${String(bList.message || '')}`);
    const hijack = await put(`/api/merchant/activities/${sid}?type=SECKILL`, form({ title: 'B 店越权改名', price: 1 }), bTok);
    check('16 B 店改 A 店节气活动被拒', hijack.code !== 200, String(hijack.message || ''));
    const after = ((await get('/api/merchant/activities', shopTok)).data || []).find((x) => x.id === sid);
    check('17 越权请求后 A 店活动的 source 与标题都没被动过',
      !!after && after.source === 'solar-term' && after.title === '霜降·节气秒杀·改期',
      after ? `source=${after.source} title=${after.title}` : '活动消失');
    const bDel = await del(`/api/merchant/activities/${sid}?type=SECKILL`, bTok);
    check('18 B 店停 A 店活动同样被拒', bDel.code !== 200, String(bDel.message || ''));
  }

  // ---------- O 停用保来源 ----------
  const off = await del(`/api/merchant/activities/${sid}?type=SECKILL`, shopTok);
  const offRow = ((await get('/api/merchant/activities', shopTok)).data || []).find((x) => x.id === sid);
  check('19 停用后记录仍在列表且保留 source（治理侧可追溯采纳来源）',
    off.code === 200 && !!offRow && offRow.status === 0 && offRow.source === 'solar-term',
    offRow ? `status=${offRow.status} source=${offRow.source}` : '记录消失');
  // 停用即收回上架权：前台列表 / 详情 / 专场三处都要消失。镜像此前漏了 status 过滤，
  // 停用场在演示站仍可被抢到（Java 的 listActivities 一直有这道过滤），本条把两侧钉成同一口径。
  const skAfter = ((await get('/api/seckills')).data || []).filter((x) => x.id === sid);
  check('20 停用后不再出现在前台秒杀列表', skAfter.length === 0, `残留 ${skAfter.length} 行`);
  const pgAfter = (((await get('/api/seckills/solar-term')).data || {}).items || []).filter((x) => x.id === sid);
  check('21 停用后不再出现在节气专场', pgAfter.length === 0, `残留 ${pgAfter.length} 行`);
  const detAfter = await get(`/api/seckills/${sid}`);
  check('22 停用后活动详情不可读', detAfter.code !== 200, String(detAfter.message || ''));

  // ---------- P 埋点旁路（专场页匿名上报不能被 401 踢到登录页） ----------
  const srcTag = `solar-check-${Date.now() % 1000000}`;
  const anonB = await post('/api/behaviors', { productId: pid, type: 'VIEW', source: srcTag });
  check('23 未登录上报埋点返回 200（不是 401，否则前端会清登录态跳登录页）',
    anonB.code === 200, `${anonB.code} ${String(anonB.message || '')}`);
  const userTok = (await post('/api/auth/login', { username: 'user', password: '123456' })).data?.token;
  const authB = await post('/api/behaviors', { productId: pid, type: 'CLICK', source: srcTag }, userTok);
  check('24 登录用户上报埋点返回 200', !!userTok && authB.code === 200, String(authB.message || ''));

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里 keep-alive 句柄还没关，立刻 process.exit()
  // 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
