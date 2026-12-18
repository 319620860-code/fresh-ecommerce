'use strict';
/**
 * 供应商履约评分回归测试（镜像端）
 *
 * 覆盖本轮修复：采购退货（returnedQty）与到货后过期报废（writtenOffQty）此前有写无读，
 * 补货建议只看「历史合作次数」，损耗数据没有反哺上游。现在评分驱动推荐排序，
 * 并新增 /api/merchant/suppliers/scorecard 供商家看结构、做取舍。
 *
 * 用法：node tests/supplier_scorecard_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'sup-score-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'sup-score-secret-0123456789';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3160));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  // —— 纯函数单测（不依赖服务） ——
  const SS = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'supplier-score'));
  const suppliers = [{ id: 1, name: '好供应商' }, { id: 2, name: '差供应商' }, { id: 3, name: '没合作过' }];
  // 评分入参是「行」：supplierId/quantity/returnedQty/lossQty（lossQty 由 rowsFromPurchases 派生）
  const purchases = [
    { supplierId: 1, quantity: 100, returnedQty: 2, lossQty: 3 },
    { supplierId: 1, quantity: 100, returnedQty: 1, lossQty: 1 },
    { supplierId: 2, quantity: 200, returnedQty: 40, lossQty: 30 },
    { supplierId: null, quantity: 50, returnedQty: 50, lossQty: 0 },   // 无供应商：不参与考核
  ];
  const card = SS.scorecard(purchases, suppliers);
  const s1 = card.find((r) => r.supplierId === 1);
  const s2 = card.find((r) => r.supplierId === 2);
  const s3 = card.find((r) => r.supplierId === 3);
  check('U1 退货率/货损率按采购总量聚合', s1.returnRate === 0.015 && s1.lossRate === 0.02,
    `供应商1 退货率=${s1.returnRate} 货损率=${s1.lossRate}（200 件里退 3 报废 4）`);
  check('U2 评分权重：退货 60% + 货损 40%',
    s2.score === Math.round((100 - (0.2 * 0.6 + 0.15 * 0.4) * 100) * 10) / 10,
    `供应商2 score=${s2.score} grade=${s2.grade} watch=${s2.watch}`);
  check('U3 差供应商被标记需关注、好供应商不标记', s2.watch === true && s1.watch === false);
  check('U4 未合作供应商不给分（grade=N，不冒充 100 分）',
    s3.score === null && s3.grade === 'N' && s3.noData === true);
  check('U5 排序把问题供应商排在最前', card[0].supplierId === 2, `顺序=${card.map((r) => r.supplierId).join(',')}`);
  check('U6 未指定供应商的采购单不计入任何行',
    card.reduce((a, r) => a + r.purchaseQty, 0) === 400, `合计采购量=${card.reduce((a, r) => a + r.purchaseQty, 0)}`);
  // rowsFromPurchases：两侧统一到「过期未售量」这个可复现定义
  const rows = SS.rowsFromPurchases([
    { supplierId: 1, quantity: 100, returnedQty: 10, writtenOffQty: 5, expiresAt: '2026-01-01 00:00:00' }, // 过期，剩 85
    { supplierId: 1, quantity: 100, returnedQty: 0, writtenOffQty: 0, expiresAt: '2099-01-01 00:00:00' },  // 未过期
    { supplierId: 1, quantity: 50, returnedQty: 0, writtenOffQty: 0, expiresAt: null }                     // 无保质期
  ], '2026-11-01');
  check('U9 过期未售量派生正确（未过期/无保质期不计损耗）',
    rows[0].lossQty === 85 && rows[1].lossQty === 0 && rows[2].lossQty === 0,
    `过期行=${rows[0].lossQty} 未过期=${rows[1].lossQty} 无保质期=${rows[2].lossQty}`);
  check('U7 推荐提示只在超标时给出',
    SS.warningOf(s2) === null ? false : /退货率|报废率/.test(SS.warningOf(s2)) && SS.warningOf(s1) === null,
    `差供应商提示=${(SS.warningOf(s2) || '(无)').slice(0, 46)}`);
  check('U8 脏数据不炸（缺字段/字符串数量/负数）',
    SS.scorecard([{ supplierId: 1 }, { supplierId: 1, quantity: 'x', returnedQty: -5 }], []).length === 1);

  // —— 服务端集成 ——
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());
  const shopTok = (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token;

  // 净种子快照：降权闭环要有「被标记需关注」的供应商才能演示，而合成单测永远绿，看不见种子缺数据。
  const seedRows = (await get('/api/merchant/suppliers/scorecard', shopTok)).data || [];
  // 种子已为彭州有机蔬菜基地补录一条 STOCKED 采购（发布前账实补录），故不再存在「无数据」行；
  // 演示差异体现为「海南果业：关注」vs「彭州有机：正常」。仍要求种子里两种状态都有人。
  check('S0 演示种子自带评分差异（有一家需关注、有一家正常）',
    seedRows.some((r) => r.watch === true) && seedRows.some((r) => r.watch === false && !r.noData),
    seedRows.map((r) => `${r.supplierName}:${r.score}/${r.grade}${r.watch ? '/关注' : ''}${r.noData ? '/无数据' : ''}`).join('、') || '评分表为空');

  // 造场景：本店两个资质都有效的供应商，历史合作次数多的那个恰恰是差供应商
  const D = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'domain'));
  const todayStr = new Date().toISOString().slice(0, 10);
  const mine = db.state.suppliers.filter((s) => s.merchantId === 1 && !D.hasExpiredQualification(s, todayStr));
  if (mine.length < 2) {
    // 种子只有 1 家资质有效供应商，用真实接口再建一家，保证「两家对比」的断言不是空跑
    const mkSup = await post('/api/merchant/suppliers', { name: `评分对照供应商${Date.now() % 10000}`, contact: '走查', phone: '13700000000' }, shopTok);
    console.log(`      新建对照供应商：${mkSup.code === 200 ? '成功' : mkSup.message}`);
  }
  const pool = db.state.suppliers.filter((x) => x.merchantId === 1 && !D.hasExpiredQualification(x, todayStr));
  const list = pool.slice(0, 2);
  console.log(`      本店资质有效供应商 ${pool.length} 家：${pool.map((x) => x.name).join('、')}`);
  if (list.length < 2) { console.log('      （本店可用供应商不足 2 家，跳过集成断言）'); }
  else {
    const [bad, good] = list;
    db.state.purchases.push(
      ...Array.from({ length: 6 }, (_, i) => ({
        id: db.nextId('purchases'), purchaseNo: `CGBAD${i}`, merchantId: 1, productId: 1, quantity: 50,
        supplierId: bad.id, supplier: bad.name, unitPrice: 5, status: 'STOCKED',
        returnedQty: 12, writtenOffQty: 8, expiresAt: '2026-01-01 00:00:00', createdAt: '2026-10-01 10:00:00'
      })),
      ...Array.from({ length: 1 }, () => ({
        id: db.nextId('purchases'), purchaseNo: `CGGOOD`, merchantId: 1, productId: 1, quantity: 50,
        supplierId: good.id, supplier: good.name, unitPrice: 5, status: 'STOCKED',
        returnedQty: 0, writtenOffQty: 0, expiresAt: '2099-01-01 00:00:00', createdAt: '2026-10-01 10:00:00'
      }))
    );
    const sug = await get('/api/stock-alerts/restock-suggestions', shopTok);
    const rows = sug.data || [];
    const hit = rows.find((r) => r.supplierId === good.id || r.supplierId === bad.id);
    check('S1 补货建议不再按合作次数推荐高退货供应商',
      !!hit && hit.supplierId === good.id,
      `推荐=${hit && hit.supplierName}（差供应商合作 6 次、好供应商 1 次）评分=${hit && hit.supplierScore}`);
    check('S2 建议行带出评分与等级',
      !!hit && Number.isFinite(hit.supplierScore) && ['A', 'B', 'C', 'D'].includes(hit.supplierGrade),
      `score=${hit && hit.supplierScore} grade=${hit && hit.supplierGrade}`);
    const sc = await get('/api/merchant/suppliers/scorecard', shopTok);
    const badRow = (sc.data || []).find((r) => r.supplierId === bad.id);
    check('S3 评分表端点返回退货率/货损率与建议',
      !!badRow && badRow.watch === true && /减少订单占比/.test(badRow.advice),
      badRow ? `退货率=${(badRow.returnRate * 100).toFixed(1)}% 货损率=${(badRow.lossRate * 100).toFixed(1)}% 评分=${badRow.score}` : '无该供应商');
    const mk = await post('/api/stock-alerts/restock-purchase', { productId: rows[0] && rows[0].productId }, shopTok);
    check('S4 一键生成采购单仍正常（评分不阻断下单）',
      mk.code === 200 && !!(mk.data && (mk.data.purchaseNo || mk.data.id)), `响应=${mk.message || JSON.stringify(mk.data).slice(0, 60)}`);

    // 未入库单没有履约事实，不能进分母（否则一家什么都没交过货的供应商又被白发满分）
    db.state.purchases.push({
      id: db.nextId('purchases'), purchaseNo: `CGPEND${Date.now() % 100000}`, merchantId: 1, productId: 1,
      quantity: 500, supplierId: good.id, supplier: good.name, unitPrice: 5, status: 'PENDING',
      returnedQty: 0, writtenOffQty: 0, expiresAt: null, createdAt: '2026-10-31 10:00:00'
    });
    const after = (await get('/api/merchant/suppliers/scorecard', shopTok)).data || [];
    const goodRow = after.find((r) => r.supplierId === good.id);
    check('S5 未入库采购单不计入履约考核（分母只认已到货量）',
      !!goodRow && goodRow.purchaseQty === 50 && goodRow.grade === 'A' && goodRow.watch === false,
      goodRow ? `采购量=${goodRow.purchaseQty}（另挂 500 件未入库单）评分=${goodRow.score}` : '无该供应商');
  }

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // Windows 坑：本脚本 require 了镜像 store，天气因子刷新留下的 keep-alive 套接字让事件循环排不空
  // （只设 exitCode 会挂死），而「句柄正在关闭时调用 process.exit()」又触发 libuv 断言、退出码 127，
  // 编排器会把 13/13 全绿的套件判成失败。推迟一拍再强退，给关闭中的句柄留出时间。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
