'use strict';
/**
 * web-preview（演示后端）资质准入 + 冷链订单绑定回归。
 *
 * 必须跑在隔离实例上，避免污染演示数据：
 *   PORT=3121 PERSIST=0 node web-preview/server.js
 *   node tests/preview_phase24_regression.cjs http://127.0.0.1:3121
 *
 * 覆盖：运单号回填、订单维度温度接口与归属校验、在途采样绑定、
 * 供应商资质状态口径、信用代码校验、过期资质在建单口与入库口的双向拦截及补证后放行、站内信幂等、
 * 批次库存（FEFO）视图的到期日排序与临期样本。
 */
const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3121';
const ZONE_RANGE = { COLD: [0, 4], FROZEN: [-22, -15], NORMAL: [0, 25], AMBIENT: [0, 30] };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) { pass++; console.log(`  \x1b[32m✔\x1b[0m ${name}${detail ? '：' + detail : ''}`); }
  else { fail++; console.log(`  \x1b[31m✘\x1b[0m ${name}${detail ? '：' + detail : ''}`); }
}
function group(title) { console.log(`\n== ${title} ==`); }

const tokens = {};
async function login(role, username) {
  const r = await fetch(BASE + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: '123456' })
  }).then((x) => x.json());
  if (!r.data || !r.data.token) throw new Error(`${role} 登录失败：${r.message}`);
  tokens[role] = r.data.token;
}
async function req(method, path, role, body) {
  const headers = { Authorization: 'Bearer ' + tokens[role] };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  try { return JSON.parse(text); } catch (e) { return { code: -1, message: text.slice(0, 120) }; }
}
const fmtDate = (offsetDays) => {
  const d = new Date(Date.now() + offsetDays * 86400e3 + 8 * 3600e3);
  return d.toISOString().slice(0, 10);
};

