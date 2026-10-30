'use strict';
/**
 * 卡密（会员激活码）镜像，与 Java CardKeyService 同语义：
 * 批次定义权益、单码一码一用、失败也计频控（卡密是猜码面）、过期为派生态。
 * 演示站单线程运行，无需 Java 侧的行锁；核销前用状态判断兜住重复提交。
 */
const db = require('./store');
const U = require('./util');
const { biz } = require('./core');

const MIN_INTERVAL_MS = 1000;
const MAX_ATTEMPTS_PER_WINDOW = 8;
const ATTEMPT_WINDOW_MS = 60000;

const LAST_REDEEM_AT = new Map();
const ATTEMPT_WINDOW = new Map();

const ts = (s) => (s == null ? null : new Date(String(s).replace(' ', 'T') + '+08:00').getTime());

/** 码格式与归一化口径放在 util（无 store 依赖），供 store 自愈与路由共用，避免循环 require */
const generateCode = U.cardCode;
const canonicalize = U.cardCodeCanonical;

function throttle(userId) {
  const start = Date.now();
  const prev = LAST_REDEEM_AT.get(userId);
  if (prev && start - prev < MIN_INTERVAL_MS) throw biz('操作过于频繁，请稍后再试');
  let win = ATTEMPT_WINDOW.get(userId);
  if (!win || start - win[0] > ATTEMPT_WINDOW_MS) {
    win = [start, 1];
  } else {
    win[1] += 1;
  }
  ATTEMPT_WINDOW.set(userId, win);
  if (win[1] > MAX_ATTEMPTS_PER_WINDOW) throw biz('兑换尝试过多，请 1 分钟后再试');
  LAST_REDEEM_AT.set(userId, start);
}

function benefitText(b) {
  if (b.benefitType === 'MEMBER') {
    const lvl = db.state.memberLevels.find((l) => l.id === b.memberLevelId);
    return `开通${lvl ? lvl.name : '会员'} ${b.durationDays || 0} 天`;
  }
  if (b.benefitType === 'POINTS') return `到账 ${b.points || 0} 积分`;
  const tpl = db.state.couponTemplates.find((t) => t.id === b.couponTemplateId);
  return `发放优惠券「${tpl ? tpl.name : '-'}」`;
}

/** 校验表单并落批次 + 批量生成码 */
function createBatch(form, operatorId) {
  const batchNo = String(form.batchNo || '').trim().toUpperCase();
  if (!/^[A-Z0-9_-]{4,32}$/.test(batchNo)) throw biz('批次号只允许字母、数字、下划线和短横线，长度 4-32');
  if (db.state.cardKeyBatches.some((b) => b.batchNo === batchNo)) throw biz('批次号已存在，请换一个');
  const benefitType = form.benefitType || 'MEMBER';
  const prefix = String(form.codePrefix || 'VIP').toUpperCase();
  if (!/^[A-Z]{3}$/.test(prefix)) throw biz('码前缀必须是 3 位大写字母');
  const quantity = Math.min(2000, Math.max(1, Number(form.quantity) || 50));
  const validDays = Math.min(3650, Math.max(1, Number(form.validDays) || 90));
  const b = {
    id: db.nextId('cardKeyBatches'),
    batchNo,
    name: String(form.name || '').trim(),
    benefitType,
    memberLevelId: null,
    durationDays: null,
    points: null,
    couponTemplateId: null,
    codePrefix: prefix,
    quantity,
    startAt: U.fmt(Date.now()),
    endAt: U.fmt(Date.now() + validDays * 86400000),
    remark: form.remark ? String(form.remark).trim() : null,
    status: 1,
    createdBy: operatorId || null,
    createdAt: U.fmt(Date.now())
  };
  if (!b.name) throw biz('请填写批次名称');
  if (benefitType === 'MEMBER') {
    const level = db.state.memberLevels.find((l) => l.id === Number(form.memberLevelId));
    const days = Number(form.durationDays);
    if (!level || !(days > 0)) throw biz('会员权益需要选择会员等级和有效天数');
    b.memberLevelId = level.id;
    b.durationDays = days;
  } else if (benefitType === 'POINTS') {
    const points = Number(form.points);
    if (!(points > 0)) throw biz('积分权益需要填写积分数');
    b.points = points;
  } else if (benefitType === 'COUPON') {
    const tpl = db.state.couponTemplates.find((t) => t.id === Number(form.couponTemplateId));
    if (!tpl) throw biz('券模板不存在');
    b.couponTemplateId = tpl.id;
  } else {
    throw biz('权益类型不合法');
  }
  db.state.cardKeyBatches.push(b);
  for (let i = 0; i < quantity; i++) {
    db.state.cardKeys.push({
      id: db.nextId('cardKeys'), code: generateCode(prefix), batchId: b.id,
      status: 'UNUSED', userId: null, redeemedAt: null, redeemIp: null,
      expireAt: b.endAt, createdAt: U.fmt(Date.now())
    });
  }
  db.save();
  return batchVO(b);
}

