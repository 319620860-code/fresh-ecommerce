'use strict';
/** 复购指标：会员 vs 普通用户对比与个人复购次数，口径与真实后端 MemberServiceImpl 一致 */
const db = require('./store');
const D = require('./domain');

const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
const r1 = (v) => Math.round(v * 10) / 10;

/**
 * 复购口径：窗口内按用户聚合已支付订单，「复购次数 = 订单数 − 1」（首单不算复购）。
 * - 人均月均复购次数 = 复购次数 / 有支付用户数 / 月数
 * - 复购率 = 窗口内下单 ≥2 次的用户 / 窗口内有支付用户
 */
function repurchaseCompare(windowDays = 90) {
  const since = Date.now() - windowDays * 86400e3;
  const countByUser = new Map();
  for (const o of db.state.orders) {
    if (!o.payTime || parseTime(o.payTime) < since || !o.userId) continue;
    countByUser.set(o.userId, (countByUser.get(o.userId) || 0) + 1);
  }
  const levelByUser = new Map(db.state.users.map((x) => [x.id, D.effectiveLevelId(x) || 1]));
  let mRep = 0; let mUsers = 0; let mRepeat = 0;
  let nRep = 0; let nUsers = 0; let nRepeat = 0;
  for (const [uid, cnt] of countByUser) {
    const rep = Math.max(0, cnt - 1);
    const repeat = cnt >= 2 ? 1 : 0;
    if ((levelByUser.get(uid) || 1) > 1) { mRep += rep; mUsers++; mRepeat += repeat; }
    else { nRep += rep; nUsers++; nRepeat += repeat; }
  }
  const months = windowDays / 30;
  const mAvg = mUsers ? r1(mRep / mUsers / months) : 0;
  const nAvg = nUsers ? r1(nRep / nUsers / months) : 0;
  const ratio = nAvg > 0 ? r1(mAvg / nAvg) : null;
  return {
    windowDays,
    memberMonthlyRepurchase: mAvg,
    normalMonthlyRepurchase: nAvg,
    memberAvgRepurchase: mUsers ? r1(mRep / mUsers) : 0,
    memberRepurchaseRate: mUsers ? r1((mRepeat / mUsers) * 100) : 0,
    normalRepurchaseRate: nUsers ? r1((nRepeat / nUsers) * 100) : 0,
    memberRepeatBuyers: mRepeat,
    normalRepeatBuyers: nRepeat,
    ratio,
    memberUsers: mUsers,
    normalUsers: nUsers,
    sampleSize: mUsers,
    minSampleSize: 5,
    label: (mUsers && nUsers)
      ? `会员月均复购 ${mAvg} 次，是普通用户（${nAvg} 次）的 ${ratio} 倍`
      : `会员月均复购 ${mAvg} 次（普通用户样本不足）`
  };
}

/** 个人窗口内复购次数；平台均值样本不足 5 人时前端只展示个人次数 */
function myRepurchase(userId, windowDays = 90) {
  const since = Date.now() - windowDays * 86400e3;
  const paid = db.state.orders.filter(
    (o) => o.userId === userId && o.payTime && parseTime(o.payTime) >= since
  ).length;
  const cmp = repurchaseCompare(windowDays);
  return {
    windowDays,
    count: Math.max(0, paid - 1),
    memberAvg: cmp.memberAvgRepurchase,
    sampleSize: cmp.sampleSize,
    minSampleSize: cmp.minSampleSize,
    showPlatformAvg: cmp.sampleSize >= cmp.minSampleSize
  };
}

module.exports = { repurchaseCompare, myRepurchase };
