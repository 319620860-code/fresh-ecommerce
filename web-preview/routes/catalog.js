'use strict';
/** 商品目录：分类 / 商品列表详情 / 热销 / 智能推荐 / 搜索建议 / 运费配置 / 配送区域 */
const db = require('../lib/store');
const U = require('../lib/util');
const D = require('../lib/domain');
const { biz } = require('../lib/core');

/** 搜索同义词表（与后端 keyword 扩展一致） */
const SYNONYMS = {
  '番茄': ['西红柿', '洋柿子'], '西红柿': ['番茄'], '榴莲': ['金枕榴莲', '猫山王'],
  '草莓': ['丹东草莓', '红颜草莓'], '苹果': ['红富士', '烟台苹果'], '车厘子': ['大樱桃', '樱桃'],
  '奇异果': ['猕猴桃', '阳光金果'], '虾': ['白虾', '基围虾', '厄瓜多尔白虾'],
  '蟹': ['大闸蟹', '阳澄湖大闸蟹'], '蛋': ['鸡蛋', '土鸡蛋'], '鸡': ['土鸡', '清远鸡', '三黄鸡'],
  '牛奶': ['鲜牛奶', '巴氏奶'], '梨': ['香梨', '库尔勒香梨'], '蓝莓': ['云南蓝莓', '高山蓝莓'],
  '羊肉': ['羔羊腿', '羊腿'], '牛排': ['牛肉'], '菠菜': ['有机菠菜'], '榴莲果': ['金枕榴莲']
};

function keywordMatch(p, keyword) {
  if (!keyword) return 0;
  const k = keyword.trim();
  if (!k) return 0;
  if (p.name === k) return 100;
  if (p.name.startsWith(k)) return 80;
  if (p.name.includes(k)) return 60;
  if ((p.subtitle || '').includes(k)) return 40;
  if ((p.description || '').includes(k)) return 20;
  const syns = SYNONYMS[k] || [];
  for (const s of syns) {
    if (p.name === s) return 35;
    if (p.name.includes(s)) return 25;
    if (p.subtitle && p.subtitle.includes(s)) return 15;
  }
  return 0;
}

