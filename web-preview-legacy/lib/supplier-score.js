'use strict';
/**
 * 供应商履约评分（损耗治理的「反哺上游」一环）
 *
 * 竞品口径：退货率/货损率纳入供应商评分，超标者减少订单占比；验收标准增加最低剩余
 * 货架期，不达标可扣款，倒逼上游控制采收成熟度。此前镜像与 Java 都把采购退货
 * （returnedQty）和过期报废（writtenOffQty）记在采购单上，却没有任何消费方——
 * 补货建议只看「历史合作次数」和「资质是否过期」，一家总是发烂货的供应商照样被优先推荐。
 *
 * 本模块是纯函数：输入采购单数组，输出评分档案，不碰状态、不读时间（除可选的统计窗口）。
 */
const U = require('./util');

/** 权重：退货率占 60%、货损率占 40%（生鲜场景下"到货就不行"比"卖不掉"更伤） */
const RETURN_WEIGHT = 0.6;
const LOSS_WEIGHT = 0.4;
/** 观察线：任一比率超过该值即标记为需关注（建议减少订单占比） */
const WATCH_RATE = 0.1;

function clamp01(v) {
  const n = Number(v);
  if (!Number.isFinite(n) || n < 0) return 0;
  return n > 1 ? 1 : n;
}

function gradeOf(score) {
  if (score >= 90) return 'A';
  if (score >= 75) return 'B';
  if (score >= 60) return 'C';
  return 'D';
}

/**
 * 按供应商聚合，算退货率 / 过期损耗率 / 综合评分。
 *
 * 两侧口径统一到「过期未售量」这一个可复现定义上：
 *   镜像 = 已入库采购单 expiresAt 已过 且 (quantity - returnedQty - writtenOffQty) 的剩余量；
 *   Java = 批次 expiresAt 已过 且 availableQty 的剩余量。
 * 不采用「报废流水量」是因为 Java 的 EXPIRE 流水不带 batchId，无法回溯到供应商，
 * 强行各算各的会让同名指标在两侧含义不同（本项目反复踩过的口径漂移）。
 *
 * 已知边界（两侧一致，不是镜像独有的偏差）：这是「此刻还没处理掉的过期量」的快照值，
 * 到期报废任务把量处理掉之后 availableQty/remaining 归零，该供应商的货损率随之回落。
 * 也就是说货损率能抓到「正在烂在架上的」，抓不到「上个月烂掉并已报废的」——
 * 后者要 Java 侧给 product_batch 加报废累计列才能持久化，属后续项。
 *
 * @param {Array} rows 采购/批次行（需含 supplierId、quantity、returnedQty、lossQty）
 * @param {Array} suppliers 供应商档案（用于补齐没有采购记录的供应商与名称）
 * @returns {Array} 按评分升序（最差的在前，便于运营先看问题户）
 */
function scorecard(rows, suppliers) {
  const byId = new Map();
  for (const x of rows || []) {
    const sid = Number(x && x.supplierId);
    if (!sid) continue;                       // 未指定供应商的行不参与考核
    let row = byId.get(sid);
    if (!row) {
      row = { supplierId: sid, purchaseCount: 0, purchaseQty: 0, returnedQty: 0, lossQty: 0 };
      byId.set(sid, row);
    }
    row.purchaseCount += 1;
    row.purchaseQty += U.toInt(x.quantity, 0);
    row.returnedQty += U.toInt(x.returnedQty, 0);
    row.lossQty += U.toInt(x.lossQty, 0);
  }
  const out = [];
  for (const [sid, row] of byId.entries()) {
    // 分母统一用「采购总量」：退货与损耗都是从这批货里出的，口径一致才能横向比较
    const base = row.purchaseQty;
    row.returnRate = base > 0 ? clamp01(row.returnedQty / base) : 0;
    row.lossRate = base > 0 ? clamp01(row.lossQty / base) : 0;
    const penalty = (row.returnRate * RETURN_WEIGHT + row.lossRate * LOSS_WEIGHT) * 100;
    row.score = Math.max(0, Math.min(100, Math.round((100 - penalty) * 10) / 10));
    row.grade = gradeOf(row.score);
    row.watch = row.returnRate > WATCH_RATE || row.lossRate > WATCH_RATE;
    row.supplierName = null;
    out.push(row);
  }
  // 从未合作过的供应商也列出（0 单、无评分依据），避免"新供应商一上来就被判 100 分"
  for (const s of suppliers || []) {
    if (byId.has(Number(s.id))) continue;
    out.push({
      supplierId: Number(s.id), supplierName: s.name, purchaseCount: 0, purchaseQty: 0,
      returnedQty: 0, lossQty: 0, returnRate: 0, lossRate: 0,
      score: null, grade: 'N', watch: false, noData: true
    });
  }
  const named = new Map((suppliers || []).map((s) => [Number(s.id), s.name]));
  out.forEach((r) => { if (!r.supplierName) r.supplierName = named.get(r.supplierId) || null; });
  out.sort((a, b) => (a.score == null ? 101 : a.score) - (b.score == null ? 101 : b.score) || a.supplierId - b.supplierId);
  return out;
}

/** 该供应商是否值得推荐：无数据不加分也不否决；D 级或需关注的排到最后 */function recommendable(row) {
  if (!row || row.noData) return true;
  return !row.watch && row.grade !== 'D';
}

/** 推荐提示文案（无问题返回 null，避免前端塞空串） */
function warningOf(row) {
  if (!row || row.noData) return null;
  const bits = [];
  if (row.returnRate > WATCH_RATE) bits.push(`历史退货率 ${(row.returnRate * 100).toFixed(1)}%`);
  if (row.lossRate > WATCH_RATE) bits.push(`到货后过期报废率 ${(row.lossRate * 100).toFixed(1)}%`);
  if (!bits.length) return null;
  return `${row.supplierName || '该供应商'} ${bits.join('、')}，评分 ${row.score}（${row.grade}），建议减少订单占比或改选供应商`;
}

/**
 * 把镜像采购单行转成评分入参。
 * 过期未售量 = 保质期已过、扣掉退货与已报废后仍剩下的量（与 merchant.js 的剩余量口径一致）。
 */
function rowsFromPurchases(purchases, todayStr) {
  return (purchases || []).map((x) => {
    const remaining = U.toInt(x.quantity, 0) - U.toInt(x.returnedQty, 0) - U.toInt(x.writtenOffQty, 0);
    const expired = !!x.expiresAt && String(x.expiresAt).slice(0, 10) < String(todayStr);
    return {
      supplierId: x.supplierId, quantity: x.quantity, returnedQty: x.returnedQty,
      lossQty: expired ? Math.max(0, remaining) : 0
    };
  });
}

module.exports = {
  scorecard, rowsFromPurchases, recommendable, warningOf, gradeOf,
  RETURN_WEIGHT, LOSS_WEIGHT, WATCH_RATE
};
