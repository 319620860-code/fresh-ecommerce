'use strict';
/** 会员日（每周三）计算与站内信提醒，口径与真实后端 MemberServiceImpl / MemberDayReminderTask 一致 */
const D = require('./domain');

const MEMBER_DAY = 3; // 周三

function pad(x) {
  return String(x).padStart(2, '0');
}

/** 东八区日历日信息：今天是否会员日 / 下一个会员日 / 还剩几天 */
function dayInfo(now = Date.now()) {
  const cst = new Date(now + 8 * 3600e3);
  const dow = cst.getUTCDay();
  const isMemberDay = dow === MEMBER_DAY;
  const diff = (MEMBER_DAY - dow + 7) % 7;
  const next = new Date(cst.getTime() + diff * 86400e3);
  const nextStr = `${next.getUTCFullYear()}-${pad(next.getUTCMonth() + 1)}-${pad(next.getUTCDate())}`;
  return {
    memberDayLabel: '每周三',
    isMemberDay,
    nextMemberDate: nextStr,
    daysToMemberDay: diff,
    memberDayBenefit: '会员日下单积分双倍'
  };
}

/** 会员日前一天 / 当天提醒内容；其余日期返回 null */
function reminderFor(now = Date.now()) {
  const info = dayInfo(now);
  if (info.daysToMemberDay === 0) {
    return {
      kind: 'TODAY',
      date: info.nextMemberDate,
      title: '今天是会员日，下单积分双倍',
      content: `今天是鲜达会员日（${info.memberDayLabel}），全场下单积分双倍，成长值照常累计，别错过今天的新鲜。`,
      link: '/profile'
    };
  }
  if (info.daysToMemberDay === 1) {
    return {
      kind: 'TOMORROW',
      date: info.nextMemberDate,
      title: '明天是会员日，提前加购积分双倍',
      content: `明天（${info.nextMemberDate}）是鲜达会员日，下单积分双倍；先把想买的加进购物车，明天结算更划算。`,
      link: '/cart'
    };
  }
  return null;
}

/** 幂等写入会员日提醒（bizNo 带用户与日期，按天只提醒一次） */
function ensureReminder(userId, now = Date.now()) {
  const r = reminderFor(now);
  if (!r) return null;
  return D.pushNotification(userId, 'MEMBER', r.title, r.content, r.link,
    `MEMBER_DAY_REMINDER:${userId}:${r.date}:${r.kind}`);
}

module.exports = { dayInfo, reminderFor, ensureReminder };
