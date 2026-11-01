'use strict';
/**
 * 报损原因枚举 + 损耗结构表回归测试（镜像端）
 *
 * 覆盖本轮修复：报损原因此前是自由文本，只能统计"损耗了多少"，出不了"该改哪一环"的结论。
 * 现在原因结构化（5 类），并新增损耗结构表（按原因聚合 + 占比最高者给出对应动作）。
 *
 * 用法：node tests/loss_structure_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'loss-struct-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'loss-struct-secret-0123456789';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3161));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  // —— 纯函数单测 ——
  const D = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'domain'));
  const U = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'util'));
  const products = [
    { id: 11, name: '叶菜', costPrice: 4 },
    { id: 12, name: '冻虾', costPrice: 30 }
  ];
  const now = Date.now();
  const logs = [
    { productId: 11, bizType: 'EXPIRE', changeQty: -30, reasonCode: 'OVER_ORDER', createdAt: U.fmt(now - 2 * 86400e3) },
    { productId: 11, bizType: 'DAMAGE', changeQty: -10, reasonCode: 'INCOMING_QUALITY', createdAt: U.fmt(now - 3 * 86400e3) },
    { productId: 12, bizType: 'DAMAGE', changeQty: -5, reasonCode: 'STORAGE', createdAt: U.fmt(now - 1 * 86400e3) },
    { productId: 12, bizType: 'EXPIRE', changeQty: -5, reasonCode: null, createdAt: U.fmt(now - 1 * 86400e3) }, // 历史无原因
    { productId: 11, bizType: 'ORDER_RESERVE', changeQty: -8, reasonCode: null, createdAt: U.fmt(now) },        // 非损耗，不计
    { productId: 11, bizType: 'EXPIRE', changeQty: -99, reasonCode: 'OVER_ORDER', createdAt: U.fmt(now - 200 * 86400e3) } // 窗口外
  ];
  const st = D.lossStructure(logs, products, 30);
  check('P1 只统计 DAMAGE/EXPIRE 且在窗口内', st.totalQty === 50 && st.totalValue === 30 * 4 + 10 * 4 + 5 * 30 + 5 * 30,
    `数量=${st.totalQty} 货值=${st.totalValue}`);
  check('P2 按原因分桶并给出占比',
    st.rows[0].code === 'OVER_ORDER' && st.rows[0].share === 60,
    `占比最高=${st.rows[0].label} ${st.rows[0].share}%`);
  check('P3 未标注原因单列，不混进五类',
    st.rows.some((r) => r.code === 'UNRECORDED' && r.qty === 5), '历史流水归入"未标注原因"');
  check('P4 占比最高的原因带可执行动作',
    /下调该 SKU 安全库存/.test(st.action), st.action);
  check('P5 损耗 Top 商品可定位', st.topProducts[0].productName === '叶菜' && st.topProducts[0].qty === 40,
    JSON.stringify(st.topProducts[0]));
  check('P6 原因枚举校验：非法码返回 null',
    D.normalizeLossReason('NOPE') === null && D.normalizeLossReason('storage') === 'STORAGE');

  // —— 服务端集成 ——
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());
  const shopTok = (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token;

  const bad = await post('/api/merchant/stock-logs/loss',
    { productId: 3, quantity: 1, lossType: 'EXPIRE', reasonCode: 'NOT_A_CODE', reason: '走查' }, shopTok);
  check('S1 非法原因码被拒', bad.code !== 200 && /枚举/.test(bad.message || ''), bad.message);

  // 先取一次「净种子」快照：本轮补的演示流水（demo-extras.LOSS_FIXTURES）必须当场可见，
  // 否则损耗结构卡上线即空屏，而单测喂的是合成数据，看不见这个缺口。
  const seedView = (await get('/api/merchant/loss/structure?days=30', shopTok)).data || {};
  const seedBucket = (code) => {
    const r = (seedView.rows || []).find((x) => x.code === code);
    return r ? r.qty : 0;
  };
  check('S2 演示种子自带损耗结构（窗口内有条目，且主因不是「未标注原因」）',
    Number(seedView.totalQty) > 0 && seedView.dominantCode
    && seedView.dominantCode !== 'UNRECORDED' && (seedView.rows || []).length >= 4,
    `件数=${seedView.totalQty} 货值=${seedView.totalValue} 主因=${seedView.dominantCode} 档数=${(seedView.rows || []).length}`);

  const ok1 = await post('/api/merchant/stock-logs/loss',
    { productId: 3, quantity: 2, lossType: 'DAMAGE', reasonCode: 'INCOMING_QUALITY', reason: '外箱压坏、果面凹陷' }, shopTok);
  check('S3 带原因码报损成功', ok1.code === 200, ok1.message);
  const ok2 = await post('/api/merchant/stock-logs/loss',
    { productId: 3, quantity: 1, lossType: 'EXPIRE', reasonCode: 'SLOW_SHELF' }, shopTok);
  check('S4 只选原因不写备注也能报损（备注自动生成）', ok2.code === 200, ok2.message);

  const view = await get('/api/merchant/loss/structure?days=30', shopTok);
  const v = view.data || {};
  check('S5 结构表端点可用且累计到本次两笔',
    Number(v.totalQty) >= Number(seedView.totalQty) + 3,
    `种子 ${seedView.totalQty} 件 → 现在 ${v.totalQty} 件（货值 ${v.totalValue}）`);
  const q = (v.rows || []).find((r) => r.code === 'INCOMING_QUALITY');
  check('S6 来货质量桶按增量累计（不被种子基数干扰）且货值按成本折算',
    !!q && q.qty === seedBucket('INCOMING_QUALITY') + 2 && q.value > 0,
    q ? `qty=${q.qty}（种子基数 ${seedBucket('INCOMING_QUALITY')}）value=${q.value}` : '无该桶');
  check('S7 结构表备注含原因标签', (() => {
    const db0 = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
    const l = db0.state.stockLogs.filter((x) => x.reasonCode === 'SLOW_SHELF').pop();
    return !!l && /陈列滞销/.test(l.remark || '');
  })());

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // Windows 坑：本脚本 require 了镜像 store，天气因子刷新留下的 keep-alive 套接字让事件循环排不空
  // （只设 exitCode 会挂死），而「句柄正在关闭时调用 process.exit()」又触发 libuv 断言、退出码 127，
  // 编排器会把 13/13 全绿的套件判成失败。推迟一拍再强退，给关闭中的句柄留出时间。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
