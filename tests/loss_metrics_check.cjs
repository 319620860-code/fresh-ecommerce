/**
 * 损耗机制指标 · 镜像侧真值夹具测试。
 * 夹具与期望常量与后端 `LossMetricsTest` 完全一致 —— 两侧同时绿才是双侧同构的证据。
 * 纯函数直连，不起服务、不碰演示数据。
 *
 *   node tests/loss_metrics_check.cjs
 */
const path = require('path');
const M = require(path.join(__dirname, '..', 'web-preview', 'lib', 'loss-metrics.js'));

let pass = 0, fail = 0;
const ok = (cond, name, extra) => {
  if (cond) { pass++; console.log('  ✔ ' + name); }
  else { fail++; console.log('  ✘ ' + name + (extra ? '  — ' + extra : '')); }
};
const near = (a, b) => Math.abs(a - b) < 1e-9;

const TODAY = new Date(Date.UTC(2026, 10, 3));
const day = (n) => new Date(Date.UTC(2026, 10, 3 + n));

const FIXTURE = [
  { batchId: 1, productId: 12, quantity: 100, availableQty: 0, expiresAt: day(-1), unitCost: 5.00, soldQty: 80, wastedQty: 20 },
  { batchId: 2, productId: 12, quantity: 50, availableQty: 0, expiresAt: day(3), unitCost: 10.00, soldQty: 50, wastedQty: 0 },
  { batchId: 3, productId: 3, quantity: 40, availableQty: 20, expiresAt: day(30), unitCost: 2.00, soldQty: 10, wastedQty: 10 },
  { batchId: 4, productId: 3, quantity: 999, availableQty: 999, expiresAt: null, unitCost: 3.00, soldQty: 999, wastedQty: 999 },
  { batchId: 5, productId: 12, quantity: 60, availableQty: 0, expiresAt: day(-40), unitCost: 5.00, soldQty: 60, wastedQty: 0 },
];
const NAMES = { 12: '有机菠菜 300g', 3: '丹东 99 草莓 2盒装' };

console.log('\n== 损耗机制指标 · 真值夹具（镜像侧，与后端同一组期望常量）==');
const s = M.measure(FIXTURE, NAMES, TODAY, 30);

ok(M.NEAR_EXPIRY_DAYS === 7, '临期阈值与定价规则同一条线（7 天）', M.NEAR_EXPIRY_DAYS);
ok(s.inWindowBatches === 3, '无效期与窗口外批次被排除', s.inWindowBatches);
ok(s.units === 190 && s.sold === 140 && s.wasted === 30 && s.onHand === 20,
  '件数汇总 190/140/30/20', `${s.units}/${s.sold}/${s.wasted}/${s.onHand}`);
ok(near(s.sellThroughRate, 0.8235), '去化率 140/170 = 0.8235', s.sellThroughRate);
ok(near(s.wasteRate, 0.1579), '报废率 30/190 = 0.1579', s.wasteRate);
ok(near(s.purchaseValue, 1080) && near(s.wasteValue, 120), '货值 1080 / 报废 120',
  `${s.purchaseValue}/${s.wasteValue}`);
ok(near(s.wasteValueRate, 0.1111), '报废货值率 120/1080 = 0.1111', s.wasteValueRate);

ok(s.products.length === 2, '分商品两行', s.products.length);
const p0 = s.products[0], p1 = s.products[1];
ok(p0.productId === 12 && p0.batches === 2 && p0.units === 150, '菠菜两批合并（12：2 批 150 件）',
  `${p0.productId}/${p0.batches}/${p0.units}`);
ok(near(p0.sellThroughRate, 0.8667) && near(p0.wasteRate, 0.1333), '菠菜 0.8667 / 0.1333',
  `${p0.sellThroughRate}/${p0.wasteRate}`);
ok(near(p0.wasteValue, 100) && p0.productName === '有机菠菜 300g', '菠菜报废货值 100 且带名称',
  `${p0.wasteValue}/${p0.productName}`);
ok(p1.productId === 3 && near(p1.sellThroughRate, 0.5) && near(p1.wasteRate, 0.25),
  '草莓 0.5 / 0.25', `${p1.sellThroughRate}/${p1.wasteRate}`);
ok(s.products.every((x, i, a) => i === 0 || a[i - 1].wasteValue >= x.wasteValue),
  '按报废货值降序（报废最贵的排前面，商家才看得到该先改谁）');

const empty = M.measure([], {}, TODAY, 30);
ok(empty.units === 0 && empty.sellThroughRate === 0, '空流水不炸');
ok(empty.warnings.some((w) => w.includes('无定义')), '分母为零时留话：0 不等于 0% 卖掉',
  JSON.stringify(empty.warnings));
ok(s.warnings.some((w) => w.includes('未标注效期')), '未标注效期留痕，不静默丢批次',
  JSON.stringify(s.warnings));

const noCost = M.measure([{ batchId: 9, productId: 12, quantity: 100, availableQty: 0,
  expiresAt: day(-1), unitCost: null, soldQty: 60, wastedQty: 40 }], {}, TODAY, 30);
ok(noCost.purchaseValue === 0 && noCost.wasteValue === 0, '进价缺失时货值按 0 计');
ok(near(noCost.wasteRate, 0.4), '件数口径不受影响：40/100 = 0.4', noCost.wasteRate);
ok(noCost.warnings.some((w) => w.includes('未标注进价')), '货值为 0 必须留痕，不能被读成「没有损失」',
  JSON.stringify(noCost.warnings));

console.log(`\n合计 ${pass} 项，PASS ${pass}，FAIL ${fail}`);
process.exit(fail ? 1 : 0);
