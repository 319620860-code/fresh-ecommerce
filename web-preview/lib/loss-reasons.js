'use strict';
/**
 * 报损原因目录（单一事实源，无依赖模块）
 *
 * 竞品做法是把报损原因结构化后出「损耗结构表」，再用它决定改哪一环：
 * 订货过量占大头 → 改订货参数；来货质量占大头 → 找供应商（并回流到供应商评分）；
 * 陈列滞销占大头 → 调动线/折扣清仓。此前镜像与 Java 的报损原因都是自由文本，
 * 只能看到"损耗了多少"，看不到"损耗为什么发生"——闭环停在统计层。
 * 每个原因都带一条可执行动作，前端直接照抄展示，避免各处自己编文案。
 *
 * 为什么单独成模块：库名目录既被 lib/domain.js（聚合与流水落库）用，也被
 * lib/demo-extras.js（演示前置补行）用。后者若通过 domain 取，就会形成
 * store.js → demo-extras → domain → store 的循环 require，domain 捕获到
 * 尚未导出完成的 store，boot 期一调 pushNotification 就崩。
 * Java 侧同名目录见 com.fresh.algorithm.LossReasons.CATALOG，两侧码值必须一致。
 */
const LOSS_REASONS = {
  INCOMING_QUALITY: { label: '来货质量', action: '退货并计入供应商评分，要求到货提供采收时间与预冷记录' },
  STORAGE: { label: '仓储问题', action: '检查冷柜温度与堆码，必要时走温控异常上报通道' },
  SLOW_SHELF: { label: '陈列滞销', action: '调整陈列动线并提前进入临期折扣清仓' },
  OVER_ORDER: { label: '订货过量', action: '下调该 SKU 安全库存与补货量，复核补货建议' },
  CUSTOMER: { label: '顾客损耗', action: '加强拣货与包装防护，复核客诉定责' }
};

/** 大小写/空格容错后判存：不在枚举内返回 null（由调用方决定拒绝还是落 UNRECORDED） */
function normalizeLossReason(code) {
  const key = String(code || '').trim().toUpperCase();
  return LOSS_REASONS[key] ? key : null;
}

function labelOf(code) {
  const r = LOSS_REASONS[normalizeLossReason(code) || ''];
  return r ? r.label : null;
}

module.exports = { LOSS_REASONS, normalizeLossReason, labelOf };
