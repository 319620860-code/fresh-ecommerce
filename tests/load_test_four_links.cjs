'use strict';
/**
 * 鲜达生鲜 · 四链路压测（首页 / 搜索 / 下单 / 支付）
 *
 * 用法：
 *   node tests/load_test_four_links.cjs                  # 默认 http://localhost:3100
 *   BASE=http://localhost:3000 node tests/load_test_four_links.cjs
 *
 * 说明：
 *   - 读链路（首页 / 搜索）固定并发压满 DURATION 毫秒，统计 QPS / P50 / P95 / P99。
 *   - 写链路受业务频控约束（同一用户 10 秒 1 单），按 8 个演示账号分批下单，
 *     再对支付单做并发创建 + 确认，统计单请求耗时分布。
 *   - 建议对独立实例运行（PORT=3100 PERSIST=0），避免污染演示数据。
 */
const BASE = process.env.BASE || 'http://localhost:3100';
const CONC = Number(process.env.CONC || 32);
const DURATION = Number(process.env.DURATION || 20000);
const USERS = ['user', 'user01', 'user02', 'user03', 'user04', 'user05', 'user06'];

async function call(method, path, { token, body } = {}) {
  const t0 = performance.now();
  const headers = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  let res;
  try {
    res = await fetch(BASE + path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body)
    });
  } catch (e) {
    throw new Error(`NET ${e.message}`);
  }
  const text = await res.text();
  const ms = performance.now() - t0;
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    /* 非 JSON 响应按 HTTP 状态判定 */
  }
  if (!res.ok || (json && json.code !== 200)) {
    throw new Error((json && json.message) || `HTTP ${res.status}`);
  }
  return { ms, data: json ? json.data : null };
}

function pct(sorted, p) {
  if (!sorted.length) return 0;
  const i = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[i];
}

function summarize(name, lat, errs, seconds) {
  const sorted = [...lat].sort((a, b) => a - b);
  const sum = sorted.reduce((s, v) => s + v, 0);
  const base = {
    link: name,
    requests: sorted.length,
    errors: errs.length,
    errorRate: sorted.length + errs.length ? Number(((errs.length / (sorted.length + errs.length)) * 100).toFixed(2)) : 0,
    avgMs: sorted.length ? Number((sum / sorted.length).toFixed(2)) : 0,
    p50Ms: Number(pct(sorted, 50).toFixed(2)),
    p95Ms: Number(pct(sorted, 95).toFixed(2)),
    p99Ms: Number(pct(sorted, 99).toFixed(2)),
    maxMs: Number(pct(sorted, 100).toFixed(2)),
    sampleErrors: errs.slice(0, 3)
  };
  // 写链路受业务频控限制，QPS 不代表容量，置 null
  base.qps = seconds ? Number((sorted.length / seconds).toFixed(1)) : null;
  return base;
}

async function runRead(name, fn) {
  const lat = [];
  const errs = [];
  const deadline = Date.now() + DURATION;
  async function worker() {
    while (Date.now() < deadline) {
      try {
        const { ms } = await fn();
        lat.push(ms);
      } catch (e) {
        errs.push(e.message);
      }
    }
  }
  await Promise.all(Array.from({ length: CONC }, () => worker()));
  return summarize(name, lat, errs, DURATION / 1000);
}

const readChains = {
  首页: async () => {
    const t0 = performance.now();
    await Promise.all([
      call('GET', '/api/categories'),
      call('GET', '/api/products/hot?limit=8'),
      call('GET', '/api/products/recommend?limit=8')
    ]);
    return { ms: performance.now() - t0 };
  },
  搜索: () => call('GET', '/api/products?keyword=%E8%8B%B9%E6%9E%9C&page=1&size=12'),
  商品详情: () => call('GET', '/api/products/1')
};

async function login(username) {
  const { data } = await call('POST', '/api/auth/login', {
    body: { username, password: '123456' }
  });
  return data.token;
}

async function ensureAddress(token) {
  const current = await call('GET', '/api/addresses', { token });
  if (Array.isArray(current.data) && current.data.length) return current.data[0].id;
  await call('POST', '/api/addresses', {
    token,
    body: {
      receiver: '压测收货人',
      phone: '13800000003',
      province: '四川省',
      city: '成都市',
      district: '武侯区',
      detail: '压测专用地址 1 号',
      inColdZone: 1,
      isDefault: 1
    }
  });
  const created = await call('GET', '/api/addresses', { token });
  if (!Array.isArray(created.data) || !created.data.length) throw new Error('地址创建失败');
  return created.data[0].id;
}

