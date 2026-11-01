'use strict';
/**
 * 两级效期预警回归测试（镜像端）
 *
 * 覆盖本轮修复：此前只有一档「7 天内临期」，"今天到期"和"还有 6 天到期"在列表里
 * 看起来一样急。现在到期当天升级第二档（EXPIRING_URGENT）并同时推给店长与平台。
 * 顺带补上「立即巡检」手动触发口，避免为看一条预警等 5 分钟定时窗口。
 *
 * 用法：node tests/expiry_two_tier_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'expiry-tier-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'expiry-tier-secret-0123456789';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3162));
process.env.STOCK_ALERT_URGENT_HOURS = '24';
process.env.STOCK_ALERT_EXPIRING_DAYS = '7';

const B = `http://127.0.0.1:${process.env.PORT}`;
let pass = 0;
let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}
const dayStr = (offset) => {
  const d = new Date(Date.now() + offset * 86400e3);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

(async () => {
  require(path.resolve(__dirname, '..', 'web-preview', 'server.js'));
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await new Promise((r) => setTimeout(r, 600));
  }
  const db = require(path.resolve(__dirname, '..', 'web-preview', 'lib', 'store'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const get = async (p, t) => (await (await fetch(B + p, { headers: t ? { Authorization: 'Bearer ' + t } : {} })).json());
  const adminTok = (await post('/api/auth/login', { username: 'admin', password: '123456' })).data.token;
  const shopTok = (await post('/api/auth/login', { username: 'shop', password: '123456' })).data.token;

  const today = db.state.products.find((x) => x.status === 1 && x.merchantId === 1);
  const later = db.state.products.find((x) => x.status === 1 && x.merchantId === 1 && x.id !== today.id);
  today.expiryDate = dayStr(0);        // 到期当天 → 应两档都出
  later.expiryDate = dayStr(6);        // 还有 6 天 → 只出一级
  db.state.stockAlerts = db.state.stockAlerts.filter((a) => a.productId !== today.id && a.productId !== later.id);
  db.state.notifications = db.state.notifications.filter(
    (n) => !/^STOCK_URGENT(_ADMIN)?:/.test(String(n.bizNo || '')));

  const r1 = await post('/api/admin/stock-scan/run', {}, adminTok);
  check('1 手动巡检端点可用并返回三档计数',
    r1.code === 200 && r1.data && Object.prototype.hasOwnProperty.call(r1.data, 'urgentCreated'),
    JSON.stringify(r1.data));
  const urgent = db.state.stockAlerts.filter((a) => a.productId === today.id && a.alertType === 'EXPIRING_URGENT');
  const firstTier = db.state.stockAlerts.filter((a) => a.productId === today.id && a.alertType === 'EXPIRING');
  check('2 到期当天生成第二档（紧急临期）', urgent.length === 1,
    urgent.length ? `备注=${urgent[0].remark}` : '无紧急档');
  check('3 一级档同时存在（递进而非替换）', firstTier.length === 1, `一级档=${firstTier.length} 条`);
  const laterUrgent = db.state.stockAlerts.filter((a) => a.productId === later.id && a.alertType === 'EXPIRING_URGENT');
  const laterFirst = db.state.stockAlerts.filter((a) => a.productId === later.id && a.alertType === 'EXPIRING');
  check('4 还有 6 天的商品只出一级、不升级',
    laterUrgent.length === 0 && laterFirst.length >= 1, `一级=${laterFirst.length} 紧急=${laterUrgent.length}`);

  const shopN = ((await get('/api/notifications?page=1&size=80', shopTok)).data);
  check('5 店长收到「最后提醒」站内信',
    (shopN.records || shopN || []).some((n) => n.bizNo === `STOCK_URGENT:${today.id}`));
  const adminN = ((await get('/api/notifications?page=1&size=80', adminTok)).data);
  check('6 平台管理员同步收到到期提醒',
    (adminN.records || adminN || []).some((n) => n.bizNo === `STOCK_URGENT_ADMIN:${today.id}`));

  const r2 = await post('/api/admin/stock-scan/run', {}, adminTok);
  check('7 重复巡检不重复建同档预警（同档同类一条待处理）',
    db.state.stockAlerts.filter((a) => a.productId === today.id && a.alertType === 'EXPIRING_URGENT').length === 1
      && r2.data.urgentCreated === 0, `本轮新建紧急档=${r2.data.urgentCreated}`);

  const list = await get('/api/stock-alerts?status=PENDING&page=1&size=50', shopTok);
  const rows = (list.data && (list.data.records || list.data)) || [];
  const shown = rows.find((a) => a.productId === today.id && a.alertType === 'EXPIRING_URGENT');
  check('8 预警列表透出紧急档且文案正确',
    !!shown && shown.alertTypeText === '紧急临期' && /不足 \d+ 小时/.test(shown.remark || ''),
    shown ? `text=${shown.alertTypeText} remark=${shown.remark}` : `列表 ${rows.length} 条里没有紧急档`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
    // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
    // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('测试异常：', e.message); process.exit(1); });
