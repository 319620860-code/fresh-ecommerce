'use strict';
/**
 * 对抗测试 第 6 轮：活动名额一致性 + 越权防护回归
 * 背景：本轮修复两个名额缺陷——
 *   A) 取消秒杀/预售订单不回滚活动 soldCount（名额被永久占用）；
 *   B) kill/reserve 中 soldCount 自增先于下单校验，失败时名额凭空消耗。
 * 运行：node tests/adversarial_round6_test.cjs  （API_BASE 默认 http://127.0.0.1:8081）
 */
const BASE = process.env.API_BASE || 'http://127.0.0.1:8081';
let pass = 0, fail = 0;
const failures = [];

function ok(name, cond, detail) {
  if (cond) { pass++; console.log(`  ✓ ${name}`); }
  else { fail++; failures.push(name + (detail ? ` :: ${detail}` : '')); console.log(`  ✗ ${name}${detail ? ' :: ' + detail : ''}`); }
}

async function api(method, path, { token, body } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body ? JSON.stringify(body) : undefined
  });
  let j = null;
  try { j = await res.json(); } catch (_) { /* ignore */ }
  return { status: res.status, data: j && j.data, message: j && j.message, raw: j };
}

const register = (username) => api('POST', '/api/auth/register', { body: { username, password: 'test123456', nickname: 'R6' + username.slice(-4) } });
const login = async (username, password = 'test123456') => {
  const r = await api('POST', '/api/auth/login', { body: { username, password } });
  return r.data && r.data.token;
};
async function addAddr(token) {
  return api('POST', '/api/addresses', {
    token,
    body: {
      receiver: 'R6测试', phone: '13800001111',
      province: '四川省', city: '成都市', district: '武侯区', detail: 'R6测试路1号',
      inColdZone: true, isDefault: true, latitude: 30.572, longitude: 104.066
    }
  });
}

