'use strict';
/** 邀请有礼（镜像，与 Java InviteService 对齐）：FD+base36(userId)，双向 50 积分 */
const db = require('./store');
const U = require('./util');
const { biz } = require('./core');

const REWARD_POINTS = 50;

function codeOf(userId) {
  let b = Number(userId || 0).toString(36).toUpperCase();
  while (b.length < 4) b = '0' + b;
  return 'FD' + b;
}

function resolveInviter(code) {
  const c = String(code || '').trim().toUpperCase();
  if (!/^FD[0-9A-Z]{1,8}$/.test(c)) throw biz('邀请码不存在');
  const inviterId = parseInt(c.slice(2), 36);
  const inviter = db.state.users.find((u) => u.id === inviterId);
  if (!inviter) throw biz('邀请码不存在');
  if (inviter.role !== 'USER' || inviter.status !== 1) throw biz('邀请码不可用');
  return inviterId;
}

function award(userId, bizNo, remark) {
  if (db.state.pointsLogs.some((l) => l.bizNo === bizNo)) return;
  const u = db.state.users.find((x) => x.id === userId);
  if (!u) return;
  u.points = (u.points || 0) + REWARD_POINTS;
  db.state.pointsLogs.push({
    id: db.nextId('pointsLogs'), userId, type: 'EARN', points: REWARD_POINTS,
    bizNo, remark, expireAt: U.fmt(U.daysAfter(365)), createdAt: U.fmt(Date.now())
  });
}

/** 绑定：被邀请人唯一，重复绑定静默跳过 */
function bind(inviterId, inviteeId, code) {
  if (!inviterId || !inviteeId || inviterId === inviteeId) return;
  if (db.state.inviteRecords.some((r) => r.inviteeId === inviteeId)) return;
  db.state.inviteRecords.push({
    id: db.nextId('inviteRecords'), inviterId, inviteeId,
    code: code ? String(code).trim().toUpperCase() : codeOf(inviterId),
    rewarded: 0,
    createdAt: U.fmt(Date.now())
  });
  // 注册仅建立关系；奖励在好友首单支付后发放（rewardOnFirstPaid），防批量注册刷分
}

/** 好友首单支付后发放双向奖励（幂等 rewarded 标记 + bizNo 去重；邀请人按日封顶 10 单） */
function rewardOnFirstPaid(inviteeId) {
  const record = db.state.inviteRecords.find((r) => r.inviteeId === inviteeId);
  if (!record || record.rewarded === 1) return;
  record.rewarded = 1;
  const today = U.fmt(Date.now()).slice(0, 10);
  const todayCount = db.state.inviteRecords.filter((r) => r.inviterId === record.inviterId
    && String(r.createdAt || '').slice(0, 10) === today).length;
  if (todayCount <= 10) award(record.inviterId, 'INVITE:' + inviteeId, '邀请新用户奖励');
  award(inviteeId, 'INVITED:' + inviteeId, '接受邀请新人奖励');
}

function my(userId) {
  const rows = db.state.inviteRecords.filter((r) => r.inviterId === userId);
  const rewardedCount = rows.filter((r) => r.rewarded === 1).length;
  return {
    code: codeOf(userId),
    invitedCount: rows.length,
    rewardedCount,
    pointsEarned: rewardedCount * REWARD_POINTS,
    rewardPoints: REWARD_POINTS,
    rewardText: `好友注册填写邀请码并完成首单支付后，双方各得 ${REWARD_POINTS} 积分`
  };
}

module.exports = { codeOf, resolveInviter, bind, my, rewardOnFirstPaid };
