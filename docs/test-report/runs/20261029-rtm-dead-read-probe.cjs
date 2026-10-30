#!/usr/bin/env node
'use strict';
/**
 * 红队 T25b：死字段（silent undefined）运行时探针
 *
 * 静态扫描只能猜到「order.productTotal」这一类拼错/换名的读取；
 * 这里把 web-preview 内存态里每个实体对象套一层 Proxy，任何「对象上根本不存在的键」
 * 被读到就打印一次（去重 + 调用栈），再让既有回归套件（journey / mock_api_e2e / traversal）
 * 当覆盖率来源，套件跑完 = 全量业务路径扫过一遍死字段。
 *
 * 用法（cwd 必须是 web-preview，且务必 PERSIST=0 隔离端口）：
 *   PERSIST=0 PORT=3165 node ../docs/test-report/runs/20261029-rtm-dead-read-probe.cjs &
 *   node ../tests/journey_regression.cjs http://127.0.0.1:3165
 *   node ../tests/mock_api_e2e.cjs   http://127.0.0.1:3165
 * 结束前会打印 MISS 清单（可用 --report 落盘）。
 */
const path = require('path');

const WP = path.resolve(__dirname, '..', '..', '..', 'web-preview');
const PORT = process.env.PORT || '3165';
const OUT = process.env.DEAD_READ_OUT || null;

const db = require(path.join(WP, 'lib/store'));

const wrapped = new WeakSet();
const seen = new Set();
const misses = [];
/* 套壳标记走 symbol：不污染 own 属性，也不会被 JSON 序列化看到 */
const MARK = Symbol('deadReadWrapped');

/* 原型链/运行时/框架注入键：读到不说明是死字段 */
const IGNORE = new Set([
  'then', 'catch', 'finally', 'toJSON', 'inspect', 'constructor', 'prototype',
  'valueOf', 'toString', 'hasOwnProperty', 'isPrototypeOf', 'propertyIsEnumerable',
  '__proto__', '__class__', '$$typeof', 'nodeType', 'tagName', 'spread', 'raw',
  'statusCode', 'headers', 'body', 'ws', 'socket', '_events', '_isMockFunction'
]);

function tap(obj, table) {
  if (obj === null || typeof obj !== 'object') return obj;
  if (wrapped.has(obj)) return obj;
  wrapped.add(obj);
  return new Proxy(obj, {
    get(target, key) {
      if (key === MARK) return true;
      if (typeof key === 'string' && !(key in target) && !IGNORE.has(key)) {
        const id = table + '.' + key;
        if (!seen.has(id)) {
          seen.add(id);
          const stack = (new Error().stack || '').split('\n').slice(2, 5).join('\n');
          record(table, key, stack);
          console.warn('[dead-read] 读取了 %s 上并不存在的字段 .%s\n%s', table, key, stack);
        }
      }
      return target[key];
    }
  });
}

/** 只给业务实体表套壳：日志/配置类字段全为动态的表跳过 */
const TABLE_HINT = {
  orders: 'order', orderItems: 'orderItem', products: 'product', users: 'user',
  coupons: 'couponTemplate', userCoupons: 'userCoupon', refunds: 'orderRefund',
  refundItems: 'refundItem', aftersaleTickets: 'aftersaleTicket', platformTickets: 'platformTicket',
  payments: 'payment', stockLogs: 'stockLog', batchStocks: 'batchStock',
  notifications: 'notification', pointsLogs: 'pointsLog', reviews: 'review',
  cartItems: 'cartItem', addresses: 'address', merchants: 'merchant',
  salesDaily: 'salesDaily', invoices: 'invoice', settlements: 'settlement',
  withdrawals: 'withdrawal', purchases: 'purchase', suppliers: 'supplier',
  stockAlerts: 'stockAlert', presaleOrders: 'presaleOrder', seckillSessions: 'seckillSession',
  seckillItems: 'seckillItem', logisticsOrders: 'logisticsOrder', deliveryTracks: 'deliveryTrack'
};

function sweep() {
  const state = db.state || {};
  for (const [table, rows] of Object.entries(state)) {
    if (!Array.isArray(rows)) continue;
    const hint = TABLE_HINT[table];
    if (!hint) continue;
    for (let i = 0; i < rows.length; i++) {
      const row = rows[i];
      // 用 symbol 标记判重：WeakSet 记的是原始对象，代理再传进去 has() 为 false，会逐轮重复套壳
      if (row && typeof row === 'object' && !row[MARK]) {
        rows[i] = tap(row, hint);
      }
    }
  }
}

function lines() {
  return misses.length ? misses.map((m) => '- ' + m.id + '\n' + m.stack).join('\n') : '（无）';
}

function report() {
  const line = '\n===== 死字段读取清单（去重后 ' + misses.length + ' 项）=====\n' + lines() + '\n';
  console.error(line);
  if (OUT) require('fs').writeFileSync(OUT, line);
}

/* 每次新增命中即落盘：Windows 下 taskkill 是强制终止，不会触发 exit 钩子，
   只靠 exit 报告会在用完探针后丢掉整份清单。 */
function record(table, key, stack) {
  misses.push({ id: table + '.' + key, stack });
  if (OUT) {
    require('fs').writeFileSync(OUT,
      '\n===== 死字段读取清单（去重后 ' + misses.length + ' 项，实时）=====\n' + lines() + '\n');
  }
}

process.on('exit', report);
process.on('SIGINT', () => { report(); process.exit(0); });

sweep();
setInterval(sweep, 200).unref();

process.env.PORT = PORT;
require(path.join(WP, 'server.js'));
