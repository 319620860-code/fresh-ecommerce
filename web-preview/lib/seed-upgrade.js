'use strict';
/**
 * SEED_VERSION 18 → 19 的一次性增量补齐。
 *
 * 背景：data/seed.js 与 lib/demo-extras.js 加了新内容，但老 state.json 不会随种子变化自动更新。
 * 按项目「幂等自愈」口径，这里只做增量：补缺失字段、补缺失行、修历史主键冲撞；
 * 不重灌整表、不删除任何运行期数据（订单/购物车/资金流水/通知等保持原样）。
 *
 * 覆盖的差异（对照 18 版种子）：
 * 1) deliveryZones 补 province / district；
 * 2) 新店两件商品在旧库里曾因自增序列未对齐拿到 id 1、2，与老店商品主键冲撞 → 纠偏回 15、16；
 * 3) SLA_TIMEOUT_COMP 券模板 perLimit 由 99 收敛为 1（自助领取上限，与种子/闸门同口径）；
 * 4) SLA 提醒通知的 createdAt 为毫秒数字（旧种子写法），统一成种子同款日期字符串。
 */
const U = require('./util');

function clone(v) {
  return v && typeof v === 'object' ? JSON.parse(JSON.stringify(v)) : v;
}

/** 只补目标行缺失的键，绝不覆盖已有运行期值 */
function fillMissing(target, src) {
  let n = 0;
  for (const k of Object.keys(src)) {
    if (!(k in target)) {
      target[k] = clone(src[k]);
      n += 1;
    }
  }
  return n;
}

function upgradeProducts(state, seed, report) {
  const list = Array.isArray(state.products) ? state.products : (state.products = []);
  const seedProducts = Array.isArray(seed.products) ? seed.products : [];
  const touched = new Map(); // oldId -> { newId, name }
  for (const sp of seedProducts) {
    let p = list.find((x) => x.name === sp.name);
    if (!p) {
      let id = sp.id;
      if (list.some((x) => x.id === id)) {
        id = list.reduce((m, x) => Math.max(m, Number(x.id) || 0), 0) + 1;
      }
      p = clone(sp);
      p.id = id;
      list.push(p);
      report.productsAdded += 1;
      continue;
    }
    report.fields += fillMissing(p, sp);
    if (p.id !== sp.id && !list.some((x) => x !== p && x.id === sp.id)) {
      touched.set(p.id, { newId: sp.id, name: p.name });
      report.productsReIded.push(`${p.name}: ${p.id}→${sp.id}`);
      p.id = sp.id;
    }
  }
  // 引用纠偏：只改能由行内商品名确认归属的明细，其余（无商品名的购物车/埋点）保持不动
  const movedItems = new Map(); // orderItemId -> new productId
  for (const it of state.orderItems || []) {
    const hit = touched.get(it.productId);
    if (hit && it.productName === hit.name) {
      it.productId = hit.newId;
      movedItems.set(it.id, hit.newId);
      report.refs += 1;
    }
  }
  for (const rv of state.reviews || []) {
    const np = movedItems.get(rv.orderItemId);
    if (np != null && rv.productId !== np) {
      rv.productId = np;
      report.refs += 1;
    }
  }
}

function upgrade(state, seed) {
  const report = { fields: 0, productsAdded: 0, productsReIded: [], couponPerLimit: 0, timeFixed: 0, refs: 0 };
  // 通用字段补齐：按 id 匹配，只补缺失键；商品单独处理（见 upgradeProducts）
  for (const t of Object.keys(seed)) {
    if (t === 'products') continue;
    const src = seed[t];
    const dst = state[t];
    if (!Array.isArray(src) || !Array.isArray(dst)) continue;
    const byId = new Map();
    for (const r of dst) if (r && r.id != null && !byId.has(r.id)) byId.set(r.id, r);
    for (const sr of src) {
      const cr = byId.get(sr.id);
      if (cr) report.fields += fillMissing(cr, sr);
    }
  }

  upgradeProducts(state, seed, report);

  // 内部补偿券：自助领取上限按种子收敛（历史脏值为 99）
  const tpl = (state.couponTemplates || []).find((x) => x.templateCode === 'SLA_TIMEOUT_COMP');
  const stpl = (seed.couponTemplates || []).find((x) => x.templateCode === 'SLA_TIMEOUT_COMP');
  if (tpl && stpl && Number(tpl.perLimit) !== Number(stpl.perLimit)) {
    tpl.perLimit = Number(stpl.perLimit);
    report.couponPerLimit = 1;
  }

  // 通知时间：旧种子把 SLA 提醒写成毫秒数字，统一成 'YYYY-MM-DD HH:mm:ss'
  for (const n of state.notifications || []) {
    if (n && typeof n.createdAt === 'number') {
      n.createdAt = U.fmt(n.createdAt);
      report.timeFixed += 1;
    }
  }

  return report;
}

module.exports = { upgrade };