(async () => {
  await login('user', 'user');
  await login('shop', 'shop');

  /* ---------- 冷链订单 / 运单绑定 ---------- */
  group('冷链订单与运单绑定');
  const list = await req('GET', '/api/orders?page=1&size=20', 'user');
  const orders = (list.data && (list.data.records || list.data)) || [];
  const cold = orders.find((o) => o.deliveryType === 'COLD_CHAIN' && o.status === 'SHIPPED')
    || orders.find((o) => o.deliveryType === 'COLD_CHAIN');
  if (!cold) { check('存在冷链订单', false, '演示数据缺少冷链订单'); }
  else {
    check('命中冷链订单', true, `${cold.orderNo} / ${cold.status}`);
    const detail = (await req('GET', `/api/orders/${cold.orderNo}`, 'user')).data || {};
    const shipped = ['SHIPPED', 'DELIVERED', 'COMPLETED'].includes(detail.status);
    if (shipped) {
      check('已发货冷链订单带运单号', detail.waybillNo === 'CC' + cold.orderNo, String(detail.waybillNo));
    } else {
      check('未发货订单不预生成运单', !detail.waybillNo, String(detail.waybillNo));
    }

    const first = await req('GET', `/api/orders/${cold.orderNo}/cold-chain`, 'user');
    check('订单温度接口可达', first.code === 200, `code=${first.code}`);
    let recs = first.data || [];
    if (shipped && !recs.length) {
      console.log('  … 等待在途探针采样（最多 75 秒）');
      for (let i = 0; i < 15 && !recs.length; i++) {
        await sleep(5000);
        recs = (await req('GET', `/api/orders/${cold.orderNo}/cold-chain`, 'user')).data || [];
      }
    }
    if (shipped) check('在途采样按订单绑定', recs.length > 0, `${recs.length} 条`);
    const pids = new Set((detail.items || []).map((i) => i.productId));
    check('记录商品属于该订单', recs.every((r) => pids.has(r.productId)));
    check('记录运单号与订单一致', recs.every((r) => r.waybillNo === detail.waybillNo));
    check('温度落在所属温区内', recs.every((r) => {
      const b = ZONE_RANGE[r.zone];
      return !b || (r.temp >= b[0] && r.temp <= b[1]);
    }));
    const other = await req('GET', `/api/orders/${cold.orderNo}/cold-chain`, 'shop');
    check('非订单所有人不可读取', other.code !== 200, `code=${other.code} ${other.message}`);
  }

  /* ---------- 供应商资质口径 ---------- */
  group('供应商资质状态口径');
  const sup = (await req('GET', '/api/merchant/suppliers', 'shop')).data || [];
  check('供应商列表带资质状态', sup.length > 0 && sup.every((s) => !!s.qualificationStatus));
  const expiredSup = sup.find((s) => s.qualificationStatus === 'EXPIRED');
  const verifiedSup = sup.find((s) => s.qualificationStatus === 'VERIFIED');
  check('存在「证件过期」样本', !!expiredSup, expiredSup ? expiredSup.name : '无');
  check('存在「资质齐全」样本', !!verifiedSup, verifiedSup ? verifiedSup.name : '无');
  check('齐全供应商信用代码为 18 位', !verifiedSup || /^[0-9A-Z]{18}$/.test(verifiedSup.creditCode || ''));

  group('供应商主体四要素（离线核验工具的台账来源）');
  const ident = await req('POST', '/api/merchant/suppliers', 'shop', {
    name: '主体四要素回归-' + Date.now(), contact: '回归', phone: '13900000000',
    legalRepresentative: '陈建国', bankName: '中国银行福州鼓楼支行'
  });
  check('建档写入法定代表人与开户行',
    ident.code === 200 && ident.data && ident.data.legalRepresentative === '陈建国'
      && ident.data.bankName === '中国银行福州鼓楼支行', ident.message);
  if (ident.data) {
    const upd = await req('PUT', `/api/merchant/suppliers/${ident.data.id}`, 'shop', {
      name: ident.data.name, contact: '回归', phone: '13900000000',
      legalRepresentative: '陈建斌', bankName: '招商银行深圳分行'
    });
    check('换法人/开户行更新生效',
      upd.code === 200 && upd.data.legalRepresentative === '陈建斌'
        && upd.data.bankName === '招商银行深圳分行', upd.message);
    const again = (await req('GET', '/api/merchant/suppliers', 'shop')).data || [];
    check('列表回显四要素',
      again.some((s) => s.id === ident.data.id && s.bankName === '招商银行深圳分行'));
    await req('DELETE', `/api/merchant/suppliers/${ident.data.id}`, 'shop');
  }

  const target = expiredSup || verifiedSup;
  if (target) {
    const bad = await req('PUT', `/api/merchant/suppliers/${target.id}`, 'shop',
      { name: target.name, creditCode: '123' });
    check('信用代码格式校验', bad.code !== 200 && /18 位/.test(bad.message || ''), bad.message);

    group('过期资质采购拦截与恢复');
    const prod = ((await req('GET', '/api/merchant/products?page=1&size=1', 'shop')).data || {}).records;
    const productId = prod && prod[0] && prod[0].id;
    if (!productId) check('取到本店商品', false);
    else {
      // 建单口在建单时就拦过期资质（PurchaseServiceImpl.java:186 · 镜像 merchant.js:1537，
      // 注释明确「避免生成必然卡在入库的采购单」），所以这里断言的是「建单被拦 + 存量待入库单入库被拦」，
      // 再补证放行。旧版把过期供应商当正常样本去建单，10-26 起前提失效。
      if (expiredSup) {
        const blockedCreate = await req('POST', '/api/merchant/purchases', 'shop',
          { productId, quantity: 1, unitPrice: 1, supplierId: expiredSup.id, remark: '资质回归用例' });
        check('过期供应商建单被拦',
          blockedCreate.code !== 200 && /资质已过期/.test(blockedCreate.message || ''), blockedCreate.message);

        const pend = ((await req('GET', '/api/merchant/purchases?status=PENDING&size=50', 'shop')).data || {}).records || [];
        const stale = pend.find((x) => x.supplierId === expiredSup.id);
        if (stale) {
          const blocked = await req('POST', `/api/merchant/purchases/${stale.id}/receive`, 'shop');
          check('过期供应商入库被拦截',
            blocked.code !== 200 && /资质已过期/.test(blocked.message || ''), blocked.message);
        } else {
          check('跳过入库拦截用例（过期供应商名下已无待入库单）', true);
        }
      } else {
        check('跳过建单/入库拦截用例（种子无过期资质样本）', true);
      }

      const renewed = await req('PUT', `/api/merchant/suppliers/${target.id}`, 'shop', {
        name: target.name, contact: target.contact, phone: target.phone,
        creditCode: target.creditCode || '91510100MA6CDE1234',
        licenseNo: target.licenseNo || '510100120260A0001',
        foodLicenseNo: target.foodLicenseNo || 'JY1510100000001',
        licenseExpiry: fmtDate(400), foodLicenseExpiry: fmtDate(300)
      });
      check('更新资质后状态转 VERIFIED',
        renewed.data && renewed.data.qualificationStatus === 'VERIFIED',
        renewed.data && renewed.data.qualificationStatus);

      const created = await req('POST', '/api/merchant/purchases', 'shop',
        { productId, quantity: 1, unitPrice: 1, supplierId: target.id, remark: '资质回归用例' });
      const pid = created.data && created.data.id;
      check('补证后建单放行', !!pid, created.message);
      if (pid) {
        const ok = await req('POST', `/api/merchant/purchases/${pid}/receive`, 'shop');
        check('资质恢复后入库放行', ok.code === 200, ok.message);
      }
    }
  }

  /* ---------- 批次库存（FEFO 视图） ---------- */
  group('批次库存视图');
  const batches = (await req('GET', '/api/merchant/purchases/batches', 'shop')).data || [];
  check('批次视图返回数据', batches.length > 0, `${batches.length} 条`);
  const dated = batches.filter((b) => b.expiresAt);
  check('存在带到期日的批次', dated.length >= 2, `${dated.length} 条`);
  const days = dated.map((b) => b.daysLeft);
  check('按到期日升序（先到期先出）', days.every((v, i) => i === 0 || days[i - 1] <= v), days.join(' → '));
  check('同一商品有多批次（FEFO 演示样本）',
    new Set(dated.map((b) => b.productId)).size < dated.length,
    `${new Set(dated.map((b) => b.productId)).size} 个商品 / ${dated.length} 个批次`);
  check('临期批次可被前端标红（剩余 ≤ 7 天）', days.some((v) => v <= 7), `最早 ${Math.min(...days)} 天后到期`);
  check('批次视图带供应商名称', dated.every((b) => !!b.supplier), dated[0] && dated[0].supplier);

  /* ---------- 站内信幂等 ---------- */
  group('资质提醒站内信');
  const notes = (await req('GET', '/api/notifications?page=1&size=50', 'shop')).data || {};
  const qualNotes = (notes.records || notes || []).filter((n) => n.type === 'SUPPLIER');
  check('存在资质提醒', qualNotes.length > 0, qualNotes.map((n) => n.title).join(' / '));
  const bizNos = qualNotes.map((n) => n.bizNo);
  check('按 bizNo 幂等（无重复推送）', new Set(bizNos).size === bizNos.length, `${bizNos.length} 条`);

  console.log(`\n==========================================\n  预览端回归: ${pass} 通过 / ${fail} 失败\n==========================================`);
  // 自然退出（不用 process.exit）：Windows 上强制退出会在 undici 套接字回收时触发 libuv 断言并污染退出码
  process.exitCode = fail ? 1 : 0;
})().catch((e) => { console.error('执行异常:', e.message); process.exit(2); });