module.exports = function register(app) {
  /* 分类树 */
  app.get('/api/categories', (ctx) => {
    const roots = db.state.categories.filter((c) => c.parentId === 0).sort((a, b) => a.sort - b.sort);
    ctx.ok(roots.map((r) => ({
      id: r.id, name: r.name, icon: r.icon, sort: r.sort,
      children: db.state.categories
        .filter((c) => c.parentId === r.id)
        .sort((a, b) => a.sort - b.sort)
        .map((c) => ({ id: c.id, name: c.name, icon: c.icon, sort: c.sort, children: null }))
    })));
  });

  /* 商品分页 */
  app.get('/api/products', (ctx) => {
    const categoryId = ctx.q('categoryId');
    const keyword = ctx.q('keyword');
    const freshnessLevel = ctx.q('freshnessLevel');
    const coldChain = ctx.q('coldChain');
    const discount = ctx.q('discount');
    const sort = ctx.q('sort');
    let list = db.state.products.filter((p) => p.status === 1);
    // 按商家筛选：宣传页导流（/products?merchant=N）进店看该店的货
    if (ctx.q('merchantId')) list = list.filter((p) => p.merchantId === Number(ctx.q('merchantId')));
    if (categoryId) {
      const cid = Number(categoryId);
      const childIds = db.state.categories.filter((c) => c.parentId === cid).map((c) => c.id);
      list = list.filter((p) => p.categoryId === cid || childIds.includes(p.categoryId));
    }
    if (freshnessLevel) list = list.filter((p) => p.freshnessLevel === freshnessLevel);
    if (U.toBool(coldChain)) list = list.filter((p) => p.coldChainRequired === 1);
    if (U.toBool(discount)) list = list.filter((p) => p.discountPrice != null);
    if (ctx.q('servingTag')) list = list.filter((p) => p.servingTag === ctx.q('servingTag'));
    if (keyword && keyword.trim()) {
      list = list.map((p) => ({ p, score: keywordMatch(p, keyword) })).filter((x) => x.score > 0)
        .sort((a, b) => b.score - a.score || b.p.sales - a.p.sales)
        .map((x) => x.p);
    } else if (sort === 'price_asc') {
      list = [...list].sort((a, b) => D.effPrice(a) - D.effPrice(b));
    } else if (sort === 'price_desc') {
      list = [...list].sort((a, b) => D.effPrice(b) - D.effPrice(a));
    } else if (sort === 'new') {
      list = [...list].sort((a, b) => b.id - a.id);
    } else {
      list = [...list].sort((a, b) => b.sales - a.sales);
    }
    const page = U.page(list, ctx.q('page', 1), ctx.q('size', 12));
    page.records = page.records.map((p) => D.productVO(p));
    ctx.ok(page);
  });

  /* 商品详情 */
  app.get('/api/products/:id', (ctx) => {
    const p = D.P(ctx.params.id);
    if (!p || p.status !== 1) throw biz('商品不存在或已下架');
    ctx.ok(D.productDetailVO(p));
  });

  /* D3：商品冷链温控采样（C 端，最新在前；附温区合规区间供结算前校验） */
  app.get('/api/products/:id/cold-chain', (ctx) => {
    const p = D.P(ctx.params.id);
    if (!p) throw biz('商品不存在');
    const limit = Math.min(48, U.toInt(ctx.q('limit', 24), 24));
    const list = db.state.temperatureRecords
      .filter((r) => r.productId === p.id)
      .sort((a, b) => (a.recordedAt < b.recordedAt ? 1 : -1))
      .slice(0, limit);
    ctx.ok(list.map((r) => {
      const bounds = D.COLD_ZONE_BOUNDS[r.zone] || null;
      return {
        id: r.id, zone: r.zone, temp: r.temp, status: r.status, recordedAt: r.recordedAt,
        zoneMin: bounds ? bounds[0] : null, zoneMax: bounds ? bounds[1] : null,
        compliant: bounds ? r.status !== 'WARN' && r.temp >= bounds[0] && r.temp <= bounds[1] : true
      };
    }));
  });

  /* 到货提醒（温控异常/缺货时登记，恢复供应后站内信通知） */
  app.post('/api/products/:id/arrival-reminder', (ctx) => {
    const u = ctx.requireUser();
    const p = D.P(ctx.params.id);
    if (!p || p.status !== 1) throw biz('商品不存在或已下架');
    D.pushNotification(u.id, 'STOCK', '到货提醒已登记',
      `「${p.name}」恢复供应后将第一时间通知你。`, `/product/${p.id}`, `ARRIVAL:${u.id}:${p.id}`);
    ctx.ok(null);
  });

  /* 热销榜 */
  app.get('/api/products/hot', (ctx) => {
    const limit = Math.min(50, U.toInt(ctx.q('limit', 8), 8));
    ctx.ok(db.state.products.filter((p) => p.status === 1)
      .sort((a, b) => b.sales - a.sales).slice(0, limit).map((p) => D.productVO(p)));
  });

  /* 智能推荐 */
  app.get('/api/products/recommend', (ctx) => {
    const limit = Math.min(20, U.toInt(ctx.q('limit', 8), 8));
    const productId = ctx.q('productId') ? Number(ctx.q('productId')) : null;
    const categoryId = ctx.q('categoryId') ? Number(ctx.q('categoryId')) : null;
    const user = ctx.user;
    let list = db.state.products.filter((p) => p.status === 1 && p.id !== productId);

    // 行为权重：VIEW/CLICK=1，CART=3，ORDER=5
    const weights = { VIEW: 1, CLICK: 1, CART: 3, ORDER: 5, EXPOSE: 0 };
    const beh = new Map();
    if (user) {
      const since = U.fmtDate(U.daysAgo(30));
      for (const b of db.state.behaviors) {
        if (b.userId !== user.id || b.createdAt < since) continue;
        beh.set(b.productId, (beh.get(b.productId) || 0) + (weights[b.type] || 0));
      }
      for (const ci of db.state.cartItems.filter((c) => c.userId === user.id)) {
        beh.set(ci.productId, (beh.get(ci.productId) || 0) + 3);
      }
      for (const o of db.state.orders.filter((o) => o.userId === user.id && ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status)).slice(-10)) {
        for (const it of db.state.orderItems.filter((i) => i.orderId === o.id)) {
          beh.set(it.productId, (beh.get(it.productId) || 0) + 5);
        }
      }
    }
    // 偏好分类加权
    let prefCats = new Set();
    if (user) {
      for (const [pid] of beh) {
        const p = D.P(pid);
        if (p) prefCats.add(p.categoryId);
      }
    }
    if (categoryId) prefCats.add(categoryId);

    const scored = list.map((p) => {
      let score = p.sales * 0.4 + (p.discountPrice != null ? 200 : 0);
      score += (beh.get(p.id) || 0) * 30;
      if (prefCats.has(p.categoryId)) score += 150;
      if (productId) {
        const src = D.P(productId);
        if (src && src.categoryId === p.categoryId) score += 300;
      }
      const reasons = [];
      if (productId) {
        const src = D.P(productId);
        if (src && src.categoryId === p.categoryId) reasons.push('同分类');
      }
      if (prefCats.has(p.categoryId)) reasons.push('偏好分类');
      if (beh.has(p.id)) reasons.push('浏览/加购过');
      if (p.discountPrice != null) reasons.push('临期折扣');
      if (!reasons.length) reasons.push('热销');
      return { p, score: U.round2(score), reason: reasons.slice(0, 3).join('·') };
    });
    scored.sort((a, b) => b.score - a.score);
    ctx.ok(scored.slice(0, limit).map((x) => ({ ...D.productVO(x.p), recommendReason: x.reason, recommendScore: x.score })));
  });

  /* 搜索同义词建议 */
  app.get('/api/products/search-suggest', (ctx) => {
    const keyword = (ctx.q('keyword') || '').trim();
    if (!keyword) { ctx.ok([]); return; }
    ctx.ok(SYNONYMS[keyword] || []);
  });

  /* 满额免运费配置 */
  app.get('/api/config/freight', (ctx) => {
    ctx.ok({ enabled: D.FREE_FREIGHT_THRESHOLD > 0, freeFreightThreshold: D.FREE_FREIGHT_THRESHOLD });
  });

  /* 配送区域 */
  app.get('/api/delivery-zones', (ctx) => {
    ctx.ok(db.state.deliveryZones.map((z) => ({ ...z })));
  });
};
