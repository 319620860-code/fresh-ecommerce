'use strict';
/**
 * 风控事件：频控/限领命中（REJECT）与放行（PASS）的结构化落库。
 * 规则码沿用 Java 现有集合（COUPON_DEVICE_DAILY_LIMIT / SECKILL_USER_DAILY_LIMIT /
 * SECKILL_DEVICE_DAILY_LIMIT / SECKILL_SOLD_OUT / SECKILL_KILL），两端看板同口径。
 * 写入失败不改变拦截决策——风控事件是证据，不是放行条件。
 */
const db = require('./store');
const U = require('./util');

const MAX_DEVICE_LEN = 64;
const RULE_TEXT = {
  COUPON_DEVICE_DAILY_LIMIT: '领券设备日限',
  SECKILL_USER_DAILY_LIMIT: '秒杀用户日限',
  SECKILL_DEVICE_DAILY_LIMIT: '秒杀设备日限',
  SECKILL_SOLD_OUT: '秒杀售罄',
  SECKILL_KILL: '秒杀抢购放行'
};

/** 设备号归一：trim、空串视为未上报、截断防止超长 key 撑爆 state */
function normalizeDevice(v) {
  const s = String(v == null ? '' : v).trim();
  return s ? s.slice(0, MAX_DEVICE_LEN) : null;
}

function record(scene, subjectType, subjectId, ruleCode, decision, evidence) {
  const sid = String(subjectId == null ? '' : subjectId).trim();
  if (!sid) return null;
  try {
    const row = {
      id: db.nextId('riskEvents'),
      scene, subjectType, subjectId: sid, ruleCode,
      ruleText: RULE_TEXT[ruleCode] || ruleCode,
      decision,
      evidence: evidence == null ? null : String(evidence).slice(0, 500),
      createdAt: U.fmt(Date.now())
    };
    // 老 state（或从库导出的快照）可能没有 riskEvents 数组，先兜底再写，否则风控证据会静默丢失
    if (!Array.isArray(db.state.riskEvents)) db.state.riskEvents = [];
    db.state.riskEvents.push(row);
    db.save();
    return row;
  } catch (e) {
    console.warn('[risk] 风控事件写入失败：' + e.message);
    return null;
  }
}

const reject = (scene, subjectType, subjectId, ruleCode, evidence) =>
  record(scene, subjectType, subjectId, ruleCode, 'REJECT', evidence);

const pass = (scene, subjectType, subjectId, ruleCode, evidence) =>
  record(scene, subjectType, subjectId, ruleCode, 'PASS', evidence);

/** 当日事件数（PASS/REJECT 都计），用于设备维度的日限判定 */
function countToday(scene, subjectType, subjectId) {
  const sid = String(subjectId == null ? '' : subjectId).trim();
  if (!sid) return 0;
  const day = U.fmtDate(Date.now());
  return db.state.riskEvents.filter((e) => e.scene === scene && e.subjectType === subjectType
    && String(e.subjectId) === sid && String(e.createdAt || '').startsWith(day)).length;
}

module.exports = { normalizeDevice, record, reject, pass, countToday };
