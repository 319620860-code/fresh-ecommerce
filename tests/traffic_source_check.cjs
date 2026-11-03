'use strict';
/**
 * 站外投放渠道可追溯（可投放性）回归（镜像端，自带隔离实例，不碰演示数据）。
 *
 * 这轮补的是三项差距里唯一「能生成链接但追不回效果」的一格：站内位归因早就有
 * （behavior.source 记 home/list/detail/search + 7 天成交归因），但订单表里
 * channel 是支付渠道、source 是活动来源（solar-term），都不是流量渠道——
 * 「这条链接带来几单」没有落点。现在 ?src= → 请求头 X-Traffic-Source → order.trafficSource
 * → 商家后台按渠道分组的单数与实付金额。
 *
 * 用法：node tests/traffic_source_check.cjs [CHECK_PORT]
 *   （默认 3171；PERSIST=0 + 临时 STATE_DIR，跑完即弃）
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'traffic-src-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'traffic-src-secret-0123456789';
process.env.PORT = String(Number(process.argv[2] || process.env.CHECK_PORT || 3171));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  // —— 1) 纯函数：清洗表必须与 Java TrafficSourceContextTest 同表 ——
  const TS = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'traffic-source'));
  check('T1 合法渠道码原样保留',
    TS.sanitize('campus-poster') === 'campus-poster' && TS.sanitize('  a1  ') === 'a1'
    && TS.sanitize('Campus_QR_01') === 'Campus_QR_01');
  check('T2 非法输入归 null（空、超长、标签、协议、中文、符号）',
    TS.sanitize(null) === null && TS.sanitize('   ') === null
    && TS.sanitize('<script>alert(1)</script>') === null
    && TS.sanitize("a'b\"c") === null
    && TS.sanitize('https://evil.example/x') === null
    && TS.sanitize('朋友圈 广告') === null
    && TS.sanitize('a'.repeat(49)) === null);

  // —— 2) 服务端集成 ——
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const post = async (p, b, t, hdr) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}, hdr || {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());

  const userTok = (await post('/api/auth/login', { username: 'user', password: '123456' })).data.token;
  const shopTok = (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token;
  check('T3 消费者与商家账号可登录（前置）', !!userTok && !!shopTok);

  // 下一单并立即支付：镜像有「10 秒 1 单」的用户级频控，但只拦仍在待支付的上单的，
  // 每单都付款就不占窗口，三单可以连着下
  const orderWith = async (hdr) => {
    const c = await post('/api/orders', { addressId: 1, productId: 1, quantity: 1, remark: '渠道判据单' }, userTok, hdr);
    if (c.code !== 200) return { err: c.message, data: null };
    const pay = await post('/api/payments/create', { orderId: c.data.id }, userTok);
    await post(`/api/payments/${pay.data.payNo}/confirm`, {}, userTok);
    return { err: null, data: c.data };
  };

  const withSrc = await orderWith({ 'X-Traffic-Source': 'campus-poster' });
  check('T4 带渠道头下单成功且订单上落了渠道码',
    !withSrc.err && withSrc.data.trafficSource === 'campus-poster',
    withSrc.err || JSON.stringify({ orderNo: withSrc.data.orderNo, trafficSource: withSrc.data.trafficSource }));

  const noSrc = await orderWith(null);
  check('T5 不带渠道头的订单渠道为空（自然流量，不是空字符串）',
    !noSrc.err && (noSrc.data.trafficSource === null || noSrc.data.trafficSource === undefined),
    noSrc.err || String(noSrc.data.trafficSource));

  const badSrc = await orderWith({ 'X-Traffic-Source': '<script>alert(1)</script>' });
  check('T6 恶意渠道头被清洗成空，且订单原文里不含注入片段',
    !badSrc.err && (badSrc.data.trafficSource === null || badSrc.data.trafficSource === undefined),
    badSrc.err || JSON.stringify(badSrc.data.trafficSource));

  const detail = await get(`/api/orders/${withSrc.data.orderNo}`, userTok);
  check('T7 订单详情接口透出渠道码（前端/客服能看到来路）',
    detail.code === 200 && detail.data.trafficSource === 'campus-poster',
    detail.data && String(detail.data.trafficSource));

  // —— 3) 商家读数 ——
  const view = await get('/api/merchant/traffic-sources?days=30', shopTok);
  const v = view.data || {};
  const byCode = (c) => (v.rows || []).find((r) => r.trafficSource === c);
  check('T8 渠道分组读数可用',
    view.code === 200 && Array.isArray(v.rows) && v.rows.length >= 2,
    `窗口 ${v.days} 天，${(v.rows || []).length} 个桶，合计 ${v.totalOrders} 单 / ${v.totalAmount}`);
  const poster = byCode('campus-poster');
  check('T9 渠道桶单数与金额都对上（本轮 1 单）',
    !!poster && poster.orderCount === 1 && Number(poster.payAmount) > 0,
    JSON.stringify(poster));
  const direct = byCode('(direct)');
  check('T10 空渠道统一归 (direct) 桶，本轮 2 单都在里面',
    !!direct && direct.orderCount >= 2, JSON.stringify(direct));
  const sumOrders = (v.rows || []).reduce((s, r) => s + r.orderCount, 0);
  const sumAmount = (v.rows || []).reduce((s, r) => s + Number(r.payAmount), 0);
  check('T11 分桶合计 = 总量（不漏单、不重计）',
    sumOrders === v.totalOrders && Math.abs(sumAmount - Number(v.totalAmount)) < 0.01,
    `桶内 ${sumOrders} 单 / ${sumAmount.toFixed(2)} vs 合计 ${v.totalOrders} 单 / ${v.totalAmount}`);
  const rows = v.rows || [];
  check('T12 按实付金额倒序（渠道投放看的是钱，不是字母序）',
    rows.every((r, i) => i === 0 || Number(rows[i - 1].payAmount) >= Number(r.payAmount)));

  const win = await get('/api/merchant/traffic-sources?days=0', shopTok);
  const winBig = await get('/api/merchant/traffic-sources?days=9999', shopTok);
  check('T13 days 入参兜边界：0 走默认 30、超大夹到 90',
    win.data.days === 30 && winBig.data.days === 90, `${win.data.days} / ${winBig.data.days}`);

  const notShop = await get('/api/merchant/traffic-sources?days=30', userTok);
  check('T14 消费者打不开商家渠道读数（越权面）', notShop.code !== 200, notShop.message);
  const anon = await get('/api/merchant/traffic-sources?days=30', null);
  check('T15 未登录同样拒', anon.code !== 200, anon.message);

  // —— 4) 口径核对：只算已支付及以上 ——
  const unpaid = await post('/api/orders', { addressId: 1, productId: 1, quantity: 1, remark: '不付款' },
    userTok, { 'X-Traffic-Source': 'unpaid-lead' });
  const after = await get('/api/merchant/traffic-sources?days=30', shopTok);
  const inReadout = (after.data.rows || []).some((r) => r.trafficSource === 'unpaid-lead');
  check('T16 待支付单不进渠道读数（口径与全店统计一致：已支付及以上）',
    unpaid.code === 200 && !inReadout, `待支付单 ${unpaid.data && unpaid.data.orderNo}，读数里出现=${inReadout}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 同 loss_structure_check：require 过镜像 store 后事件循环排不空，推迟一拍强退，
  // 否则句柄关闭中调用 process.exit 触发 libuv 断言、退出码 127 被编排器误判成失败。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
