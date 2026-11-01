'use strict';
/**
 * 「模拟 → 真实」落地能力回归探针（对隔离实例跑，默认 http://127.0.0.1:3121）
 *
 * 必须在「净实例」上跑：本探针自己会消耗夹具——冷链项注入一次超温样本后该商品就建不了冷链单，
 * 提现项把唯一一张待审核提现单批掉后就再没有可登记的。同一个实例连跑第二次必然假红
 * （实测第二轮：冷链温度真实上报 / 提现打款凭证登记 双双 FAIL）。
 *
 * 覆盖 12 项：
 *   1 地址区县由高德校准        2 支付宝待支付单对账        3 骑手端配送上报（令牌）
 *   3b 上报外链 sharecode       4 冷链温度真实上报          5 提现打款凭证登记
 *   6 支付偏好持久化            7 真实天气与节令因子        8 支付宝真实通道在位
 *
 * 用法（探针与实例共用一份配置，且一个实例只跑一轮——第二轮会因提现单/冷链批次已消耗而假 FAIL）：
 *   SMS_PROVIDER=mock PROBE_TARGET=web-online node tests/payload_env_run.cjs &
 *   BASE=http://127.0.0.1:3121 node tests/real_capability_check.cjs
 * 判据：全部 PASS 才退出 0；任何一项 FAIL 打印实际响应片段。
 */
const BASE = process.env.BASE || 'http://127.0.0.1:3121';
const results = [];

/**
 * 被测实例可能是用 web-online/runtime.env 起的，探针自身进程却没有那份环境变量。
 * 取配置按「进程环境变量 → 载荷 runtime.env」优先，保证期望值与服务端同源。
 */
const PAYLOAD_ENV = (() => {
  try {
    const text = require('fs').readFileSync(
      require('path').resolve(__dirname, '..', 'web-online', 'runtime.env'), 'utf8'
    ).replace(/\r/g, '');
    const out = {};
    for (const line of text.split('\n')) {
      const m = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$/);
      if (m) out[m[1]] = m[2].trim().replace(/^"(.*)"$/, '$1');
    }
    return out;
  } catch {
    return {};
  }
})();
function cfg(key) {
  // 与实例启动脚本同一口径：显式定义（哪怕为空）优先于载荷文件，未定义才回落
  const v = process.env[key] !== undefined ? process.env[key] : PAYLOAD_ENV[key];
  return String(v || '').trim();
}

