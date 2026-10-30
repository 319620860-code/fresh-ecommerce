'use strict';
/**
 * 惜食盲盒：临期商品打包低价出售（内容购买前隐藏）。
 * 与 Java BlindBoxService/BlindBoxController 对齐；下单走标准订单链路（运费/支付/履约/售后复用）。
 */
const db = require('../lib/store');
const U = require('../lib/util');
const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const D = require('../lib/domain');
const { biz } = require('../lib/core');

function merchantOf(u) {
  const m = db.state.merchants.find((x) => x.userId === u.id);
  if (!m) throw biz('请先完成商家入驻');
  return m;
}
function itemsOf(boxId) {
  return db.state.blindBoxItems.filter((i) => i.boxId === boxId).sort((a, b) => a.id - b.id);
}
function publicVO(b) {
  const items = itemsOf(b.id);
  const cats = [];
  for (const it of items) {
    const p = db.state.products.find((x) => x.id === it.productId);
    const c = p ? db.state.categories.find((x) => x.id === p.categoryId) : null;
    if (c && !cats.includes(c.name)) cats.push(c.name);
    if (cats.length >= 3) break;
  }
  const m = db.state.merchants.find((x) => x.id === b.merchantId);
  return {
    id: b.id, title: b.title, description: b.description,
    price: U.round2(b.price), originalTotal: U.round2(b.originalTotal),
    savePercent: Math.round((1 - b.price / b.originalTotal) * 100),
    stock: b.stock, soldOut: !(b.stock > 0), coverImage: b.coverImage,
    itemCount: items.reduce((s, x) => s + x.quantity, 0),
    categoryHints: cats, merchantName: m ? m.shopName : null
  };
}

