'use strict';
/**
 * 菜谱推荐（内置菜谱库，与 Java RecipeService 逐字对齐）：
 * 按订单食材或指定商品匹配，返回用到/缺少的食材（缺料可一键加购）。
 */
const db = require('./store');
const { biz } = require('./core');

const CATALOG = [
  {
    id: 'tomato-egg', name: '番茄炒蛋', emoji: '🍅', scene: '快手家常', timeMinutes: 10, difficulty: '简单',
    ingredients: [
      { name: '有机西红柿', productId: 13, amount: '2 个' },
      { name: '散养土鸡蛋', productId: 7, amount: '3 枚' },
      { name: '葱花', productId: null, amount: '少许' }
    ],
    steps: ['西红柿切块，鸡蛋打散加少许盐', '热油滑炒鸡蛋至凝固盛出', '爆香葱花下西红柿炒软', '回锅鸡蛋翻匀出锅']
  },
  {
    id: 'spinach-soup', name: '菠菜蛋花汤', emoji: '🥬', scene: '快手家常', timeMinutes: 10, difficulty: '简单',
    ingredients: [
      { name: '有机菠菜', productId: 12, amount: '1 把' },
      { name: '散养土鸡蛋', productId: 7, amount: '1 枚' },
      { name: '香油', productId: null, amount: '几滴' }
    ],
    steps: ['菠菜洗净焯水 10 秒', '清水烧开下菠菜', '淋入蛋液搅出蛋花', '点香油出锅']
  },
  {
    id: 'garlic-shrimp', name: '蒜蓉粉丝蒸虾', emoji: '🦐', scene: '周末硬菜', timeMinutes: 25, difficulty: '中等',
    ingredients: [
      { name: '厄瓜多尔冻白虾', productId: 9, amount: '10 只' },
      { name: '粉丝', productId: null, amount: '1 把' },
      { name: '蒜蓉', productId: null, amount: '2 头' }
    ],
    steps: ['白虾解冻开背去虾线', '粉丝泡软垫底摆虾', '铺蒜蓉大火蒸 8 分钟', '淋热油与蒸鱼豉油']
  },
  {
    id: 'steamed-crab', name: '清蒸大闸蟹', emoji: '🦀', scene: '周末硬菜', timeMinutes: 20, difficulty: '简单',
    ingredients: [
      { name: '阳澄湖大闸蟹', productId: 10, amount: '4 只' },
      { name: '姜醋汁', productId: null, amount: '1 碟' }
    ],
    steps: ['蟹刷净绑好肚皮朝上', '水开后大火蒸 12-15 分钟', '配姜醋汁趁热吃']
  },
  {
    id: 'white-cut-chicken', name: '白切清远鸡', emoji: '🐔', scene: '周末硬菜', timeMinutes: 45, difficulty: '中等',
    ingredients: [
      { name: '清远鸡', productId: 8, amount: '半只' },
      { name: '姜葱蘸料', productId: null, amount: '1 碟' }
    ],
    steps: ['整鸡冷水下锅加姜片', '水开转小火浸煮 25 分钟', '捞出过冰水收紧鸡皮', '斩件配姜葱蘸料']
  },
  {
    id: 'steak-spinach', name: '香煎牛排配菠菜', emoji: '🥩', scene: '一人食', timeMinutes: 15, difficulty: '中等',
    ingredients: [
      { name: '精品牛排', productId: 14, amount: '1 块' },
      { name: '有机菠菜', productId: 12, amount: '1 把' },
      { name: '黄油黑胡椒', productId: null, amount: '适量' }
    ],
    steps: ['牛排回温吸干水分撒盐', '大火每面煎 90 秒', '下黄油淋面静置 5 分钟', '菠菜快炒垫底摆盘']
  },
  {
    id: 'dim-sum', name: '虾饺时蔬蒸点', emoji: '🥟', scene: '一人食', timeMinutes: 15, difficulty: '简单',
    ingredients: [
      { name: '手工虾饺皇', productId: 11, amount: '8 只' },
      { name: '有机菠菜', productId: 12, amount: '1 把' }
    ],
    steps: ['虾饺水开后蒸 8 分钟', '菠菜焯水切段', '配醋碟一起吃']
  },
  {
    id: 'fruit-cup', name: '水果酸奶杯', emoji: '🍓', scene: '早餐轻食', timeMinutes: 5, difficulty: '简单',
    ingredients: [
      { name: '丹东 99 草莓', productId: 3, amount: '6 颗' },
      { name: '云南蓝莓', productId: 4, amount: '1 盒' },
      { name: '山东烟台红富士苹果', productId: 1, amount: '半个' },
      { name: '酸奶', productId: null, amount: '1 杯' }
    ],
    steps: ['水果洗净切块', '杯底铺酸奶', '码上水果再淋一层酸奶']
  },
  {
    id: 'lamb-chop', name: '香煎羊排', emoji: '🍖', scene: '周末硬菜', timeMinutes: 30, difficulty: '中等',
    ingredients: [
      { name: '内蒙古草原羔羊腿', productId: 6, amount: '2 块' },
      { name: '迷迭香', productId: null, amount: '少许' }
    ],
    steps: ['羊排解冻擦干撒盐黑胡椒', '热锅每面煎 2 分钟', '加迷迭香黄油淋面', '静置 5 分钟切块']
  },
  {
    id: 'apple-soup', name: '苹果银耳羹', emoji: '🍎', scene: '早餐轻食', timeMinutes: 60, difficulty: '简单',
    ingredients: [
      { name: '山东烟台红富士苹果', productId: 1, amount: '1 个' },
      { name: '银耳', productId: null, amount: '半朵' },
      { name: '冰糖', productId: null, amount: '适量' }
    ],
    steps: ['银耳泡发撕小朵炖 40 分钟', '苹果切块下锅再炖 15 分钟', '加冰糖融化即可']
  }
];

