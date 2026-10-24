'use strict';
/**
 * 推荐归因演示数据注入（幂等）
 * 为已支付订单补「曝光 → 点击」行为链路（点击早于支付 30 分钟），
 * 让 /api/admin/stats/recommend-funnel 有可核对的归因数据。
 *
 * 用法: node scripts/seed_recommend_demo.js [state.json]
 * 默认作用于 app-data/state.json（mock 运行时数据），重复执行不会重复插入。
 */
const fs = require('fs');
const path = require('path');

const argFile = process.argv.slice(2).find((a) => !a.startsWith('--'));
const file = argFile || path.join(__dirname, '..', 'app-data', 'state.json');
const state = JSON.parse(fs.readFileSync(file, 'utf8'));
const SOURCES = ['rec:home', 'rec:detail', 'rec:cart'];
const PAID = ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'];

// --reset：先清掉历史上注入的 rec:* 行为，避免重复叠加（只清演示来源，不动真实埋点）
if (process.argv.includes('--reset')) {
  const before = state.behaviors.length;
  state.behaviors = state.behaviors.filter((b) => !/^rec:/.test(b.source || ''));
  console.log(`已清理 ${before - state.behaviors.length} 条旧归因演示行为`);
}

const orders = state.orders.filter((o) => o.payTime && PAID.includes(o.status));
if (!orders.length) {
  console.log('没有已支付订单，跳过');
  process.exit(0);
}

let seq = state.seq.behaviors || 0;
const exists = new Set(
  state.behaviors.filter((b) => /^rec:/.test(b.source || '')).map((b) => `${b.userId}:${b.productId}:${b.type}:${b.createdAt}`)
);

let added = 0;
let n = 0;
let oi = 0;
for (const o of orders) {
  oi++;
  if (oi % 3 === 0) continue; // 约 2/3 订单可归因，保留自然流量成交
  const payMs = new Date(o.payTime.replace(' ', 'T') + '+08:00').getTime();
  for (const it of state.orderItems.filter((i) => i.orderId === o.id)) {
    const source = SOURCES[n++ % SOURCES.length];
    const fmt = (d) => {
      const t = new Date(d.getTime() + 8 * 3600e3);
      const p = (x) => String(x).padStart(2, '0');
      return `${t.getUTCFullYear()}-${p(t.getUTCMonth() + 1)}-${p(t.getUTCDate())} ${p(t.getUTCHours())}:${p(t.getUTCMinutes())}:${p(t.getUTCSeconds())}`;
    };
    for (let k = 0; k < 6; k++) {
      const at = fmt(new Date(payMs - (120 + k * 10) * 60e3));
      const key = `${o.userId}:${it.productId}:EXPOSE:${at}`;
      if (exists.has(key)) continue;
      state.behaviors.push({ id: ++seq, userId: o.userId, productId: it.productId, type: 'EXPOSE', source, createdAt: at });
      exists.add(key);
      added++;
    }
    const at = fmt(new Date(payMs - 30 * 60e3));
    const key = `${o.userId}:${it.productId}:CLICK:${at}`;
    if (!exists.has(key)) {
      state.behaviors.push({ id: ++seq, userId: o.userId, productId: it.productId, type: 'CLICK', source, createdAt: at });
      exists.add(key);
      added++;
    }
  }
}

state.seq.behaviors = seq;
if (!added) {
  console.log('归因演示行为已存在，未新增');
  process.exit(0);
}
fs.writeFileSync(file, JSON.stringify(state));
console.log(`已向 ${path.basename(file)} 注入 ${added} 条推荐归因行为（曝光/点击）`);
