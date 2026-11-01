'use strict';
/**
 * 资产类变更必须留痕并告知（P3-1 积分到期 / P3-2 等级降级）
 *
 * 镜像两处都只默默改数字：积分到期只扣余额不写流水也不通知，等级重算只换 memberLevelId。
 * Java 侧（PointsExpireTask#expireOne / MemberLevelReviewTask）都补了流水或站内信——
 * 同一失效模式（改了用户资产/权益却不留痕）镜像漏了两处。
 *
 * 用法：node tests/points_expire_level_notice_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'pt-expire-'));
process.env.STATE_DIR = DIR;
process.env.PERSIST = '0';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'pt-expire-secret-0123456789abcd';
process.env.PORT = String(Number(process.env.CHECK_PORT || 3259));
for (const k of Object.keys(process.env)) if (k.startsWith('ALIPAY_')) delete process.env[k];

const B = `http://127.0.0.1:${process.env.PORT}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

(async () => {
  const SVR_ENTRY = process.env.SERVER_ENTRY || path.resolve(__dirname, '..', 'web-preview', 'server.js');
  require(SVR_ENTRY);
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(600);
  }
  const db = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'store'));
  const U = require(path.join(path.dirname(SVR_ENTRY), 'lib', 'util'));
  const post = async (p, b, t) => (await (await fetch(B + p, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json' }, t ? { Authorization: 'Bearer ' + t } : {}),
    body: JSON.stringify(b === undefined ? {} : b)
  })).json());
  const at = (await post('/api/auth/login', { username: 'admin', password: '123456' })).data.token;

  // ── P3-1 积分到期核销：必须留 EXPIRE 流水 + 站内信，且重扫不重复 ──
  const buyer = db.state.users.find((x) => x.role === 'USER');
  buyer.points = 80;
  const earnRow = {
    id: db.nextId('pointsLogs'), userId: buyer.id, type: 'EARN', points: 50,
    bizNo: 'DEMO_EXPIRE_SRC', remark: '夹具：已过期的赠送积分',
    expireAt: U.fmt(Date.now() - 3600e3), expired: 0, createdAt: U.fmt(Date.now() - 400 * 86400e3)
  };
  db.state.pointsLogs.push(earnRow);
  const scanned = await post('/api/admin/points/expire-scan', {}, at);
  const expireRow = db.state.pointsLogs.find((l) => l.bizNo === `EXPIRE:${earnRow.id}`);
  const expireNotice = db.state.notifications.find((n) => n.bizNo === `POINTS_EXPIRE:${earnRow.id}`);
  check('1 积分到期核销扣了余额（80→30）', scanned.code === 200 && scanned.data >= 50 && buyer.points === 30,
    `返回=${scanned.data} 余额=${buyer.points}`);
  check('2 核销留下 EXPIRE 流水（bizNo 锚到来源流水，对账查得着）',
    !!expireRow && expireRow.type === 'EXPIRE' && Number(expireRow.points) === 50,
    expireRow ? `流水=${expireRow.bizNo} 分值=${expireRow.points}｜${expireRow.remark}` : '没有 EXPIRE 流水');
  check('3 用户收到「积分到期提醒」站内信', !!expireNotice && /积分已于/.test(expireNotice.content),
    expireNotice ? expireNotice.content.slice(0, 52) : '无通知');
  await post('/api/admin/points/expire-scan', {}, at);
  check('4 重扫不重复留痕也不重复扣减',
    db.state.pointsLogs.filter((l) => l.bizNo === `EXPIRE:${earnRow.id}`).length === 1 && buyer.points === 30,
    `流水=${db.state.pointsLogs.filter((l) => l.bizNo === `EXPIRE:${earnRow.id}`).length} 余额=${buyer.points}`);

  // ── P3-2 等级降级：必须告知（按月幂等），不能静默换档 ──
  const gold = db.state.memberLevels.find((l) => l.growthMin > 1000) || db.state.memberLevels[1];
  const low = db.state.memberLevels.slice().sort((a, b) => a.growthMin - b.growthMin)[0];
  buyer.memberLevelId = gold.id;
  buyer.growth = low.growthMin;
  const reviewed = await post('/api/admin/member-level/review', {}, at);
  const down = db.state.notifications.find((n) => n.userId === buyer.id && /^LEVEL_DOWN:/.test(String(n.bizNo || '')));
  check('5 等级重算把高档用户降到成长值对应档', reviewed.code === 200 && buyer.memberLevelId === low.id,
    `返回=${reviewed.data} 等级=${buyer.memberLevelId}（应 ${low.id}）`);
  check('6 降级发出「会员等级调整」通知（写明由哪档调到哪档）',
    !!down && down.title === '会员等级调整' && down.content.includes(gold.name) && down.content.includes(low.name),
    down ? down.content.slice(0, 60) : '无通知');
  await post('/api/admin/member-level/review', {}, at);
  // 只数这名用户的降级通知：重算会一并降级其他高档用户，各自有独立的 bizNo。
  const mine = () => db.state.notifications.filter((n) => String(n.bizNo || '').startsWith(`LEVEL_DOWN:${buyer.id}:`)).length;
  check('7 重跑不重复打扰（bizNo 按月幂等）', mine() === 1, `该用户通知数=${mine()}`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})().catch((e) => { console.error('探针异常', e.message, e.stack); process.exit(2); });
