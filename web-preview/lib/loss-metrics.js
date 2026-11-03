/**
 * 损耗机制指标（临期去化率 / 到期报废率）——与后端 `com.fresh.algorithm.LossMetrics` 逐字段同口径。
 *
 * 只算**不需要反事实**的可观测指标：进入临期的批次里最终卖掉多少、报废多少。
 * 「提升度」需要对照组或反事实基线，单店流水给不出，所以这里刻意不产那种数。
 *
 * 临期阈值 NEAR_EXPIRY_DAYS = 7，与 pricingRules 最外档「临期 7 天内」同一条线。
 */
const NEAR_EXPIRY_DAYS = 7;

const round4 = (n, den) => (den <= 0 ? 0 : Math.round((n * 10000) / den) / 10000);
const round2 = (v) => Math.round(v * 100) / 100;

/**
 * @param {Array} batches [{batchId, productId, quantity, availableQty, expiresAt, unitCost, soldQty, wastedQty}]
 * @param {Object} nameOf  productId -> 商品名
 * @param {Date}  today    窗口右端（含）
 * @param {number} days    窗口天数，非正数按 30
 */
function measure(batches, nameOf, today, days) {
  const window = days > 0 ? Math.min(days, 365) : 30;
  const since = new Date(today.getTime());
  since.setDate(since.getDate() - (window - 1));
  const warnings = [];
  const agg = new Map();
  let skipped = 0;

  for (const b of batches || []) {
    if (!b) continue;
    if (!b.expiresAt) { skipped++; continue; }            // 无效期就不猜到期日
    const exp = new Date(b.expiresAt);
    if (exp < since) continue;                             // 窗口前就到期的，不计入本窗口
    const units = Math.max(0, b.quantity || 0);
    const sold = Math.max(0, b.soldQty || 0);
    const wasted = Math.max(0, b.wastedQty || 0);
    const onHand = Math.max(0, b.availableQty || 0);
    const cost = Number(b.unitCost) || 0;
    const a = agg.get(b.productId) || { units: 0, sold: 0, wasted: 0, onHand: 0, batches: 0, purchase: 0, waste: 0 };
    a.units += units; a.sold += sold; a.wasted += wasted; a.onHand += onHand; a.batches += 1;
    a.purchase += units * cost; a.waste += wasted * cost;
    agg.set(b.productId, a);
  }
  if (skipped > 0) warnings.push(`${skipped} 个批次未标注效期，已排除（不猜到期日）`);

  const products = [];
  let tUnits = 0, tSold = 0, tWasted = 0, tOnHand = 0, tBatches = 0, tPurchase = 0, tWaste = 0;
  for (const [productId, a] of agg) {
    products.push({
      productId,
      productName: (nameOf && nameOf[productId]) || '',
      batches: a.batches, units: a.units, sold: a.sold, wasted: a.wasted, onHand: a.onHand,
      sellThroughRate: round4(a.sold, a.sold + a.wasted),
      wasteRate: round4(a.wasted, a.units),
      purchaseValue: round2(a.purchase),
      wasteValue: round2(a.waste),
    });
    tUnits += a.units; tSold += a.sold; tWasted += a.wasted; tOnHand += a.onHand;
    tBatches += a.batches; tPurchase += a.purchase; tWaste += a.waste;
  }
  products.sort((x, y) => y.wasteValue - x.wasteValue);
  if (tUnits > 0 && tPurchase <= 0) {
    // 与后端同口径：进价缺失时货值会整体算成 0，不留痕就被读成"没有报废损失"
    warnings.push('批次未标注进价（unit_cost），货值口径按 0 计，不代表没有损失');
  }
  if (tSold + tWasted === 0) {
    warnings.push('窗口内没有已结算的售出或报废，去化率无定义（按 0 计，不代表 0% 卖掉）');
  }
  return {
    windowDays: window,
    since: since.toISOString().slice(0, 10),
    today: today.toISOString().slice(0, 10),
    inWindowBatches: tBatches,
    units: tUnits, sold: tSold, wasted: tWasted, onHand: tOnHand,
    sellThroughRate: round4(tSold, tSold + tWasted),
    wasteRate: round4(tWasted, tUnits),
    purchaseValue: round2(tPurchase),
    wasteValue: round2(tWaste),
    wasteValueRate: round4(tWaste, tPurchase),
    products,
    warnings,
  };
}

module.exports = { NEAR_EXPIRY_DAYS, measure };