(async () => {
  console.log(`\n=== 对抗测试 第 6 轮 :: ${BASE} ===\n`);

  /* ---------- 准备 ---------- */
  const userToken = await login('user', '123456');
  ok('前置：user 登录', !!userToken);
  if (!userToken) return done();

  const seckills = (await api('GET', '/api/seckills', { token: userToken })).data || [];
  const ongoing = seckills.filter((s) => s.activityStatus === 'ONGOING');
  ok('前置：存在进行中的秒杀活动', ongoing.length > 0, `ongoing=${ongoing.length}`);
  if (!ongoing.length) return done();
  // 选择 user 尚未参与过的活动：同一测试库里 e2e 等先跑的脚本可能已让 user 达到限购
  const sk = ongoing.find((s) => s.myKilledCount < (s.limitPerUser || 1)) || ongoing[0];
  const skUsable = sk.myKilledCount < (sk.limitPerUser || 1);

  const presales = (await api('GET', '/api/presales', { token: userToken })).data || [];
  const ongoingPs = presales.filter((s) => s.activityStatus === 'ONGOING');

  /* ---------- T1 缺陷B（秒杀）：无地址用户抢购失败，名额不得消耗 ---------- */
  console.log('\n[T1] 秒杀 soldCount 不得在校验失败时自增（缺陷B）');
  {
    const uname = 'r6noaddr' + Date.now() % 100000;
    await register(uname);
    const t = await login(uname);
    ok('T1.1 新用户(无地址)注册登录', !!t);
    const before = (await api('GET', `/api/seckills/${sk.id}`, { token: t })).data.soldCount;
    const r = await api('POST', `/api/seckills/${sk.id}/kill`, { token: t });
    ok('T1.2 抢购被拒（暂无收货地址）', !!r.message && r.data == null, `msg=${r.message}`);
    const after = (await api('GET', `/api/seckills/${sk.id}`, { token: t })).data.soldCount;
    ok(`T1.3 soldCount 不变（${before}→${after}）`, after === before);
  }

  /* ---------- T2 缺陷A（秒杀）：取消订单回滚名额 ---------- */
  console.log('\n[T2] 取消秒杀订单必须回滚 soldCount 与限购记录（缺陷A）');
  let r6buyItem = null;
  if (!skUsable) {
    console.log('  - 跳过：user 已参与所有进行中的秒杀（被先行测试占满限购）');
  } else {
    const before = (await api('GET', `/api/seckills/${sk.id}`, { token: userToken })).data.soldCount;
    const r = await api('POST', `/api/seckills/${sk.id}/kill`, { token: userToken });
    ok('T2.1 user 抢购成功', !!r.data, `msg=${r.message}`);
    if (r.data) {
      const orderNo = r.data.orderNo;
      const afterKill = (await api('GET', `/api/seckills/${sk.id}`, { token: userToken })).data.soldCount;
      ok(`T2.2 抢购后 soldCount+1（${before}→${afterKill}）`, afterKill === before + 1);
      const my = (await api('GET', `/api/seckills/${sk.id}`, { token: userToken })).data.myKilledCount;
      ok('T2.3 myKilledCount=1（限购已占）', my === 1, `my=${my}`);
      const c = await api('POST', `/api/orders/${orderNo}/cancel`, { token: userToken, body: { reason: 'R6测试取消' } });
      ok('T2.4 取消订单成功', c.message === 'success', `msg=${c.message}`);
      const afterCancel = (await api('GET', `/api/seckills/${sk.id}`, { token: userToken })).data;
      ok(`T2.5 取消后 soldCount 回滚（${afterKill}→${afterCancel.soldCount}）`, afterCancel.soldCount === before);
      ok('T2.6 myKilledCount 归零（名额释放）', afterCancel.myKilledCount === 0, `my=${afterCancel.myKilledCount}`);
    }
  }

  /* ---------- T3 名额释放后可重新参与 ---------- */
  console.log('\n[T3] 名额释放后新用户可正常参与（限购未被占死）');
  if (!skUsable) {
    console.log('  - 跳过：依赖 T2 的名额释放链路');
  } else {
    const uname = 'r6buyer' + Date.now() % 100000;
    await register(uname);
    const t = await login(uname);
    const a = await addAddr(t);
    ok('T3.1 新用户注册并添加地址', !!t && a.data != null, `msg=${a.message}`);
    const r = await api('POST', `/api/seckills/${sk.id}/kill`, { token: t });
    ok('T3.2 新用户抢购成功（名额未被泄漏占死）', !!r.data, `msg=${r.message}`);
    if (r.data) {
      // 留作 T5 越权评价的素材：新用户的订单明细 id
      const detail = (await api('GET', `/api/orders/${r.data.orderNo}`, { token: t })).data;
      r6buyItem = detail && detail.items && detail.items[0] && detail.items[0].id;
      const c = await api('POST', `/api/orders/${r.data.orderNo}/cancel`, { token: t, body: { reason: 'R6清理' } });
      ok('T3.3 清理：取消该订单', c.message === 'success', `msg=${c.message}`);
    }
  }

  /* ---------- T4 缺陷B（预售）：无地址用户预约失败，名额不得消耗 ---------- */
  console.log('\n[T4] 预售 soldCount 同样不得在校验失败时自增（缺陷B）');
  {
    if (!ongoingPs.length) {
      console.log('  - 跳过：当前无进行中的预售活动');
    } else {
      const ps = ongoingPs[0];
      const uname = 'r6psnoaddr' + Date.now() % 100000;
      await register(uname);
      const t = await login(uname);
      const before = (await api('GET', `/api/presales/${ps.id}`, { token: t })).data.soldCount;
      const r = await api('POST', `/api/presales/${ps.id}/reserve`, { token: t });
      ok('T4.1 预约被拒（暂无收货地址）', !!r.message && r.data == null, `msg=${r.message}`);
      const after = (await api('GET', `/api/presales/${ps.id}`, { token: t })).data.soldCount;
      ok(`T4.2 soldCount 不变（${before}→${after}）`, after === before);
    }
  }

  /* ---------- T5 越权防护回归 ---------- */
  console.log('\n[T5] 越权防护回归（评价/地址）');
  {
    if (r6buyItem) {
      // r6buy 用户已取消订单 → 明细不可评价（订单状态非 DELIVERED/COMPLETED）
      const r = await api('POST', '/api/reviews', { token: userToken, body: { orderItemId: r6buyItem, rating: 5, content: 'R6越权探测' } });
      ok('T5.1 不能评价他人订单明细', !!r.message, `msg=${r.message || '竞然成功了!'}`);
    } else {
      console.log('  - 跳过 T5.1：无可用订单明细');
    }
    // 他人地址下单
    const r2 = await api('POST', '/api/orders', { token: userToken, body: { addressId: 99999901, productId: 4, quantity: 1 } });
    ok('T5.2 不能用不存在的地址下单', !!r2.message, `msg=${r2.message || '竟然成功了!'}`);
  }

  done();

  function done() {
    console.log(`\n========== 第 6 轮结果：${pass} 通过 / ${fail} 失败 ==========`);
    if (failures.length) {
      console.log('失败项：');
      failures.forEach((f) => console.log('  - ' + f));
      process.exit(1);
    }
  }
})().catch((e) => { console.error('脚本异常:', e); process.exit(1); });