function statsOf(batchId) {
  const now = Date.now();
  const rows = db.state.cardKeys.filter((k) => k.batchId === batchId);
  const used = rows.filter((k) => k.status === 'USED').length;
  const revoked = rows.filter((k) => k.status === 'REVOKED').length;
  const expired = rows.filter((k) => k.status === 'UNUSED' && ts(k.expireAt) && ts(k.expireAt) < now).length;
  return {
    total: rows.length, used, revoked, expired,
    unused: Math.max(0, rows.length - used - revoked - expired)
  };
}

function batchVO(b) {
  const s = statsOf(b.id);
  return {
    id: b.id, batchNo: b.batchNo, name: b.name, benefitType: b.benefitType,
    benefitText: benefitText(b), memberLevelId: b.memberLevelId,
    memberLevelName: (db.state.memberLevels.find((l) => l.id === b.memberLevelId) || {}).name || null,
    durationDays: b.durationDays, points: b.points, couponTemplateId: b.couponTemplateId,
    couponName: (db.state.couponTemplates.find((t) => t.id === b.couponTemplateId) || {}).name || null,
    codePrefix: b.codePrefix, quantity: b.quantity, startAt: b.startAt, endAt: b.endAt,
    remark: b.remark, status: b.status, createdAt: b.createdAt,
    total: s.total, used: s.used, revoked: s.revoked, expired: s.expired, unused: s.unused
  };
}

const STATUS_TEXT = { UNUSED: '未兑换', USED: '已兑换', REVOKED: '已作废', EXPIRED: '已过期' };

function codeVO(k) {
  const b = db.state.cardKeyBatches.find((x) => x.id === k.batchId);
  const expired = k.status === 'UNUSED' && ts(k.expireAt) && ts(k.expireAt) < Date.now();
  const status = expired ? 'EXPIRED' : k.status;
  const u = k.userId ? db.state.users.find((x) => x.id === k.userId) : null;
  return {
    id: k.id, code: k.code, batchId: k.batchId, batchNo: b ? b.batchNo : null,
    batchName: b ? b.name : null, status, statusText: STATUS_TEXT[status] || status,
    userId: k.userId, redeemedBy: u ? (u.nickname || u.username) : null,
    redeemedAt: k.redeemedAt, expireAt: k.expireAt, createdAt: k.createdAt
  };
}