async function pickProducts(count = 4) {
  const [list, presales] = await Promise.all([
    call('GET', '/api/products?size=50'),
    call('GET', '/api/presales')
  ]);
  const blocked = new Set((presales.data || []).map((a) => Number(a.productId)));
  const ids = ((list.data && list.data.records) || [])
    .filter((p) => p.stock >= 20 && !blocked.has(p.id) && Number(p.discountPrice ?? p.price) >= 30)
    .slice(0, count)
    .map((p) => p.id);
  if (!ids.length) throw new Error('可压测商品为空（需在售、非预售、单价 ≥30、库存 ≥20）');
  return ids;
}

async function runWrite() {
  const products = await pickProducts();
  const accounts = [];
  for (const name of USERS) {
    try {
      const token = await login(name);
      const addressId = await ensureAddress(token);
      accounts.push({ name, token, addressId });
    } catch (e) {
      console.log(`[skip] ${name}: ${e.message}`);
    }
  }
  const orderLat = [];
  const orderErrs = [];
  const orderIds = [];
  const waves = 3;
  for (let w = 0; w < waves; w++) {
    const results = await Promise.all(
      accounts.map(async (a, i) => {
        try {
          const { ms, data } = await call('POST', '/api/orders', {
            token: a.token,
            body: {
              addressId: a.addressId,
              productId: products[(w + i) % products.length],
              quantity: 1,
              remark: 'load-test'
            }
          });
          orderLat.push(ms);
          return data && data.id ? { id: data.id, token: a.token } : null;
        } catch (e) {
          orderErrs.push(`${a.name}: ${e.message}`);
          return null;
        }
      })
    );
    results.filter(Boolean).forEach((x) => orderIds.push(x));
    if (w < waves - 1) await new Promise((r) => setTimeout(r, 10500));
  }
  if (orderErrs.length) console.log('[write] order errors:', orderErrs);

  const paymentLat = [];
  const paymentErrs = [];
  const payNos = [];
  await Promise.all(
    orderIds.map(async ({ id: orderId, token }) => {
      try {
        const { ms, data } = await call('POST', '/api/payments/create', { token, body: { orderId } });
        paymentLat.push(ms);
        payNos.push({ payNo: data.payNo, token });
      } catch (e) {
        paymentErrs.push(`create ${orderId}: ${e.message}`);
      }
    })
  );
  if (paymentErrs.length) console.log('[write] payment errors:', paymentErrs);

  const confirmLat = [];
  const confirmErrs = [];
  await Promise.all(
    payNos.map(async ({ payNo, token }) => {
      try {
        const { ms } = await call('POST', `/api/payments/${payNo}/confirm`, { token });
        confirmLat.push(ms);
      } catch (e) {
        confirmErrs.push(`confirm ${payNo}: ${e.message}`);
      }
    })
  );
  if (confirmErrs.length) console.log('[write] confirm errors:', confirmErrs);

  return {
    accounts: accounts.length,
    products,
    orderIds: orderIds.length,
    orders: summarize('下单（POST /api/orders）', orderLat, orderErrs, null),
    payments: summarize('支付创建（POST /api/payments/create）', paymentLat, paymentErrs, null),
    confirms: summarize('支付确认（POST /api/payments/:payNo/confirm）', confirmLat, confirmErrs, null)
  };
}

(async () => {
  const startedAt = new Date().toISOString();
  const report = {
    base: BASE,
    concurrency: CONC,
    readDurationMs: DURATION,
    node: process.version,
    startedAt,
    read: {},
    write: null
  };
  for (const [name, fn] of Object.entries(readChains)) {
    if (process.env.SKIP_READ === '1') break;
    report.read[name] = await runRead(name, fn);
    console.log(`[read] ${name}:`, JSON.stringify(report.read[name]));
  }
  report.write = await runWrite();
  console.log(
    '[write] orders:',
    JSON.stringify(report.write.orders),
    '\n[write] payments:',
    JSON.stringify(report.write.payments),
    '\n[write] confirms:',
    JSON.stringify(report.write.confirms)
  );
  report.finishedAt = new Date().toISOString();
  console.log('LOADTEST_JSON=' + JSON.stringify(report));
})().catch((e) => {
  console.error('load test failed:', e);
  process.exit(1);
});