function score(recipe, basis) {
  const matched = [];
  const missing = [];
  const seen = new Set();
  for (const ing of recipe.ingredients) {
    const hit = ing.productId != null && basis.has(ing.productId) && !seen.has(ing.productId);
    if (hit) {
      seen.add(ing.productId);
      matched.push(ing.name);
    } else {
      missing.push({ name: ing.name, productId: ing.productId });
    }
  }
  return Object.assign({}, recipe, {
    matched,
    missing,
    matchCount: matched.length,
    reason: matched.length ? `用到了「${matched.join('」「')}」` : '为你精选'
  });
}

/** 订单不存在/非本人由本函数抛错，调用方（AI）自行降级 */
function recommend(u, orderNo, productId, limit = 3) {
  const n = Math.min(6, Math.max(1, Number(limit) || 3));
  const basis = new Map();
  let source = 'ALL';
  let basisOrderNo = null;
  if (orderNo && String(orderNo).trim()) {
    const no = String(orderNo).trim();
    const o = db.state.orders.find((x) => x.orderNo === no && x.userId === u.id);
    if (!o) throw biz('订单不存在');
    for (const it of db.state.orderItems.filter((x) => x.orderId === o.id)) {
      if (it.productId != null && !basis.has(it.productId)) basis.set(it.productId, it.productName);
    }
    source = 'ORDER';
    basisOrderNo = o.orderNo;
  } else if (productId != null) {
    const p = db.state.products.find((x) => x.id === Number(productId));
    if (!p) throw biz('商品不存在');
    basis.set(p.id, p.name);
    source = 'PRODUCT';
  }
  let candidates = CATALOG.map((r) => score(r, basis));
  if (basis.size > 0) candidates = candidates.filter((c) => c.matchCount > 0);
  candidates.sort((a, b) => b.matchCount - a.matchCount || a.timeMinutes - b.timeMinutes);
  const recipes = candidates.slice(0, n).map((c) => {
    const out = Object.assign({}, c);
    delete out.matchCount;
    return out;
  });
  return {
    source,
    orderNo: basisOrderNo,
    basisProducts: [...basis.entries()].map(([id, name]) => ({ id, name })),
    recipes
  };
}

module.exports = { recommend, CATALOG };
