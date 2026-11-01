'use strict';
/**
 * 秒杀/预售场次时间窗自愈回归（P1-5）
 *
 * 线上（持久化 state.json 的演示站）把种子里「按启动时刻算」的活动窗口冻结在上一次重灌种子那天：
 * 实测三场整点场永远停在昨晚 22:28、当前无进行中场次——白天打开秒杀页整块空转。
 * Java 侧早有 refreshExpiredDemoActivities 在启动时重钉，镜像没有对应实现。
 *
 * 两阶段：
 *   ① 子进程播种一份 state.json，并把全部秒杀/预售窗口改写成「三天前已结束」（复现线上冻结态）；
 *   ② 本进程从这份文件恢复，断言窗口被重钉、且「已结束」样本（昨晚 22 点菠菜/羔羊腿秒杀）不被续期。
 *
 * 用法：node tests/activity_rearm_window_check.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawnSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..', 'web-preview');
const DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'act-rearm-'));
const DAY = 86400e3;
const now0 = Date.now();
const PORT = String(Number(process.env.CHECK_PORT || 3197));
const B = `http://127.0.0.1:${PORT}`;
// 本进程也会 require store（阶段②），必须先把落盘目录钉在临时目录里，
// 否则它会读写仓库边的 app-data/state.json，把真实演示数据搅掉。
process.env.STATE_DIR = DIR;
process.env.PERSIST = '1';
process.env.SMS_PROVIDER = 'mock';
process.env.JWT_SECRET = 'act-rearm-secret-0123456789abcdef';
process.env.PORT = PORT;
const ENV = Object.assign({}, process.env);
for (const k of Object.keys(ENV)) if (k.startsWith('ALIPAY_')) delete ENV[k];

let pass = 0; let fail = 0;
function check(name, ok, detail) {
  if (ok) pass += 1; else fail += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + detail : ''}`);
}

// —— 阶段 ①：子进程播种 + 把窗口钉回一个「足够旧且可识别」的时刻（模拟持久化站点上的冻结态）——
// 用 400 天前的固定标记，既保证判为已结束，又能证明阶段②真的读了这份文件而不是重灌种子（否则整组断言假绿）。
const FROZEN = now0 - 400 * DAY;
const phase1 = `
const fs=require('fs');
const path=require('path');
const U=require(path.join(${JSON.stringify(ROOT)},'lib','util'));
const db=require(path.join(${JSON.stringify(ROOT)},'lib','store'));
const st=db.state;
const frozen=Number(process.env.FROZEN_TS);
for(const s of st.seckills||[]){ s.startTime=U.fmt(frozen); s.endTime=U.fmt(frozen+86400e3); }
for(const a of st.presales||[]){ a.startTime=U.fmt(frozen); a.endTime=U.fmt(frozen+86400e3); }
for(const d of st.products||[]){ if(d.discountExpireAt) d.discountExpireAt=U.fmt(frozen); }
fs.writeFileSync(path.join(process.env.STATE_DIR,'state.json'), JSON.stringify(st));
console.log('PHASE1 seckills='+(st.seckills||[]).length+' presales='+(st.presales||[]).length+' version='+(st.version||'(缺)')+' seedVersion='+(st.seedVersion||'(缺)'));
process.exit(0);
`;
const r1 = spawnSync(process.execPath, ['-e', phase1],
  { env: Object.assign({}, ENV, { FROZEN_TS: String(FROZEN) }), encoding: 'utf8', timeout: 120000 });
const phase1Line = String(r1.stdout || '').split('\n').find((l) => l.startsWith('PHASE1')) || '';
check('0 冻结态夹具已写出', !!phase1Line && r1.status === 0, phase1Line || String(r1.stderr || '').slice(0, 160));

// —— 阶段 ②：从这份 state.json 恢复（store 的启动自愈应重钉窗口）——
const db = require(path.join(ROOT, 'lib', 'store'));
const now = Date.now();
const parsed = (t) => (t ? new Date(String(t).replace(' ', 'T') + '+08:00').getTime() : 0);
const live = (list) => list.filter((a) => parsed(a.startTime) <= now && parsed(a.endTime) > now);
const upcoming = (list) => list.filter((a) => parsed(a.startTime) > now);
const ended = (list) => list.filter((a) => parsed(a.endTime) <= now);

check('1 秒杀有进行中场次（整点场被重钉回当前小时）', live(db.state.seckills).length >= 3,
  `进行中=${live(db.state.seckills).length} 即将开始=${upcoming(db.state.seckills).length} 已结束=${ended(db.state.seckills).length}`);
check('2 秒杀有即将开始场次（+2 小时场、明天早市场）', upcoming(db.state.seckills).length >= 6,
  `即将开始=${db.state.seckills.filter((a) => parsed(a.startTime) > now).map((a) => a.title.slice(0, 12)).join('、')}`);
// 只认「晚间秒杀 · 有机菠菜 / 晚间秒杀 · 草原羔羊腿」这两条普通样本：
// 节气专场也会带同名商品（如「节气专场 · 温补草原羔羊腿2kg」），那是启动时按节气新建的
// 进行中场次，本来就不该等于 400 天前的标记，混进来会把断言 3 变成假红。
const stillEnded = (db.state.seckills || []).filter((a) => /菠菜|草原羔羊腿/.test(a.title || '')
  && !/节气专场/.test(a.title || ''));
const U = require(path.join(ROOT, 'lib', 'util'));
const marker = U.fmt(FROZEN + 86400e3);
check('3 「已结束」演示样本不被续期，且确实是从冻结状态文件恢复的（非重灌种子）',
  stillEnded.length >= 2 && stillEnded.every((a) => a.endTime === marker),
  `标记结束时间=${marker}｜样本=${stillEnded.map((a) => `${a.title.slice(0, 10)}@${a.endTime}`).join('｜')}`);
const livePresale = live(db.state.presales);
check('4 预售有预订中场次（窗口包住当前时刻）', livePresale.length >= 2,
  `预订中=${livePresale.length}/${(db.state.presales || []).length}`);
const discounted = (db.state.products || []).filter((p) => p.discountExpireAt);
check('5 临期折扣到期后续窗口（镜像把折扣建模在商品行上）',
  discounted.length >= 1 && discounted.every((p) => parsed(p.discountExpireAt) > now),
  discounted.map((p) => `${p.name}→${p.discountExpireAt}`).join('｜'));

// 接口侧读数：秒杀列表页不该空
require(path.join(ROOT, 'server.js'));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
(async () => {
  for (let i = 0; i < 60; i++) {
    try { const r = await fetch(B + '/api/products?page=1'); if (r.ok) break; } catch (e) {}
    await sleep(500);
  }
  const rows = ((await (await fetch(B + '/api/seckills')).json()).data) || [];
  const future = (Array.isArray(rows) ? rows : []).filter((x) => x.endTime && parsed(x.endTime) > now);
  check('6 /api/seckills 未结束场次恢复（列表页不再整块空）',
    Array.isArray(rows) && rows.length >= 9 && future.length >= 6,
    `返回 ${Array.isArray(rows) ? rows.length : 0} 场，未结束 ${future.length} 场`);

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`);
  console.log('隔离目录（未写真实数据）：', DIR);
  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 退出（全绿也被判红）。
  setTimeout(() => process.exit(fail ? 1 : 0), 250);
})();
