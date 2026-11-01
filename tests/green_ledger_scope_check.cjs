'use strict';
/**
 * 绿色账本计入口径回归测试（镜像端）
 *
 * 覆盖本轮修复：镜像以前只认 dynamicPrice（商家采纳智能定价建议后才写入），
 * 种子/到期扫描挂的 discountPrice 成交一律不计，与 Java（按生效中的 discount_reminder
 * 判定，两类折扣都计）口径不一致，导致线上少记一批真实减碳。
 *
 * 用法：node tests/green_ledger_scope_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'green-scope-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'green-scope-secret-0123456789';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3159));

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const U = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'util'));
  const D = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'domain'));
  const GR = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'green'));

  const buyer = db.state.users.find((u) => u.username === 'user');
  const seq = { n: 0 };
  // 造一张「已支付」订单，行价 = 传入成交价
  const mkOrder = (p, dealPrice) => {
    seq.n += 1;
    const orderNo = `GRN${Date.now()}${seq.n}`;
    const o = {
      id: db.nextId('orders'), orderNo, userId: buyer.id, merchantId: p.merchantId,
      status: 'PAID', totalAmount: dealPrice, freightAmount: 0, payAmount: dealPrice,
      payTime: U.fmt(Date.now()), createdAt: U.fmt(Date.now())
    };
    db.state.orders.push(o);
    db.state.orderItems.push({
      id: db.nextId('orderItems'), orderId: o.id, productId: p.id, productName: p.name,
      price: dealPrice, quantity: 2, subtotal: dealPrice * 2, freshnessLevel: p.freshnessLevel,
      createdAt: U.fmt(Date.now())
    });
    return o;
  };
  const ledgerOf = (orderNo) => db.state.greenLedger.filter((g) => g.orderNo === orderNo);

  // A. 种子临期折扣（discountPrice 在生效窗口内）
  const pa = db.state.products.find((x) => x.discountPrice > 0 && x.price > x.discountPrice
    && (!x.discountExpireAt || new Date(String(x.discountExpireAt).replace(' ', 'T') + '+08:00') > Date.now()))
    || (() => { const q = db.state.products.find((x) => x.merchantId === 1); q.discountPrice = U.round2(q.price * 0.8); q.discountRate = 0.8; q.discountExpireAt = U.fmt(Date.now() + 3 * 86400e3); return q; })();
  pa.dynamicPrice = null;
  pa.dynamicExpireAt = null;
  const oa = mkOrder(pa, Number(pa.discountPrice));
  GR.awardForOrder(oa);
  check('A 种子临期折扣成交计入绿色账本（本轮修复点）',
    ledgerOf(oa.orderNo).length === 1 && ledgerOf(oa.orderNo)[0].itemsCount === 2,
    `商品=${pa.name} 折扣价=${pa.discountPrice} 记录=${JSON.stringify(ledgerOf(oa.orderNo)[0] || {}).slice(0, 110)}`);

  // B. 商家采纳后的动态折扣也要计
  const pb = db.state.products.find((x) => x.merchantId === 1 && x.id !== pa.id);
  pb.discountPrice = null;
  pb.discountExpireAt = null;
  pb.dynamicPrice = U.round2(pb.price * 0.7);
  pb.dynamicRate = 0.7;
  pb.dynamicExpireAt = U.fmt(Date.now() + 2 * 86400e3);
  const ob = mkOrder(pb, Number(pb.dynamicPrice));
  GR.awardForOrder(ob);
  check('B 动态折扣成交仍计入（原口径不回退）', ledgerOf(ob.orderNo).length === 1,
    `动态价=${pb.dynamicPrice}`);

  // C. 原价成交不计
  const oc = mkOrder(pb, Number(pb.price));
  GR.awardForOrder(oc);
  check('C 原价成交不计入', ledgerOf(oc.orderNo).length === 0);

  // D. 折扣越界（过期）不计
  pb.dynamicExpireAt = U.fmt(Date.now() - 3600e3);
  const od = mkOrder(pb, Number(pb.dynamicPrice));
  GR.awardForOrder(od);
  check('D 折扣已过生效窗口不计入（与 T29-B 回落口径一致）',
    ledgerOf(od.orderNo).length === 0 && Number(D.effPrice(pb)) === Number(pb.price),
    `生效价回落为=${D.effPrice(pb)} 原价=${pb.price}`);

  // E. 幂等：同一单重复调用不叠加
  pa.dynamicPrice = null; pa.dynamicExpireAt = null;
  const before = ledgerOf(oa.orderNo).length;
  GR.awardForOrder(oa);
  GR.awardForOrder(oa);
  check('E 同订单幂等（不重复记账与发分）', ledgerOf(oa.orderNo).length === before,
    `调用 3 次后记录数=${ledgerOf(oa.orderNo).length}`);

  // F. 绿积分确实进了积分台账
  const pl = db.state.pointsLogs.filter((x) => String(x.bizNo || '').startsWith('GREEN:') && x.userId === buyer.id);
  check('F 绿积分进积分台账（可被下单抵扣消费）', pl.length >= 1,
    `GREEN 流水 ${pl.length} 条，最新 ${pl.length ? pl[pl.length - 1].points : 0} 分`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
