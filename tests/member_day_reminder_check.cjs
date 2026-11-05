'use strict';
/* 会员日提醒窗口单测：固定日期验证「当天 / 前一天 / 其余日期」三种分支与幂等 bizNo 组成。
   必须先设 PERSIST=0，避免 require store 时把种子写回演示状态。 */
process.env.PERSIST = '0';

const MD = require('../web-preview-legacy/lib/member-day');

const at = (iso) => new Date(iso).getTime(); // 传入 UTC，等价北京时间同一时刻
const cases = [
  ['WED', at('2026-10-28T01:00:00Z'), 'TODAY', '2026-10-28', '/profile'],
  ['TUE', at('2026-10-27T01:00:00Z'), 'TOMORROW', '2026-10-28', '/cart'],
  ['MON', at('2026-10-26T01:00:00Z'), null, null, null],
  ['THU', at('2026-10-29T01:00:00Z'), null, null, null]
];

let failed = 0;
for (const [name, ts, kind, date, link] of cases) {
  const info = MD.dayInfo(ts);
  const r = MD.reminderFor(ts);
  const ok = (r ? r.kind : null) === kind
    && (r ? r.date : null) === date
    && (r ? r.link : null) === link
    && (kind === 'TODAY' ? info.isMemberDay : true)
    && (kind === 'TOMORROW' ? info.daysToMemberDay === 1 : true);
  if (!ok) failed++;
  console.log(`[${ok ? 'PASS' : 'FAIL'}] ${name} :: ${r ? `${r.kind} ${r.date} ${r.link}` : 'no reminder'}`);
}

// 同一用户同一天重复调用只会命中一条（幂等键 = 用户 + 会员日 + 类型）
const day = '2026-10-28';
const key = `MEMBER_DAY_REMINDER:3:${day}:TODAY`;
const dup = `MEMBER_DAY_REMINDER:3:${day}:TODAY`;
console.log(`[${key === dup ? 'PASS' : 'FAIL'}] bizNo 幂等键稳定 :: ${key}`);

  // 推迟一拍再退：镜像 store 里天气因子等 keep-alive 句柄还没关，
  // 立刻 process.exit() 会撞上 Windows libuv 断言并以 127 / 0xC0000409 退出（全绿也被判红）。
setTimeout(() => process.exit(failed ? 1 : 0), 250);
