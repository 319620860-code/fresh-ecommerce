'use strict';
/** 保鲜与食用建议（只读）：按商品档案的保质期/温层排出「先吃顺序」，与 Java StorageAdviceService 逐字对齐 */
const db = require('./store');
const U = require('./util');
const { biz } = require('./core');

function levelRank(level) {
  if (level === 'FROZEN') return 0;
  if (level === 'COLD') return 1;
  return 2;
}

function tipFor(level, categoryName) {
  if (level === 'FROZEN') {
    return '-18℃ 冷冻保存；食用前提前解冻，解冻后 24 小时内吃完，避免反复冻融';
  }
  if (level === 'COLD') {
    return '0~4℃ 冷藏保存；冰鲜类建议 24 小时内食用口感最佳';
  }
  const cat = categoryName || '';
  if (cat.includes('果') || cat.includes('莓')) {
    return '阴凉通风或冷藏保存；莓类易霉变，建议 2~3 天内吃完，食用前再清洗';
  }
  if (cat.includes('菜') || cat.includes('豆')) {
    return '冷藏保鲜袋保存，食用前再清洗；叶菜建议 2 天内吃完';
  }
  if (cat.includes('蛋')) {
    return '冷藏保存，大头朝上放置；避免与生肉混放';
  }
  if (cat.includes('乳') || cat.includes('烘焙')) {
    return '冷藏保存；开封后尽快食用，注意包装上的保质期标注';
  }
  return '冷藏保存，尽快食用；按包装标注的保质期为准';
}

/** 订单保鲜建议；订单不存在/非本人由调用方先校验，这里只负责组装 */
function adviceForOrder(o) {
  const items = db.state.orderItems.filter((i) => i.orderId === o.id).sort((a, b) => a.id - b.id);
  if (!items.length) throw biz('订单暂无商品，无法生成保鲜建议');
  const rows = items
    .map((it) => {
      const p = db.state.products.find((x) => x.id === it.productId);
      const shelfLife = p && p.shelfLifeDays > 0 ? p.shelfLifeDays : 7;
      const level = it.freshnessLevel || (p && p.freshnessLevel) || 'FRESH';
      const cat = p ? db.state.categories.find((c) => c.id === p.categoryId) : null;
      const categoryName = cat ? cat.name : '其他';
      return {
        productId: it.productId,
        productName: it.productName,
        quantity: it.quantity,
        categoryName,
        shelfLifeDays: shelfLife,
        freshnessLevel: level,
        storageTip: tipFor(level, categoryName),
        _k: shelfLife * 10 + levelRank(level)
      };
    })
    .sort((a, b) => a._k - b._k);
  rows.forEach((r, i) => {
    delete r._k;
    r.eatOrder = i + 1;
  });
  return {
    orderNo: o.orderNo,
    orderStatus: o.status,
    itemCount: rows.length,
    eatFirst: rows[0].productName,
    summary: `共 ${rows.length} 件商品：${rows[0].productName} 保质期最短（${rows[0].shelfLifeDays} 天），建议优先食用；冷冻类商品可 -18℃ 长期保存，食用前按序取用更不浪费。`,
    items: rows,
    generatedAt: U.fmt(Date.now())
  };
}

module.exports = { adviceForOrder, tipFor };
