'use strict';
/**
 * 鲜达生鲜 Mock API 全功能回归（对运行中的服务执行）
 * 用法: node tests/mock_api_e2e.cjs [baseUrl]
 */
const BASE = process.argv[2] || 'http://127.0.0.1:8081';
const fs = require('fs');
const path = require('path');

let PASS = 0;
let FAIL = 0;
const failures = [];

function ok(cond, name, extra = '') {
  if (cond) { PASS++; console.log(`  ✔ ${name}`); }
  else { FAIL++; failures.push(name); console.log(`  ✘ ${name} ${extra}`); }
}

async function api(method, path, { body, token, raw, headers = {} } = {}) {
  const h = { ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  let payload;
  if (raw !== undefined) {
    payload = raw;
    h['Content-Type'] = h['Content-Type'] || 'application/octet-stream';
  } else if (body !== undefined) {
    payload = JSON.stringify(body);
    h['Content-Type'] = 'application/json';
  }
  const res = await fetch(BASE + path, { method, headers: h, body: payload });
  let json = null;
  try { json = await res.json(); } catch { /* non-json */ }
  return { status: res.status, json };
}

const section = (name) => console.log(`\n== ${name} ==`);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  /* ========== 1. 认证 ========== */
  section('认证中心');
  {
    const r = await api('POST', '/api/auth/login', { body: { username: 'user', password: '123456' } });
    ok(r.status === 200 && r.json.code === 200 && r.json.data.token, '消费者登录', JSON.stringify(r.json).slice(0, 120));
    global.userToken = r.json.data.token;
    global.userId = r.json.data.user.id;
    ok(r.json.data.user.role === 'USER' && !!r.json.data.user.phone, '登录返回用户信息（含完整手机号，对齐后端 toVO 契约）');

    const bad = await api('POST', '/api/auth/login', { body: { username: 'user', password: 'wrong' } });
    ok(bad.json.code === 500 && bad.json.message.includes('用户名或密码错误'), '错误密码被拒绝');

    const shop = await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } });
    global.shopToken = shop.json.data.token;
    ok(!!global.shopToken, '商家登录');

    const admin = await api('POST', '/api/auth/login', { body: { username: 'admin', password: '123456' } });
    global.adminToken = admin.json.data.token;
    ok(!!global.adminToken, '管理员登录');

    const cap = await api('GET', '/api/auth/captcha');
    ok(cap.json.data.key && cap.json.data.image.startsWith('data:image/svg+xml'), '图形验证码可获取');

    const sms = await api('POST', '/api/auth/sms/send', { body: { phone: '13800000003', scene: 'LOGIN' } });
    ok(sms.json.data.mock === true && /^\d{6}$/.test(sms.json.data.code), '短信验证码下发（演示回显）');
    const smsLogin = await api('POST', '/api/auth/sms/login', { body: { phone: '13800000003', code: sms.json.data.code } });
    ok(smsLogin.json.data.token && !smsLogin.data?.needSelect, '验证码登录');

    const reg = await api('POST', '/api/auth/register', { body: { username: 'e2e_tester', password: '123456', nickname: '回归用户', phone: '13812345678' } });
    ok(reg.json.code === 200 && reg.json.data > 0, '注册新用户');
    const regLogin = await api('POST', '/api/auth/login', { body: { username: 'e2e_tester', password: '123456' } });
    ok(!!regLogin.json.data.token, '新用户登录');
    global.newToken = regLogin.json.data.token;

    const profile = await api('GET', '/api/auth/profile', { token: global.userToken });
    ok(profile.json.data.username === 'user', '当前用户信息');

    const noAuth = await api('GET', '/api/cart');
    ok(noAuth.status === 401 && noAuth.json.code === 401, '未登录访问受保护接口返回 401');

    const notFound = await api('GET', '/api/no-such-endpoint');
    ok(notFound.status === 404 && notFound.json.code === 404, '未知接口返回 404');
  }

  /* ========== 2. 商品目录 ========== */
  section('商品目录');
  {
    const cats = await api('GET', '/api/categories');
    ok(cats.json.data.length === 6 && cats.json.data[0].children.length > 0, '分类树（6 个一级）');

    const list = await api('GET', '/api/products?page=1&size=12');
    ok(list.json.data.total === 14 && list.json.data.records.length === 12, '商品分页', `total=${list.json.data.total}`);
    ok(list.json.data.pages === 2, '分页页数正确');

    const kw = await api('GET', '/api/products?keyword=' + encodeURIComponent('番茄'));
    ok(kw.json.data.records.some((p) => p.name.includes('西红柿')), '关键词同义词搜索（番茄→西红柿）');

    const cold = await api('GET', '/api/products?coldChain=true');
    ok(cold.json.data.records.every((p) => p.coldChainRequired === 1) && cold.json.data.records.length > 0, '冷链筛选');

    const disc = await api('GET', '/api/products?discount=true');
    ok(disc.json.data.records.length === 1 && disc.json.data.records[0].discountRate === 0.7 && disc.json.data.records[0].price < disc.json.data.records[0].originalPrice, '临期折扣筛选（蓝莓七折）');

    const priceAsc = await api('GET', '/api/products?sort=price_asc&size=3');
    const prices = priceAsc.json.data.records.map((p) => p.price);
    ok(prices[0] <= prices[1] && prices[1] <= prices[2], '价格升序排序');

    const detail = await api('GET', '/api/products/1');
    ok(detail.json.data.id === 1 && detail.json.data.images.length >= 1 && detail.json.data.relatedProducts.length > 0, '商品详情（含图集与相关推荐）');
    ok(/^\/products\/.+\.(jpg|png|webp)$/.test(detail.json.data.mainImage || ''), '主图为已优化成品图');

    const hot = await api('GET', '/api/products/hot?limit=5');
    ok(hot.json.data.length === 5 && hot.json.data[0].sales >= hot.json.data[4].sales, '热销榜');

    const rec = await api('GET', '/api/products/recommend?limit=4', { token: global.userToken });
    ok(rec.json.data.length === 4 && rec.json.data[0].recommendReason, '个性化推荐（带理由）');

    const sug = await api('GET', '/api/products/search-suggest?keyword=' + encodeURIComponent('番茄'));
    ok(Array.isArray(sug.json.data) && sug.json.data.includes('西红柿'), '搜索建议');

    const freight = await api('GET', '/api/config/freight');
    ok(freight.json.data.freeFreightThreshold === 49, '免运费门槛配置');

    const zones = await api('GET', '/api/delivery-zones');
    ok(zones.json.data.length === 3, '配送区域');
  }

  /* ========== 3. 购物车 ========== */
  section('购物车');
  {
    // 为新用户常驻一个冷链地址（供后续结算使用）
    const addrKeep = await api('POST', '/api/addresses', {
      token: global.newToken,
      body: { receiver: '回归测试', phone: '13812345678', province: '四川省', city: '成都市', district: '高新区', detail: '回归路 1 号', inColdZone: 1 }
    });
    global.newAddrId = addrKeep.json.data;
    ok(addrKeep.json.data > 0, '新用户常驻地址');
    const before = await api('GET', '/api/products/1');
    const stockBefore = before.json.data.stock;
    const add = await api('POST', '/api/cart', { token: global.newToken, body: { productId: 1, quantity: 2 } });
    ok(add.json.code === 200, '加入购物车');
    const cart = await api('GET', '/api/cart', { token: global.newToken });
    ok(cart.json.data.length === 1 && cart.json.data[0].quantity === 2, '购物车列表');
    const upd = await api('PUT', '/api/cart/' + cart.json.data[0].id, { token: global.newToken, body: { quantity: 3, checked: 1 } });
    ok(upd.json.code === 200, '修改数量/勾选');
    const cart2 = await api('GET', '/api/cart', { token: global.newToken });
    ok(cart2.json.data[0].quantity === 3, '数量已更新');
    const del = await api('DELETE', '/api/cart/' + cart.json.data[0].id, { token: global.newToken });
    ok(del.json.code === 200, '删除购物车条目');
    const presaleAdd = await api('POST', '/api/cart', { token: global.newToken, body: { productId: 2, quantity: 1 } });
    ok(presaleAdd.json.code === 500 && presaleAdd.json.message.includes('预售'), '预售中商品禁止加购');
    global.cartItemId = null;
  }

  /* ========== 4. 下单与支付全流程 ========== */
  section('下单 / 支付 / 履约');
  {
    // 直购
    const p1 = await api('GET', '/api/products/1');
    const stockBefore = p1.json.data.stock;
    const create = await api('POST', '/api/orders', {
      token: global.userToken,
      body: { addressId: 1, productId: 1, quantity: 2, remark: '回归测试订单' }
    });
    ok(create.json.code === 200 && create.json.data.orderNo.startsWith('F'), '创建订单（直购）');
    const order = create.json.data;
    ok(order.status === 'CREATED' && order.remainSeconds > 0, '订单待支付带倒计时');
    ok(order.freightAmount === 0 && order.payAmount === order.totalAmount && order.totalAmount > 0, '订单金额正确（满 49 免运费）', JSON.stringify({ t: order.totalAmount, p: order.payAmount }));
    const p1after = await api('GET', '/api/products/1');
    ok(p1after.json.data.stock === stockBefore - 2, '下单预占库存');

    // 促销试算
    const promo = await api('POST', '/api/promotions/calculate', {
      token: global.userToken,
      body: { lines: [{ productId: 1, quantity: 2 }], couponIds: [], usePoints: false }
    });
    ok(promo.json.data.productTotal > 0 && promo.json.data.memberDiscount > 0 && promo.json.data.memberRate === 0.95, '会员折扣试算（银卡 95 折）', JSON.stringify(promo.json.data).slice(0, 160));
    ok(promo.json.data.payable === promo.json.data.productTotal, '试算应付一致');
    ok(promo.json.data.availableCoupons.length >= 0, '可用券列表');

    // 支付
    const pay = await api('POST', '/api/payments/create', { token: global.userToken, body: { orderId: order.id } });
    ok(pay.json.data.payNo.startsWith('P') && pay.json.data.status === 'PENDING', '创建支付单');
    ok(pay.json.data.codeUrl.startsWith('mockpay://'), '模拟支付码');
    const confirm = await api('POST', `/api/payments/${pay.json.data.payNo}/confirm`, { token: global.userToken });
    ok(confirm.json.data.status === 'SUCCESS' && confirm.json.data.transactionId, '确认支付');
    const orderAfter = await api('GET', '/api/orders/' + order.orderNo, { token: global.userToken });
    ok(orderAfter.json.data.status === 'PAID' && orderAfter.json.data.payTime, '订单已支付');
    const payGet = await api('GET', '/api/payments/' + pay.json.data.payNo, { token: global.userToken });
    ok(payGet.json.data.status === 'SUCCESS', '支付单查询');
    const confirmAgain = await api('POST', `/api/payments/${pay.json.data.payNo}/confirm`, { token: global.userToken });
    ok(confirmAgain.json.data.status === 'SUCCESS', '支付确认幂等');

    // 商家发货（含冷链校验）
    const ship = await api('POST', `/api/orders/${order.orderNo}/ship`, { token: global.shopToken });
    ok(ship.json.code === 200, '商家发货');
    const o1 = await api('GET', '/api/orders/' + order.orderNo, { token: global.userToken });
    ok(o1.json.data.status === 'SHIPPED' && o1.json.data.shipTime, '订单已发货');

    // 模拟配送
    const sim1 = await api('POST', `/api/orders/${order.orderNo}/simulate-delivery`, { token: global.userToken });
    ok(sim1.json.code === 200, '模拟配送推进');
    const traces = await api('GET', '/api/orders/' + order.orderNo + '/traces', { token: global.userToken });
    ok(Array.isArray(traces.json.data) && traces.json.data.length >= 3, '物流轨迹');
    const dispatch = await api('GET', '/api/orders/' + order.orderNo + '/dispatch-map', { token: global.userToken });
    ok(dispatch.json.data.merchant && dispatch.json.data.merchant.name, '配送地图数据');

    // 推进到送达
    for (let i = 0; i < 3; i++) {
      const s = await api('POST', `/api/orders/${order.orderNo}/simulate-delivery`, { token: global.userToken });
      if (s.json.code !== 200) break;
    }
    const delivered = await api('GET', '/api/orders/' + order.orderNo, { token: global.userToken });
    ok(['DELIVERED', 'COMPLETED'].includes(delivered.json.data.status), '配送至签收');

    // 确认收货 → 结算
    if (delivered.json.data.status === 'DELIVERED') {
      const recv = await api('POST', `/api/orders/${order.orderNo}/receive`, { token: global.userToken });
      ok(recv.json.code === 200, '确认收货');
    }
    const completed = await api('GET', '/api/orders/' + order.orderNo, { token: global.userToken });
    ok(completed.json.data.status === 'COMPLETED', '订单完成');

    // 取消未支付订单（回补库存）——用户级下单频控为 10s，需等待
    console.log('  … 等待下单频控窗口（10s）');
    await sleep(10500);
    const stockPre = (await api('GET', '/api/products/7')).json.data.stock;
    const create2 = await api('POST', '/api/orders', { token: global.userToken, body: { addressId: 1, productId: 7, quantity: 1 } });
    ok(create2.json.code === 200, '创建第二个订单');
    if (create2.json.data) {
      const cancel = await api('POST', `/api/orders/${create2.json.data.orderNo}/cancel?reason=${encodeURIComponent('不想要了')}`, { token: global.userToken });
      ok(cancel.json.code === 200, '取消待支付订单');
      const stockPost = (await api('GET', '/api/products/7')).json.data.stock;
      ok(stockPost === stockPre, '取消后库存回补');
    }

    // 已支付订单退款全流程
    await sleep(10500);
    const create3 = await api('POST', '/api/orders', { token: global.userToken, body: { addressId: 1, productId: 7, quantity: 2 } });
    ok(create3.json.code === 200, '创建第三个订单');
    if (create3.json.data) {
      const pay3 = await api('POST', '/api/payments/create', { token: global.userToken, body: { orderId: create3.json.data.id } });
      await api('POST', `/api/payments/${pay3.json.data.payNo}/confirm`, { token: global.userToken });
      const refundApply = await api('POST', `/api/orders/${create3.json.data.orderNo}/refund/apply`, {
        token: global.userToken, body: { reason: '商品不新鲜' }
      });
      ok(refundApply.json.code === 200, '申请全额退款');
      const audit = await api('POST', `/api/merchant/orders/${create3.json.data.orderNo}/refund/audit`, {
        token: global.shopToken, body: { approve: true, remark: '同意退款' }
      });
      ok(audit.json.code === 200, '商家审核同意退款');
      const refunded = await api('GET', '/api/orders/' + create3.json.data.orderNo, { token: global.userToken });
      ok(refunded.json.data.status === 'CANCELLED' && refunded.json.data.refundStatus === 'REFUNDED', '退款后订单取消');
      const pay3After = await api('GET', '/api/payments/' + pay3.json.data.payNo, { token: global.userToken });
      ok(pay3After.json.data.status === 'REFUNDED', '支付单已退款');
    }

    // 购物车结算下单（新用户 + 常驻地址）
    await api('POST', '/api/cart', { token: global.newToken, body: { productId: 7, quantity: 1 } });
    const cartOrder = await api('POST', '/api/orders', { token: global.newToken, body: { addressId: global.newAddrId } });
    ok(cartOrder.json.code === 200 && cartOrder.json.data && cartOrder.json.data.items.length === 1, '购物车结算下单', JSON.stringify(cartOrder.json).slice(0, 120));
    const cartAfter = await api('GET', '/api/cart', { token: global.newToken });
    ok(cartAfter.json.data.length === 0, '下单后购物车清空');

    // 我的订单分页
    const myOrders = await api('GET', '/api/orders?page=1&size=5', { token: global.userToken });
    ok(myOrders.json.data.total >= 5 && myOrders.json.data.records.length === 5, '我的订单分页');
  }

  /* ========== 5. 秒杀 / 预售 ========== */
  section('秒杀 / 预售');
  {
    console.log('  … 等待下单频控窗口（10s）');
    await sleep(10500);
    const sks = await api('GET', '/api/seckills');
    const ongoing = sks.json.data.find((s) => s.activityStatus === 'ONGOING');
    ok(!!ongoing, '秒杀列表含进行中场次', JSON.stringify(sks.json.data.map((s) => s.activityStatus)));
    ok(sks.json.data.some((s) => s.activityStatus === 'UPCOMING') && sks.json.data.some((s) => s.activityStatus === 'ENDED'), '秒杀含即将开始/已结束场次');
    ok(ongoing.progressPercent >= 0 && ongoing.myKilledCount === 0, '秒杀进度与我的参与数');

    const kill = await api('POST', `/api/seckills/${ongoing.id}/kill?addressId=1`, { token: global.userToken });
    ok(kill.json.code === 200 && kill.json.data.orderType === 'SECKILL', '秒杀抢购');
    ok(kill.json.data.items[0].price === ongoing.seckillPrice, '秒杀价成交');
    const kill2 = await api('POST', `/api/seckills/${ongoing.id}/kill?addressId=1`, { token: global.userToken });
    ok(kill2.json.code === 500 && kill2.json.message.includes('限购'), '秒杀限购拦截');

    console.log('  … 等待下单频控窗口（10s）');
    await sleep(10500);
    const pss = await api('GET', '/api/presales');
    const psOngoing = pss.json.data.find((s) => s.activityStatus === 'ONGOING');
    ok(!!psOngoing, '预售列表含进行中场次');
    const reserve = await api('POST', `/api/presales/${psOngoing.id}/reserve?addressId=1`, { token: global.userToken });
    ok(reserve.json.code === 200 && reserve.json.data.orderType === 'PRESALE', '预售预约');
    ok(reserve.json.data.expectedDeliveryTime, '预售单带预计发货时间');
    const reserve2 = await api('POST', `/api/presales/${psOngoing.id}/reserve`, { token: global.newToken });
    ok(reserve2.json.code === 200, '另一账号可预约（限购维度正确）', JSON.stringify(reserve2.json).slice(0, 120));
  }

  /* ========== 6. 优惠券 / 会员 / 通知 ========== */
  section('优惠券 / 会员 / 通知');
  {
    const claimable = await api('GET', '/api/coupons/claimable', { token: global.newToken });
    ok(claimable.json.data.length === 7, '可领券列表（7 张模板，含 2 张会员专属）');
    const claim = await api('POST', '/api/coupons/claim', { token: global.newToken, body: { templateId: 1 } });
    ok(claim.json.code === 200, '领券');
    const claim2 = await api('POST', '/api/coupons/claim', { token: global.newToken, body: { templateId: 1 } });
    ok(claim2.json.code === 500 && claim2.json.message.includes('限领'), '每人限领拦截');
    const mine = await api('GET', '/api/coupons/my', { token: global.newToken });
    ok(mine.json.data.some((c) => c.templateId === 1 && c.status === 'UNUSED'), '我的券包');

    const member = await api('GET', '/api/member/info', { token: global.userToken });
    ok(member.json.data.levelName === '银卡会员' && member.json.data.discountRate === 0.95, '会员等级信息');
    ok(member.json.data.nextLevelName === '金卡会员' && member.json.data.gapToNext > 0, '下一等级差距');

    const unread = await api('GET', '/api/notifications/unread-count', { token: global.userToken });
    ok(unread.json.data >= 1, '未读通知数');
    const notes = await api('GET', '/api/notifications', { token: global.userToken });
    ok(notes.json.data.length > 0 && notes.json.data[0].title, '通知列表');
    const readAll = await api('PUT', '/api/notifications/read-all', { token: global.userToken });
    ok(readAll.json.data >= 1, '全部已读');
    const unread2 = await api('GET', '/api/notifications/unread-count', { token: global.userToken });
    ok(unread2.json.data === 0, '已读后未读数为 0');

    const beh = await api('POST', '/api/behaviors', { token: global.userToken, body: { productId: 5, type: 'VIEW', source: 'list' } });
    ok(beh.json.code === 200, '行为埋点上报');
  }

  /* ========== 7. 地址 / 评价 / 发票 ========== */
  section('地址 / 评价 / 发票');
  {
    const addrList = await api('GET', '/api/addresses', { token: global.newToken });
    ok(addrList.json.data[0].isDefault === 1, '默认地址置顶');
    // 第二个地址：修改 / 设默认 / 删除
    const addrAdd = await api('POST', '/api/addresses', {
      token: global.newToken,
      body: { receiver: '回归测试2', phone: '13812345678', province: '四川省', city: '成都市', district: '武侯区', detail: '测试路 9 号' }
    });
    ok(addrAdd.json.data > 0, '新增第二个地址');
    const addrUpd = await api('PUT', '/api/addresses/' + addrAdd.json.data, { token: global.newToken, body: { detail: '测试路 10 号' } });
    ok(addrUpd.json.code === 200, '修改地址');
    const addrDef = await api('PUT', '/api/addresses/' + addrAdd.json.data + '/default', { token: global.newToken });
    ok(addrDef.json.code === 200, '设置默认地址');
    const addrDel = await api('DELETE', '/api/addresses/' + addrAdd.json.data, { token: global.newToken });
    ok(addrDel.json.code === 200, '删除地址');

    // 评价：找一条已完成订单的明细
    const orders = await api('GET', '/api/orders?status=COMPLETED&size=5', { token: global.userToken });
    const doneOrder = orders.json.data.records.find((o) => o.items.length > 0);
    const item = doneOrder.items[0];
    const dup = await api('GET', '/api/reviews/order-item/' + item.id);
    ok(dup.json.code === 200, '查询订单明细是否已评价');
    if (!dup.json.data) {
      const rev = await api('POST', '/api/reviews', {
        token: global.userToken,
        body: { orderItemId: item.id, rating: 5, content: '回归测试评价：新鲜快捷', anonymous: 0 }
      });
      ok(rev.json.code === 200, '发表评价');
    }
    const pReviews = await api('GET', '/api/reviews/product/' + item.productId);
    ok(pReviews.json.data.summary.totalCount >= 1 && pReviews.json.data.summary.avgRating > 0, '商品评价汇总');
    ok(pReviews.json.data.records[0].userNickname.includes('*'), '评价昵称脱敏');

    // 发票：找一条已支付且未开票订单
    const paidOrders = await api('GET', '/api/orders?status=PAID&size=10', { token: global.userToken });
    let invoiceOrder = paidOrders.json.data.records.find((o) => o.orderNo !== 'FDEMO0004RFAP');
    if (invoiceOrder) {
      const inv = await api('POST', '/api/invoices', {
        token: global.userToken,
        body: { orderNo: invoiceOrder.orderNo, type: 'COMPANY', title: '回归测试科技有限公司', taxNo: '91510100MA6TEST01', email: 'test@fresh.local' }
      });
      ok(inv.json.code === 200 && inv.json.data.status === 'APPLIED', '申请开票');
      const myInv = await api('GET', '/api/invoices/my', { token: global.userToken });
      ok(myInv.json.data.length >= 1, '我的发票列表');
      const byOrder = await api('GET', '/api/invoices/order/' + invoiceOrder.orderNo, { token: global.userToken });
      ok(byOrder.json.data && byOrder.json.data.invoiceNo === null, '按订单查发票（待开票）');
    }
  }

  /* ========== 8. 商家中心 ========== */
  section('商家中心');
  {
    const overview = await api('GET', '/api/merchant/overview', { token: global.shopToken });
    ok(overview.json.data.totalProducts === 14 && overview.json.data.onSaleProducts === 14, '经营概览');
    ok(overview.json.data.todayOrderCount >= 0, '今日订单统计');

    const shopStatus = await api('GET', '/api/merchant/shop/status', { token: global.shopToken });
    ok(shopStatus.json.data.auditStatus === 'APPROVED', '店铺审核状态');

    // 商品 CRUD
    const create = await api('POST', '/api/merchant/products', {
      token: global.shopToken,
      body: { name: '回归测试商品 · 云南甜柿', categoryId: 11, price: 29.9, originalPrice: 39.9, stock: 50, unit: '箱', originPlace: '云南保山', shelfLifeDays: 10, freshnessLevel: 'FRESH', coldChainRequired: 0, subtitle: '测试用', description: 'E2E 测试商品' }
    });
    ok(create.json.code === 200 && create.json.data.status === 0, '新建商品（默认下架草稿）');
    const pid = create.json.data.id;
    const on = await api('PUT', `/api/merchant/products/${pid}/status?status=1`, { token: global.shopToken });
    ok(on.json.code === 200, '上架商品');
    const mlist = await api('GET', '/api/merchant/products?keyword=甜柿', { token: global.shopToken });
    ok(mlist.json.data.records.length === 1 && mlist.json.data.records[0].status === 1, '商家商品列表（含新商品）');
    const pub = await api('GET', '/api/products?keyword=' + encodeURIComponent('甜柿'));
    ok(pub.json.data.records.length === 1, '前台可见上架商品');
    const upd = await api('PUT', '/api/merchant/products/' + pid, { token: global.shopToken, body: { stock: 80, price: 27.9 } });
    ok(upd.json.code === 200 && upd.json.data.stock === 80, '编辑商品（库存变更记流水）');
    const logs = await api('GET', '/api/merchant/stock-logs?productId=' + pid, { token: global.shopToken });
    ok(logs.json.data.records.some((l) => l.bizType === 'MANUAL' && l.changeQty === 30), '库存流水记录');

    // 动态定价
    const pricing = await api('GET', '/api/merchant/pricing/suggestions', { token: global.shopToken });
    ok(pricing.json.data.length >= 14 && pricing.json.data[0].suggestRate >= 0.5, '定价建议列表', `count=${pricing.json.data.length}`);
    ok(pricing.json.data.some((p) => p.urgency === 'HIGH'), '存在高紧急度定价建议');
    const applyP = await api('POST', `/api/merchant/pricing/apply?productId=${pid}&rate=0.8`, { token: global.shopToken });
    ok(applyP.json.code === 200, '采纳定价建议');
    const mprod = await api('GET', '/api/merchant/products?keyword=甜柿', { token: global.shopToken });
    ok(mprod.json.data.records[0].dynamicRate === 0.8, '动态折扣生效');
    const revert = await api('POST', `/api/merchant/pricing/revert?productId=${pid}`, { token: global.shopToken });
    ok(revert.json.code === 200, '撤销动态折扣');

    // 活动推荐与活动管理
    const actRec = await api('GET', '/api/merchant/activity-recommendations', { token: global.shopToken });
    ok(actRec.json.data.config && Array.isArray(actRec.json.data.seckill) && Array.isArray(actRec.json.data.presale), '智能活动推荐');
    ok(actRec.json.data.seckill.length + actRec.json.data.presale.length > 0, '推荐非空');
    ok(actRec.json.data.seckill[0].reasons.length > 0 && actRec.json.data.seckill[0].inputs, '推荐可解释（reasons/inputs）');
    const now = new Date();
    const start = new Date(now.getTime() - 60000).toISOString().slice(0, 19);
    const end = new Date(now.getTime() + 3600000).toISOString().slice(0, 19);
    const actCreate = await api('POST', '/api/merchant/activities', {
      token: global.shopToken,
      body: { type: 'SECKILL', productId: pid, title: '回归测试秒杀', price: 19.9, stock: 10, limitPerUser: 1, startTime: start, endTime: end }
    });
    ok(actCreate.json.code === 200 && actCreate.json.data.type === 'SECKILL', '创建秒杀活动');
    const actId = actCreate.json.data.id;
    const actList = await api('GET', '/api/merchant/activities', { token: global.shopToken });
    ok(actList.json.data.some((a) => a.id === actId), '活动列表');
    const actUpd = await api('PUT', '/api/merchant/activities/' + actId, {
      token: global.shopToken, body: { type: 'SECKILL', productId: pid, title: '回归测试秒杀·改', price: 18.9, stock: 12, limitPerUser: 2, startTime: start, endTime: end }
    });
    ok(actUpd.json.code === 200, '编辑活动');
    const actDel = await api('DELETE', `/api/merchant/activities/${actId}?type=SECKILL`, { token: global.shopToken });
    ok(actDel.json.code === 200, '停用活动');

    // 评价管理
    const mReviews = await api('GET', '/api/merchant/reviews?page=1&size=5', { token: global.shopToken });
    ok(mReviews.json.data.records.length > 0, '商家评价列表');
    const unreplied = mReviews.json.data.records.find((r) => !r.reply);
    if (unreplied) {
      const reply = await api('POST', '/api/merchant/reviews/' + unreplied.id + '/reply', { token: global.shopToken, body: { content: '感谢支持，我们会继续把控品质！' } });
      ok(reply.json.code === 200, '回复评价');
    }

    // 供应商 / 采购
    const supAdd = await api('POST', '/api/merchant/suppliers', { token: global.shopToken, body: { name: '回归测试供应商', contact: '测试', phone: '13700000001', remark: 'E2E' } });
    ok(supAdd.json.data.id > 0, '新增供应商');
    const supUpd = await api('PUT', '/api/merchant/suppliers/' + supAdd.json.data.id, { token: global.shopToken, body: { name: '回归测试供应商·改' } });
    ok(supUpd.json.code === 200, '修改供应商');
    const supDel = await api('DELETE', '/api/merchant/suppliers/' + supAdd.json.data.id, { token: global.shopToken });
    ok(supDel.json.code === 200, '删除供应商');

    const stockPre = (await api('GET', '/api/products/7')).json.data.stock;
    const purCreate = await api('POST', '/api/merchant/purchases', {
      token: global.shopToken, body: { productId: 7, quantity: 50, supplierId: 1, unitPrice: 0.8, remark: '回归补货' }
    });
    ok(purCreate.json.code === 200 && purCreate.json.data.status === 'PENDING', '创建采购单');
    const purReceive = await api('POST', '/api/merchant/purchases/' + purCreate.json.data.id + '/receive', { token: global.shopToken });
    ok(purReceive.json.code === 200 && purReceive.json.data.status === 'STOCKED', '采购入库');
    const stockPost = (await api('GET', '/api/products/7')).json.data.stock;
    ok(stockPost === stockPre + 50, '入库后库存增加');
    const purAgain = await api('POST', '/api/merchant/purchases/' + purCreate.json.data.id + '/receive', { token: global.shopToken });
    ok(purAgain.json.code === 500, '重复入库被拦截');

    // 损耗登记 + 库存健康度
    const loss = await api('POST', '/api/merchant/stock-logs/loss', { token: global.shopToken, body: { productId: 12, quantity: 2, lossType: 'DAMAGE', reason: '回归测试损耗' } });
    ok(loss.json.code === 200, '登记损耗');
    const health = await api('GET', '/api/merchant/stock-logs/health', { token: global.shopToken });
    ok(health.json.data.lossQty >= 5 && health.json.data.conclusion, '库存健康度');

    // 资金
    const funds = await api('GET', '/api/merchant/funds', { token: global.shopToken });
    ok(funds.json.data.balance > 0 && funds.json.data.commissionRate === 0.05, '资金账户');
    const settles = await api('GET', '/api/merchant/funds/settlements?limit=5', { token: global.shopToken });
    ok(settles.json.data.length > 0 && settles.json.data[0].type === 'SETTLE', '结算流水');
    const wd = await api('POST', '/api/merchant/funds/withdraw', { token: global.shopToken, body: { amount: 100, remark: '回归测试提现' } });
    ok(wd.json.code === 200 && wd.json.data.status === 'APPLIED', '申请提现（冻结余额）');
    const funds2 = await api('GET', '/api/merchant/funds', { token: global.shopToken });
    ok(funds2.json.data.frozenBalance >= 600, '提现金额已冻结');
    const wdList = await api('GET', '/api/merchant/funds/withdrawals', { token: global.shopToken });
    ok(wdList.json.data.some((w) => w.id === wd.json.data.id), '提现记录');

    // SLA / 告警 / 冷链 / 库存预警
    const sla = await api('GET', '/api/merchant/fulfillment/sla', { token: global.shopToken });
    ok(sla.json.data.windowDays === 30 && sla.json.data.totalOrders > 0, '履约 SLA');
    const alerts = await api('GET', '/api/merchant/sla-alerts', { token: global.shopToken });
    ok(alerts.json.data.length >= 1, 'SLA 告警列表');
    const pending = await api('GET', '/api/merchant/sla-alerts/pending-count', { token: global.shopToken });
    ok(pending.json.data >= 1, '待处理告警数');
    const handle = await api('PUT', '/api/merchant/sla-alerts/' + alerts.json.data[0].id + '/handle', { token: global.shopToken });
    ok(handle.json.code === 200, '处理告警');

    const zones = await api('GET', '/api/cold-chain/zones', { token: global.shopToken });
    ok(zones.json.data.length === 4, '温区选项');
    const temps = await api('GET', '/api/cold-chain/temperature?productId=3', { token: global.shopToken });
    ok(temps.json.data.length > 0 && temps.json.data[0].status === 'OK', '温度记录');
    const breach = await api('POST', '/api/cold-chain/simulate-breach?productId=3', { token: global.shopToken });
    ok(breach.json.code === 200, '注入超温记录');
    const shipBreach = await api('POST', '/api/orders/FDEMO0004RFAP/ship', { token: global.shopToken });
    // FDEMO0004RFAP 无冷链商品，应正常发货；这里主要验证非冷链不被拦截
    ok(shipBreach.json.code === 200, '非冷链订单发货不受超温影响');

    const sa = await api('GET', '/api/stock-alerts?page=1&size=5', { token: global.shopToken });
    ok(sa.json.data.records.length > 0 && sa.json.data.records[0].alertTypeText, '库存预警列表');
    const advice = await api('GET', '/api/stock-alerts/restock-advice?productId=10', { token: global.shopToken });
    ok(advice.json.data.abcLevel && advice.json.data.rop > 0 && advice.json.data.decision, '补货建议（ABC/ROP）');

    // 图表
    const trend = await api('GET', '/api/merchant/sales-trend?days=7', { token: global.shopToken });
    ok(trend.json.data.dates.length === 7 && trend.json.data.salesAmounts.length === 7, '销售趋势');
    const forecast = await api('GET', '/api/merchant/sales-forecast?days=7', { token: global.shopToken });
    ok(forecast.json.data.forecastValues.length === 7 && forecast.json.data.metrics.mape >= 0, '销量预测（含误差指标）');
    ok(forecast.json.data.replenishment.length > 0, '补货建议表');

    // 图片巡检 / 通知 / 配送设置
    const imgAudit = await api('GET', '/api/merchant/images/audit', { token: global.shopToken });
    ok(imgAudit.json.data.total >= 14 && imgAudit.json.data.passRate > 0 && imgAudit.json.data.failed >= 1, '商品图巡检（真实识别尺寸/比例问题）', JSON.stringify({ total: imgAudit.json.data.total, passed: imgAudit.json.data.passed, failed: imgAudit.json.data.failed }));
    const mNotes = await api('GET', '/api/merchant/notifications', { token: global.shopToken });
    ok(mNotes.json.data.length > 0, '商家站内信');
    const mUnread = await api('GET', '/api/merchant/notifications/unread-count', { token: global.shopToken });
    ok(mUnread.json.data >= 0, '商家未读数');
    const ds = await api('PUT', '/api/merchant/delivery-settings', { token: global.shopToken, body: { halfHourEnabled: true, businessStart: '08:00', businessEnd: '22:00' } });
    ok(ds.json.code === 200, '配送设置');

    // 商家订单
    const mOrders = await api('GET', '/api/merchant/orders?page=1&size=5', { token: global.shopToken });
    ok(mOrders.json.data.total > 0, '商家订单分页');
    const paidOrder = mOrders.json.data.records.find((o) => o.status === 'PAID' && !o.shipTime);
    if (paidOrder) {
      const pick = await api('POST', `/api/orders/${paidOrder.orderNo}/picking`, { token: global.shopToken });
      ok(pick.json.code === 200, '开始拣货');
      const pickDone = await api('POST', `/api/orders/${paidOrder.orderNo}/picking-done`, { token: global.shopToken });
      ok(pickDone.json.code === 200, '拣货完成');
      const traces = await api('GET', `/api/orders/${paidOrder.orderNo}/traces`, { token: global.userToken });
      ok(traces.json.data.some((t) => t.node === '已打包'), '拣货轨迹');
    }

    // 删除测试商品
    const del = await api('DELETE', '/api/merchant/products/' + pid, { token: global.shopToken });
    ok(del.json.code === 200, '删除测试商品');
  }

  /* ========== 9. 平台管理端 ========== */
  section('平台管理端');
  {
    const overview = await api('GET', '/api/admin/overview', { token: global.adminToken });
    ok(overview.json.data.totalUsers >= 10 && overview.json.data.pendingMerchants >= 1, '平台总览');

    const users = await api('GET', '/api/admin/users?page=1&size=10', { token: global.adminToken });
    ok(users.json.data.total >= 10 && users.json.data.records[0].roleText, '用户分页');
    const u01 = users.json.data.records.find((u) => u.username === 'user01');
    const disable = await api('PUT', `/api/admin/users/${u01.id}/status?status=0`, { token: global.adminToken });
    ok(disable.json.code === 200, '禁用用户');
    const loginDisabled = await api('POST', '/api/auth/login', { body: { username: 'user01', password: '123456' } });
    ok(loginDisabled.json.code === 500 && loginDisabled.json.message.includes('禁用'), '禁用后无法登录');
    const enable = await api('PUT', `/api/admin/users/${u01.id}/status?status=1`, { token: global.adminToken });
    ok(enable.json.code === 200, '启用用户');
    const selfDisable = await api('PUT', `/api/admin/users/${global.userId}/status?status=0`, { token: global.adminToken });
    ok(selfDisable.json.code === 200, '操作其他用户'); // user 是普通用户，允许禁用
    await api('PUT', `/api/admin/users/${global.userId}/status?status=1`, { token: global.adminToken });
    const adminSelf = await api('PUT', `/api/admin/users/1/status?status=0`, { token: global.adminToken });
    ok(adminSelf.json.code === 500, '不能禁用管理员/自己');

    const merchants = await api('GET', '/api/admin/merchants?auditStatus=PENDING', { token: global.adminToken });
    ok(merchants.json.data.records.length >= 1, '待审核商家');
    const audit = await api('PUT', `/api/admin/merchants/${merchants.json.data.records[0].id}/audit?action=approve&remark=${encodeURIComponent('资质齐全')}`, { token: global.adminToken });
    ok(audit.json.code === 200, '审核通过商家');

    const wds = await api('GET', '/api/admin/withdrawals?status=APPLIED', { token: global.adminToken });
    ok(wds.json.data.length >= 1, '待审核提现');
    const wdAudit = await api('POST', `/api/admin/withdrawals/${wds.json.data[0].id}/audit`, { token: global.adminToken, body: { approve: true, remark: '已打款' } });
    ok(wdAudit.json.code === 200, '提现审核打款');
    const funds = await api('GET', '/api/merchant/funds', { token: global.shopToken });
    ok(funds.json.data.totalWithdrawn >= 100, '打款后累计提现增加');

    const invs = await api('GET', '/api/admin/invoices?status=APPLIED', { token: global.adminToken });
    ok(invs.json.data.length >= 1, '待开票列表');
    const issue = await api('POST', `/api/admin/invoices/${invs.json.data[0].id}/issue`, { token: global.adminToken });
    ok(issue.json.code === 200 && issue.json.data.invoiceNo, '开具发票');
    const cancelInv = await api('POST', `/api/admin/invoices/${invs.json.data[0].id}/cancel`, { token: global.adminToken, body: { reason: '回归测试红冲' } });
    ok(cancelInv.json.code === 200, '红冲发票');

    const analytics = await api('GET', '/api/admin/stats/analytics', { token: global.adminToken });
    ok(analytics.json.data.productRank.length > 0 && analytics.json.data.dailyTrend.length === 7, '运营数据分析');
    ok(analytics.json.data.categorySales.length > 0 && analytics.json.data.merchantRank.length > 0, '分类/商家排行');
    ok(analytics.json.data.userRank.length > 0 && analytics.json.data.reviewStat.length > 0, '用户/评价统计');

    const adminAlerts = await api('GET', '/api/admin/sla-alerts', { token: global.adminToken });
    ok(adminAlerts.json.data.length >= 1, '平台 SLA 告警');
    const scan1 = await api('POST', '/api/admin/sla-alerts/scan', { token: global.adminToken });
    ok(scan1.json.data >= 0, 'SLA 扫描任务');
    const scan2 = await api('POST', '/api/admin/refund-audit/scan', { token: global.adminToken });
    ok(scan2.json.data && typeof scan2.json.data.reminded === 'number', '退款审核扫描');
    const scan3 = await api('POST', '/api/admin/auto-receive/scan', { token: global.adminToken });
    ok(scan3.json.data >= 0, '自动收货扫描');
    const scan4 = await api('POST', '/api/admin/points/expire-scan', { token: global.adminToken });
    ok(scan4.json.data >= 0, '积分过期扫描');
    const scan5 = await api('POST', '/api/admin/member-level/review', { token: global.adminToken });
    ok(scan5.json.data >= 0, '会员等级评审');
    const adminSla = await api('GET', '/api/admin/fulfillment/sla', { token: global.adminToken });
    ok(adminSla.json.data.totalOrders > 0, '平台履约 SLA');
    const adminImg = await api('GET', '/api/admin/images/audit', { token: global.adminToken });
    ok(adminImg.json.data.total > 0, '平台图片巡检');
  }

  /* ========== 10. 上传 / 内部告警 / 越权 ========== */
  section('上传 / 内部告警 / 越权');
  {
    // 上传用真实商品图：Mock 会校验短边 ≥600px，1×1 占位图会被硬拒
    const sample = fs.readFileSync(path.join(__dirname, '..', 'web-preview', 'products', 'apple.jpg'));
    const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64');
    const form = new FormData();
    form.append('file', new Blob([sample], { type: 'image/jpeg' }), 'test.jpg');
    const up = await fetch(BASE + '/api/upload/image', { method: 'POST', headers: { Authorization: `Bearer ${global.shopToken}` }, body: form });
    const upJson = await up.json();
    ok(up.status === 200 && upJson.code === 200 && upJson.data.startsWith('/products/p_'), '商家上传图片');
    const imgGet = await fetch(BASE + upJson.data);
    const imgCt = imgGet.headers.get('content-type') || '';
    ok(imgGet.status === 200 && /^image\//.test(imgCt), '上传图片可访问');

    const badUp = await fetch(BASE + '/api/upload/image', {
      method: 'POST',
      headers: { Authorization: `Bearer ${global.shopToken}`, 'Content-Type': 'multipart/form-data; boundary=x' },
      body: '--x\r\nContent-Disposition: form-data; name="file"; filename="a.txt"\r\nContent-Type: text/plain\r\n\r\nnot an image\r\n--x--\r\n'
    });
    const badJson = await badUp.json();
    ok(badJson.code === 500 && badJson.message.includes('JPG'), '非图片格式被拒绝', badJson.message || '');
    const roleUp = await fetch(BASE + '/api/upload/image', {
      method: 'POST',
      headers: { Authorization: `Bearer ${global.userToken}`, 'Content-Type': 'multipart/form-data; boundary=x' },
      body: '--x\r\nContent-Disposition: form-data; name="file"; filename="a.png"\r\nContent-Type: image/png\r\n\r\n' + png.toString('latin1') + '\r\n--x--\r\n'
    });
    const roleJson = await roleUp.json();
    ok(roleJson.code === 500, '消费者无权上传图片');

    // 内部告警通道默认禁用：只有显式注入 ALERT_INTERNAL_TOKEN（≥16 位）才开放
    const alertToken = process.env.ALERT_INTERNAL_TOKEN || '';
    const alert = await api('POST', '/api/internal/alerts/dispatch', {
      headers: { 'X-Alert-Token': alertToken || 'fresh-demo-alert-token' },
      body: { eventKey: 'e2e-test', title: '回归测试告警', content: '这是一条端到端测试告警', channels: ['inbox'] }
    });
    if (alertToken) {
      ok(alert.json.code === 200 && alert.json.data.dispatched >= 1, '内部告警分发（带令牌）');
    } else {
      ok(alert.status === 401, '未配置令牌时内部告警通道禁用');
    }
    const alertBad = await api('POST', '/api/internal/alerts/dispatch', {
      headers: { 'X-Alert-Token': 'wrong-token' },
      body: { title: 'x', content: 'y' }
    });
    ok(alertBad.status === 401, '无效告警令牌被拒绝');

    // 越权
    const userToMerchant = await api('GET', '/api/merchant/overview', { token: global.userToken });
    ok(userToMerchant.json.code === 500, '消费者访问商家接口被拒');
    const userToAdmin = await api('GET', '/api/admin/overview', { token: global.userToken });
    ok(userToAdmin.json.code === 500, '消费者访问平台接口被拒');
    const merchantToAdmin = await api('GET', '/api/admin/users', { token: global.shopToken });
    ok(merchantToAdmin.json.code === 500, '商家访问平台接口被拒');
  }

  /* ========== 汇总 ========== */
  console.log(`\n==========================================`);
  console.log(`  回归结果: ${PASS} 通过 / ${FAIL} 失败`);
  if (failures.length) {
    console.log('  失败项:');
    for (const f of failures) console.log(`    - ${f}`);
  }
  console.log(`==========================================`);
  process.exit(FAIL > 0 ? 1 : 0);
})().catch((e) => {
  console.error('回归脚本异常:', e);
  process.exit(1);
});