function rec(name, ok, detail) {
  results.push({ name, ok, detail });
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name} | ${detail}`);
}

async function api(path, { method = 'GET', token, body } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: Object.assign(
      { 'Content-Type': 'application/json' },
      token ? { Authorization: 'Bearer ' + token } : {}
    ),
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch (e) { /* 保留原文用于诊断 */ }
  return { status: res.status, json, text };
}

const login = async (username) => {
  const r = await api('/api/auth/login', { method: 'POST', body: { username, password: '123456' } });
  if (!r.json || !r.json.data || !r.json.data.token) throw new Error('登录失败 ' + username + ' ' + r.text.slice(0, 120));
  return r.json.data;
};

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  const user = await login('user');
  const shop = await login('shop');
  const admin = await login('admin');

  /* ---------- 1 地址区县由高德校准 ---------- */
  const stamp = Date.now();
  const add = await api('/api/addresses', {
    method: 'POST', token: user.token,
    body: {
      // 必须故意填错区县：routes/user.js 只在「高德返回值 ≠ 手填」时改写并记 regionSource，
      // 手填本来就对时 regionSource 恒为空，老写法把这条正确行为判成了失败
      receiver: '校准测试', phone: '13800001234', province: '四川省', city: '成都',
      district: '锦江区', detail: `科华北路 ${stamp % 1000} 号`, isDefault: false
    }
  });
  const list = await api('/api/addresses', { token: user.token });
  const created = (list.json.data || []).find((a) => a.receiver === '校准测试');
  rec('地址区县高德校准',
    !!created && /区$|市$|县$/.test(created.district || '') && created.regionSource === 'amap'
    && created.district !== '锦江区',
    created ? `district=${created.district} regionSource=${created.regionSource} cold=${created.inColdZone}`
      : `未建出地址：${add.text.slice(0, 120)}`);

  /* ---------- 建单：演示渠道支付 → 发货，为 2/3/4 提供在途单 ---------- */
  const addrId = created ? created.id : (list.json.data[0] || {}).id;
  const order = await api('/api/orders', {
    method: 'POST', token: user.token, body: { addressId: addrId, productId: 1, quantity: 1 }
  });
  const orderNo = order.json && order.json.data && order.json.data.orderNo;
  rec('下单', !!orderNo, orderNo || order.text.slice(0, 160));
  if (!orderNo) { finish(); return; }

  /* ---------- 2 支付宝对账扫描（真实网关查询，未支付单应查得到但不入账） ---------- */
  const payAli = await api('/api/payments/create', {
    method: 'POST', token: user.token, body: { orderId: order.json.data.id, channel: 'ALIPAY' }
  });
  const aliOk = payAli.json && payAli.json.data && payAli.json.data.channel === 'ALIPAY';
  const rec1 = await api('/api/admin/payment-reconcile/scan', { method: 'POST', token: admin.token });
  const rd = rec1.json && rec1.json.data;
  rec('支付宝对账扫描查网关',
    !!aliOk && !!rd && rd.enabled === true && Number(rd.checked) >= 1 && Number(rd.settled) === 0,
    rd ? `enabled=${rd.enabled} checked=${rd.checked} settled=${rd.settled}` : rec1.text.slice(0, 160));

  /* ---------- 演示渠道支付并推进到在途 ---------- */
  await sleep(11000); // 同一用户下单频控 10 秒
  const payWx = await api('/api/payments/create', {
    method: 'POST', token: user.token, body: { orderId: order.json.data.id, channel: 'WECHAT' }
  });
  const payNo = payWx.json && payWx.json.data && payWx.json.data.payNo;
  const confirm = await api(`/api/payments/${payNo}/confirm`, { method: 'POST', token: user.token });
  rec('演示渠道支付', !!confirm.json && confirm.json.code === 200, confirm.text.slice(0, 100));

  await api(`/api/orders/${orderNo}/picking`, { method: 'POST', token: shop.token });
  await api(`/api/orders/${orderNo}/picking-done`, { method: 'POST', token: shop.token });
  const ship = await api(`/api/orders/${orderNo}/ship`, { method: 'POST', token: shop.token, body: {} });
  rec('商家发货', !!ship.json && ship.json.code === 200, ship.text.slice(0, 140));

  /* ---------- 3 骑手端上报（订单级令牌） ---------- */
  const link = await api(`/api/merchant/orders/${orderNo}/report-link`, { token: shop.token });
  const token = link.json && link.json.data && link.json.data.token;
  const info = await api(`/api/delivery/${orderNo}/report-info?token=${encodeURIComponent(token || '')}`, { token: user.token });
  const badToken = await api(`/api/delivery/${orderNo}/report-info?token=deadbeef`);
  const rep = await api(`/api/delivery/${orderNo}/report`, {
    method: 'POST', body: { token, event: 'NODE' }
  });
  rec('骑手上报链路',
    !!token && info.json && info.json.code === 200 && !!info.json.data.shopName
      && badToken.json && badToken.json.code !== 200
      && rep.json && rep.json.code === 200 && !!rep.json.data.node,
    `token=${!!token} 越权拒绝=${badToken.json && badToken.json.message} 节点=${rep.json && rep.json.data && rep.json.data.node}`);

  /* ---------- 3b 上报外链的 sharecode（线上网关要求，本地不该有） ---------- */
  const wantShare = (() => {
    const direct = cfg('PUBLIC_SHARE_CODE');
    if (direct) return direct;
    const m = cfg('ALIPAY_RETURN_URL').match(/[?&]sharecode=([^&]+)/);
    return m ? decodeURIComponent(m[1]) : '';
  })();
  const gotShare = (() => {
    const p = (link.json && link.json.data && link.json.data.path) || '';
    const m = p.match(/sharecode=([^&]*)/);
    return m ? decodeURIComponent(m[1]) : '';
  })();
  // 只报长度，不外泄 sharecode 原文
  rec('上报外链 sharecode 跟随站点', gotShare === wantShare,
    `站点要求=${wantShare ? `带(${wantShare.length}位)` : '不带'} 链接实际=${gotShare ? `带(${gotShare.length}位)` : '不带'}`);

  /* ---------- 4 冷链温度真实上报 ---------- */
  const coldAddr = (list.json.data || []).find((a) => a.inColdZone === 1) || {};
  const coldOrder = await api('/api/orders', {
    method: 'POST', token: user.token, body: { addressId: coldAddr.id, productId: 3, quantity: 1 }
  });
  const coldNo = coldOrder.json && coldOrder.json.data && coldOrder.json.data.orderNo;
  let coldDetail = '未能建冷链单：' + (coldOrder.text || '').slice(0, 120);
  let coldOk = false;
  if (coldNo) {
    const cpay = await api('/api/payments/create', {
      method: 'POST', token: user.token, body: { orderId: coldOrder.json.data.id, channel: 'WECHAT' }
    });
    await api(`/api/payments/${cpay.json.data.payNo}/confirm`, { method: 'POST', token: user.token });
    const ctoken = (await api(`/api/merchant/orders/${coldNo}/report-link`, { token: shop.token })).json.data.token;
    const ok = await api('/api/cold-chain/report', {
      method: 'POST', body: { orderNo: coldNo, token: ctoken, temp: 2, sensorId: 'PROBE-1' }
    });
    const bad = await api('/api/cold-chain/report', {
      method: 'POST', body: { orderNo: coldNo, token: 'wrong', temp: 30 }
    });
    const warn = await api('/api/cold-chain/report', {
      method: 'POST', body: { orderNo: coldNo, token: ctoken, temp: 30 }
    });
    coldOk = ok.json && ok.json.code === 200 && ok.json.data.status === 'OK'
      && bad.json && bad.json.code !== 200
      && warn.json && warn.json.code === 200 && warn.json.data.status === 'WARN';
    coldDetail = `合规=${ok.json && ok.json.data && ok.json.data.status} 令牌拒绝=${bad.json && bad.json.message} 超温=${warn.json && warn.json.data && warn.json.data.status}`;
  }
  rec('冷链温度真实上报', coldOk, coldDetail);

  /* ---------- 5 提现打款凭证登记 ---------- */
  const wds = await api('/api/admin/withdrawals', { token: admin.token });
  const applied = (wds.json.data || []).find((w) => w.status === 'APPLIED');
  let wdOk = false;
  let wdDetail = '没有待审核提现单';
  if (applied) {
    const serial = 'B' + stamp;
    const audit = await api(`/api/admin/withdrawals/${applied.id}/audit`, {
      method: 'POST', token: admin.token, body: { approve: true, remark: '探针打款', bankSerialNo: serial }
    });
    const back = await api('/api/merchant/funds/withdrawals', { token: shop.token });
    const row = (back.json.data || []).find((w) => w.id === applied.id);
    wdOk = audit.json && audit.json.code === 200 && !!row && row.bankSerialNo === serial && !!row.paidAt;
    wdDetail = row ? `bankSerialNo=${row.bankSerialNo} paidAt=${row.paidAt}` : audit.text.slice(0, 120);
  }
  rec('提现打款凭证登记', wdOk, wdDetail);

  /* ---------- 6 支付偏好持久化 + 真实天气因子 ---------- */
  const pref = await api('/api/payments/preference', {
    method: 'POST', token: user.token, body: { channel: 'WECHAT', autoPay: true }
  });
  const prefBack = await api('/api/payments/preference', { token: user.token });
  rec('支付偏好落库',
    pref.json && pref.json.code === 200 && prefBack.json && prefBack.json.data.channel === 'WECHAT'
      && prefBack.json.data.autoPay === true,
    JSON.stringify(prefBack.json && prefBack.json.data));

  const fc = await api('/api/merchant/sales-forecast?horizon=7', { token: shop.token });
  const fd = fc.json && fc.json.data;
  rec('真实天气与节令因子',
    !!fd && fd.holidayEnabled === true && typeof fd.weatherEnabled === 'boolean'
      && (fd.adjustNotes || []).some((n) => /周末|春节|情人节|国庆|圣诞|元旦|降雨|雷雨|大雨|中雨|雪|雾/.test(n || '')),
    fd ? `weather=${fd.weatherEnabled} notes=${(fd.adjustNotes || []).filter(Boolean).slice(0, 4).join(',')}` : fc.text.slice(0, 120));

  /* ---------- 7 真实支付宝通道仍在位（退款出金的前置） ---------- */
  const chs = await api('/api/payments/channels', { token: user.token });
  const ali = (chs.json.data.channels || []).find((c) => c.code === 'ALIPAY');
  rec('支付宝真实通道在位', !!ali && ali.enabled === true && ali.demo === false,
    ali ? `enabled=${ali.enabled} demo=${ali.demo}` : chs.text.slice(0, 120));

  finish();
})().catch((e) => {
  console.error('探针异常:', e);
  process.exit(1);
});

function finish() {
  const failed = results.filter((r) => !r.ok);
  console.log(`\n合计 ${results.length} 项，PASS ${results.length - failed.length}，FAIL ${failed.length}`);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(failed.length ? 1 : 0), 250);
}