module.exports = function register(app) {
  app.get('/api/blind-boxes', (ctx) => {
    ctx.ok(db.state.blindBoxes
      .filter((b) => b.status === 1 && b.stock > 0)
      .sort((a, b) => b.id - a.id)
      .map(publicVO));
  });

  app.get('/api/blind-boxes/:id', (ctx) => {
    const b = db.state.blindBoxes.find((x) => x.id === Number(ctx.params.id));
    if (!b || b.status !== 1) throw biz('盲盒不存在或已下架');
    ctx.ok(publicVO(b));
  });

  app.post('/api/blind-boxes/:id/order', (ctx) => {
    const u = ctx.requireUser();
    const b = db.state.blindBoxes.find((x) => x.id === Number(ctx.params.id));
    if (!b || b.status !== 1) throw biz('盲盒不存在或已下架');
    const body = ctx.body || {};
    const addr = db.state.addresses.find((a) => a.id === Number(body.addressId) && a.userId === u.id);
    if (!addr) throw biz('收货地址不存在');
    if (!(b.stock > 0)) throw biz('盲盒已抢光，看看别的吧');
    const items = itemsOf(b.id);
    if (!items.length) throw biz('盲盒内容缺失，请联系商家');
    // 先校验内含商品库存（与 Java createFromLines 同口径），再扣盲盒份数
    const qtyByProduct = new Map();
    for (const it of items) {
      const p = db.state.products.find((x) => x.id === it.productId);
      if (!p || p.status !== 1) throw biz('盲盒内有商品已失效，请联系商家');
      qtyByProduct.set(p.id, (qtyByProduct.get(p.id) || 0) + (it.quantity || 0));
    }
    for (const [pid, qty] of qtyByProduct) {
      const p = db.state.products.find((x) => x.id === pid);
      if ((p.stock || 0) < qty) throw biz(`「${p.name}」库存不足（需 ${qty} 件，现 ${p.stock || 0} 件）`);
    }
    b.stock -= 1;
    // 与 Java 同口径：按原价占比分摊盲盒价，末行补差
    const lines = [];
    let allocated = 0;
    items.forEach((it, i) => {
      const row = U.round2(it.price * it.quantity);
      const part = i === items.length - 1
        ? U.round2(b.price - allocated)
        : U.round2((row * b.price) / b.originalTotal);
      if (i < items.length - 1) allocated = U.round2(allocated + part);
      lines.push({ productId: it.productId, quantity: it.quantity, price: U.round2(part / it.quantity) });
    });
    const total = U.round2(lines.reduce((s, l) => s + l.price * l.quantity, 0));
    const zone = D.zoneFor(addr.city, total);
    const freight = D.freightFor(zone, total);
    const now = U.fmt(Date.now());
    const order = {
      id: db.nextId('orders'),
      orderNo: 'F' + now.replace(/[-: ]/g, '') + U.randCode(6),
      userId: u.id, merchantId: b.merchantId, addressId: addr.id,
      totalAmount: total, freightAmount: freight, payAmount: U.round2(total + freight),
      status: 'CREATED', orderType: 'NORMAL',
      deliveryType: 'NORMAL', deliveryMode: 'STANDARD',
      receiverName: addr.receiver, receiverPhone: addr.phone,
      receiverAddress: `${addr.province || ''}${addr.city || ''}${addr.district || ''}${addr.detail || ''}`,
      remark: '惜食盲盒：' + b.title + ' [BLIND_BOX:' + b.id + ']',
      couponIds: [], couponDiscount: 0, memberDiscount: 0, pointsDiscount: 0,
      pointsUsed: 0, discountAmount: 0, refundStatus: 'NONE', refundNo: null,
      createdAt: now, updatedAt: now
    };
    db.state.orders.push(order);
    for (const [pid, qty] of qtyByProduct) {
      const p = db.state.products.find((x) => x.id === pid);
      if (p) D.pushStockLog(p, -qty, 'ORDER_RESERVE', null, '盲盒下单预占', u.id);
    }
    for (const l of lines) {
      const p = db.state.products.find((x) => x.id === l.productId);
      db.state.orderItems.push({
        id: db.nextId('orderItems'), orderId: order.id, productId: l.productId,
        productName: p ? p.name : '商品', productImage: p ? p.mainImage : null,
        price: l.price, quantity: l.quantity, freshnessLevel: p ? p.freshnessLevel : 'FRESH',
        createdAt: now
      });
    }
    db.save();
    ctx.ok({ orderNo: order.orderNo, boxId: b.id, title: b.title, price: U.round2(b.price) });
  });

  /* ---------- 商家侧 ---------- */
  app.get('/api/merchant/blind-boxes', (ctx) => {
    const m = merchantOf(ctx.requireUser());
    ctx.ok(db.state.blindBoxes
      .filter((b) => b.merchantId === m.id)
      .sort((a, b) => b.id - a.id)
      .map((b) => Object.assign(publicVO(b), { status: b.status, items: itemsOf(b.id) })));
  });

  app.post('/api/merchant/blind-boxes', (ctx) => {
    const m = merchantOf(ctx.requireUser());
    const body = ctx.body || {};
    const title = String(body.title || '').trim();
    if (!title) throw biz('请填写盲盒名称');
    if (title.length > 60) throw biz('盲盒名称最多 60 字');
    const price = U.round2(Number(body.price || 0));
    if (!(price > 0)) throw biz('盲盒价格必须大于 0');
    const stock = Math.floor(Number(body.stock || 0));
    if (!(stock >= 1 && stock <= 999)) throw biz('库存需在 1-999 份之间');
    const rawItems = Array.isArray(body.items) ? body.items : [];
    if (!rawItems.length) throw biz('请选择盲盒内商品');
    if (rawItems.length > 6) throw biz('盲盒最多装 6 件商品');
    const items = [];
    const qtyByProduct = new Map();
    let originalTotal = 0;
    let cover = body.coverImage ? String(body.coverImage) : null;
    for (const it of rawItems) {
      const p = db.state.products.find((x) => x.id === Number(it.productId));
      if (!p || p.status !== 1 || p.merchantId !== m.id) throw biz('盲盒内有商品不存在、已下架或不属于本店');
      const nowMs = Date.now();
      const inPresale = db.state.presales.some((x) => x.productId === p.id && x.status === 1
        && parseTime(x.startTime) <= nowMs && nowMs <= parseTime(x.endTime));
      if (inPresale) throw biz('「' + p.name + '」正在预售中，不能放进盲盒');
      const qty = Math.floor(Number(it.quantity || 0));
      if (!(qty >= 1 && qty <= 5)) throw biz('单件商品数量需在 1-5 之间');
      qtyByProduct.set(p.id, (qtyByProduct.get(p.id) || 0) + qty);
      items.push({ productId: p.id, productName: p.name, price: p.price, quantity: qty });
      originalTotal = U.round2(originalTotal + p.price * qty);
      if (!cover) cover = p.mainImage;
    }
    // 多行同一商品累计后校验库存，防止「承诺的件数 > 实际库存」的死盒
    for (const [pid, qty] of qtyByProduct) {
      const p = db.state.products.find((x) => x.id === pid);
      if (!p || (p.stock || 0) < qty) {
        throw biz(`「${p ? p.name : "商品" + pid}」库存不足（需 ${qty} 件，现 ${p ? p.stock || 0 : 0} 件）`);
      }
    }
    if (price >= originalTotal) throw biz('盲盒价需低于内含商品原价合计 ¥' + Number(originalTotal.toFixed(2)));
    const box = {
      id: db.nextId('blindBoxes'), merchantId: m.id, title,
      description: body.description ? String(body.description).slice(0, 200) : null,
      price, originalTotal, stock, coverImage: cover, status: 1,
      createdAt: U.fmt(Date.now()), updatedAt: U.fmt(Date.now())
    };
    db.state.blindBoxes.push(box);
    items.forEach((i) => db.state.blindBoxItems.push(Object.assign({ id: db.nextId('blindBoxItems'), boxId: box.id }, i)));
    db.save();
    ctx.ok(Object.assign(publicVO(box), { status: 1, items: itemsOf(box.id) }));
  });

  app.put('/api/merchant/blind-boxes/:id/status', (ctx) => {
    const m = merchantOf(ctx.requireUser());
    const b = db.state.blindBoxes.find((x) => x.id === Number(ctx.params.id));
    if (!b || b.merchantId !== m.id) throw biz('盲盒不存在');
    b.status = Number(ctx.q('status')) === 0 ? 0 : 1;
    b.updatedAt = U.fmt(Date.now());
    db.save();
    ctx.ok(Object.assign(publicVO(b), { status: b.status }));
  });
};