/** 兑换：状态判定 → 条件核销 → 权益到账（与 Java grant() 同一分支结构） */
function redeem(userId, rawCode, ip) {
  throttle(userId);
  const code = canonicalize(rawCode);
  if (!code) throw biz('卡密不存在');
  const key = db.state.cardKeys.find((k) => k.code === code);
  if (!key) throw biz('卡密不存在');
  const b = db.state.cardKeyBatches.find((x) => x.id === key.batchId);
  if (!b || b.status !== 1) throw biz('该卡密已失效');
  const now = Date.now();
  if (ts(b.startAt) && now < ts(b.startAt)) throw biz('兑换尚未开始');
  if (ts(b.endAt) && now > ts(b.endAt)) throw biz('兑换已结束');
  if (key.status === 'USED') throw biz('该卡密已被使用');
  if (key.status === 'REVOKED') throw biz('该卡密已被作废');
  if (ts(key.expireAt) && now > ts(key.expireAt)) throw biz('该卡密已过期');
  key.status = 'USED';
  key.userId = userId;
  key.redeemedAt = U.fmt(now);
  key.redeemIp = ip || null;
  const u = db.state.users.find((x) => x.id === userId);
  if (!u) throw biz('用户不存在');
  const vo = { code: key.code, benefitType: b.benefitType, text: '' };
  if (b.benefitType === 'MEMBER') {
    const base = Math.max(Date.now(), ts(u.memberExpireAt) || 0);
    u.paidLevelId = b.memberLevelId;
    u.memberExpireAt = U.fmt(base + b.durationDays * 86400000);
    const lvl = db.state.memberLevels.find((l) => l.id === b.memberLevelId);
    vo.memberExpireAt = u.memberExpireAt;
    vo.text = `已开通${lvl ? '「' + lvl.name + '」' : '会员'}${b.durationDays} 天，到期时间 ${u.memberExpireAt}`;
  } else if (b.benefitType === 'POINTS') {
    const bizNo = 'CARDKEY:' + key.code;
    if (!db.state.pointsLogs.some((l) => l.bizNo === bizNo)) {
      u.points = (u.points || 0) + b.points;
      db.state.pointsLogs.push({
        id: db.nextId('pointsLogs'), userId, type: 'EARN', points: b.points,
        bizNo, remark: '卡密兑换到账', expireAt: U.fmt(Date.now() + 365 * 86400000),
        createdAt: U.fmt(Date.now())
      });
    }
    vo.points = b.points;
    vo.text = `已到账 ${b.points} 积分`;
  } else {
    const tpl = db.state.couponTemplates.find((t) => t.id === b.couponTemplateId);
    if (!tpl) throw biz('该卡密对应的券已下架，请联系客服');
    const couponCode = 'CK-' + key.code;
    if (!db.state.userCoupons.some((c) => c.couponCode === couponCode)) {
      db.state.userCoupons.push({
        id: db.nextId('userCoupons'), userId, templateId: tpl.id, couponCode,
        status: 'UNUSED', claimedAt: U.fmt(now),
        expireAt: U.fmt(now + (tpl.validDays || 30) * 86400000),
        usedAt: null, orderNo: null, deviceId: null
      });
      tpl.claimedCount = (tpl.claimedCount || 0) + 1;
    }
    vo.couponCode = couponCode;
    vo.text = `已发放优惠券「${tpl.name}」到券包`;
  }
  db.save();
  return vo;
}

function revokeCode(id) {
  const k = db.state.cardKeys.find((x) => x.id === Number(id));
  if (!k) throw biz('卡密不存在');
  if (k.status === 'USED') throw biz('已兑换的卡密不能作废');
  k.status = 'REVOKED';
  db.save();
}

function revokeBatch(id) {
  const b = db.state.cardKeyBatches.find((x) => x.id === Number(id));
  if (!b) throw biz('批次不存在');
  b.status = 0;
  let n = 0;
  for (const k of db.state.cardKeys) {
    if (k.batchId === b.id && k.status === 'UNUSED') {
      k.status = 'REVOKED';
      n += 1;
    }
  }
  db.save();
  return n;
}

module.exports = {
  generateCode, canonicalize, createBatch, redeem, revokeCode, revokeBatch,
  batchVO, codeVO, statsOf, benefitText
};
