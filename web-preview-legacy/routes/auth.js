'use strict';
/** /api/auth/** 认证中心：注册 / 登录 / 验证码 / 短信 / 改密绑号 / 注销 */
const db = require('../lib/store');
const jwt = require('../lib/jwt');
const U = require('../lib/util');
const D = require('../lib/domain');
const pwd = require('../lib/password');
const IV = require('../lib/invite');
const CLOUD = require('../lib/cloud-otp');
const EMAIL = require('../lib/email');
const { biz } = require('../lib/core');

const CAPTCHA_CHARS = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ';
const SMS_SCENES = ['LOGIN', 'RESET', 'CHANGE', 'BIND'];
const EMAIL_SCENES = ['LOGIN', 'BIND'];

function captchaSvg(code) {
  const rng = U.mulberry32(code.split('').reduce((s, c) => s + c.charCodeAt(0), 7));
  const colors = ['#e64545', '#2f7cf6', '#18a058', '#8b5cf6', '#d97706'];
  let texts = '';
  code.split('').forEach((ch, i) => {
    const x = 18 + i * 26 + rng() * 6;
    const y = 26 + rng() * 6;
    const rot = -18 + rng() * 36;
    texts += `<text x="${x.toFixed(1)}" y="${y.toFixed(1)}" font-family="Consolas,Monaco,monospace" font-size="26" font-weight="bold" fill="${colors[i % colors.length]}" transform="rotate(${rot.toFixed(1)} ${x.toFixed(1)} ${y.toFixed(1)})">${ch}</text>`;
  });
  let lines = '';
  for (let i = 0; i < 4; i++) {
    lines += `<line x1="${(rng() * 120).toFixed(1)}" y1="${(rng() * 40).toFixed(1)}" x2="${(rng() * 120).toFixed(1)}" y2="${(rng() * 40).toFixed(1)}" stroke="${colors[(i + 2) % colors.length]}" stroke-width="1" opacity="0.5"/>`;
  }
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="120" height="40" viewBox="0 0 120 40"><rect width="120" height="40" fill="#f6f7f9"/>${lines}${texts}</svg>`;
  return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg);
}

function issueToken(u) {
  return jwt.sign({ username: u.username, userId: u.id, role: u.role });
}

/** 签发令牌并种下 HttpOnly 登录 Cookie（发布网关会剥离 Authorization 头，Cookie 兜底） */
function replyWithToken(ctx, u, extra) {
  const token = issueToken(u);
  ctx.setAuthCookie(token);
  ctx.ok(Object.assign({ token, user: D.userVO(u) }, extra || {}));
}

/** 演示模式回显验证码，等价于「知道手机号即可登录/重置」；特权账号手机号来自种子且可猜，免密场景只开放给消费者 */
function rejectPrivilegedSms(phone) {
  const owners = db.state.users.filter((u) => u.phone === phone);
  if (owners.some((u) => u.role === 'ADMIN' || u.role === 'MERCHANT')) {
    throw biz('演示模式仅支持消费者账号使用短信验证码，管理员/商家请使用密码登录');
  }
}

function verifyCaptcha(key, code) {
  const idx = db.state.captchas.findIndex((c) => c.key === key);
  if (idx < 0) return false;
  const rec = db.state.captchas[idx];
  db.state.captchas.splice(idx, 1);
  db.save();
  if (!rec || rec.expireAt < Date.now()) return false;
  return String(rec.code).toLowerCase() === String(code || '').toLowerCase();
}

const SMS_WINDOW_MS = Number(process.env.SMS_RATELIMIT_WINDOW_SECONDS || 30) * 1000;
const SMS_DAILY_MAX = Number(process.env.SMS_RATELIMIT_DAILY_MAX || 20);
const smsLastSent = new Map();
const smsDaily = new Map();

/** 真实短信模式下的手机号频控（与 Java SmsRateLimiter 同口径）；mock 模式不启用 */
function acquireSmsQuota(phone) {
  if (!CLOUD.enabled()) return null;
  const now = Date.now();
  const prev = smsLastSent.get(phone);
  if (prev != null && now - prev < SMS_WINDOW_MS) {
    const wait = Math.max(1, Math.ceil((SMS_WINDOW_MS - (now - prev)) / 1000));
    return `发送过于频繁，请 ${wait} 秒后再试`;
  }
  const day = Math.floor(now / (24 * 3600 * 1000));
  const bucket = smsDaily.get(phone) || { day, count: 0 };
  if (bucket.day !== day) {
    bucket.day = day;
    bucket.count = 0;
  }
  if (bucket.count >= SMS_DAILY_MAX) {
    return '该手机号今日验证码发送次数已达上限，请明天再试';
  }
  bucket.count += 1;
  smsDaily.set(phone, bucket);
  smsLastSent.set(phone, now);
  return null;
}

/**
 * 校验并（可选）消耗验证码：mock 用本地码；cloud 调云端校验并缓存已验结果，
 * 供「多账号同号 → confirm」两步流程复用，避免一次性云端验码被重复调用。
 */
async function consumeSmsCode(phone, scene, code, opts = {}) {
  const consume = opts.consume !== false;
  const idx = db.state.smsCodes.findIndex((r) => r.phone === phone && r.scene === scene);
  const rec = db.state.smsCodes[idx];
  if (!rec || rec.expireAt < Date.now()) throw biz('验证码错误或已过期');
  if (rec.verificationId) {
    if (!rec.verifiedAt) {
      const ok = await CLOUD.verify(rec.verificationId, code);
      if (!ok) {
        rec.wrong += 1;
        if (rec.wrong >= 5) db.state.smsCodes.splice(idx, 1);
        db.save();
        throw biz('验证码错误或已过期');
      }
      rec.verifiedAt = Date.now();
    }
    if (consume) db.state.smsCodes.splice(idx, 1);
    db.save();
    return rec;
  }
  if (rec.code !== String(code || '')) {
    rec.wrong += 1;
    if (rec.wrong >= 5) db.state.smsCodes.splice(idx, 1);
    db.save();
    throw biz('验证码错误或已过期');
  }
  if (consume) db.state.smsCodes.splice(idx, 1);
  db.save();
  return rec;
}

function validPhone(phone) {
  return /^1[3-9]\d{9}$/.test(String(phone || ''));
}

function validEmail(email) {
  const value = String(email || '');
  return value.length <= 100 && /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/.test(value);
}

function normalizeEmail(email) {
  return String(email || '').trim().toLowerCase();
}

function maskEmail(email) {
  const value = normalizeEmail(email);
  const at = value.indexOf('@');
  return at > 0 ? value[0] + '***' + value.slice(at) : '***';
}

const EMAIL_WINDOW_MS = Number(process.env.EMAIL_RATELIMIT_WINDOW_SECONDS || 30) * 1000;
const EMAIL_DAILY_MAX = Number(process.env.EMAIL_RATELIMIT_DAILY_MAX || 20);
const emailLastSent = new Map();
const emailDaily = new Map();

/** 真实 SMTP 模式下的邮箱频控；未配置邮件通道时不启用 */
function acquireEmailQuota(email) {
  if (!EMAIL.enabled()) return null;
  const now = Date.now();
  const prev = emailLastSent.get(email);
  if (prev != null && now - prev < EMAIL_WINDOW_MS) {
    const wait = Math.max(1, Math.ceil((EMAIL_WINDOW_MS - (now - prev)) / 1000));
    return `发送过于频繁，请 ${wait} 秒后再试`;
  }
  const day = Math.floor(now / (24 * 3600 * 1000));
  const bucket = emailDaily.get(email) || { day, count: 0 };
  if (bucket.day !== day) {
    bucket.day = day;
    bucket.count = 0;
  }
  if (bucket.count >= EMAIL_DAILY_MAX) {
    return '该邮箱今日验证码发送次数已达上限，请明天再试';
  }
  bucket.count += 1;
  emailDaily.set(email, bucket);
  emailLastSent.set(email, now);
  return null;
}

function emailUsername(email) {
  let local = normalizeEmail(email).split('@')[0].replace(/[^a-zA-Z0-9_\u4e00-\u9fa5]/g, '_');
  if (!local) local = 'user';
  local = local.slice(0, 10);
  let base = 'email_' + local;
  if (base.length > 20) base = base.slice(0, 20);
  if (base.length < 4) base = 'email_user';
  let name = base;
  let i = 0;
  while (db.state.users.some((u) => u.username === name)) {
    const suffix = '_' + (Date.now() % 1000 + i);
    name = base.slice(0, Math.max(1, 20 - suffix.length)) + suffix;
    i += 1;
  }
  return name;
}

/** 校验并消费邮箱验证码；与 Java EmailCodeStore 同口径（5 次错误作废） */
function consumeEmailCode(email, scene, code, opts = {}) {
  const consume = opts.consume !== false;
  if (!Array.isArray(db.state.emailCodes)) db.state.emailCodes = [];
  const target = normalizeEmail(email);
  const idx = db.state.emailCodes.findIndex((r) => r.email === target && r.scene === scene);
  const rec = db.state.emailCodes[idx];
  if (!rec || rec.expireAt < Date.now()) throw biz('验证码错误或已过期');
  if (rec.code !== String(code || '')) {
    rec.wrong = (rec.wrong || 0) + 1;
    if (rec.wrong >= 5) db.state.emailCodes.splice(idx, 1);
    db.save();
    throw biz('验证码错误或已过期');
  }
  if (consume) db.state.emailCodes.splice(idx, 1);
  db.save();
  return rec;
}

module.exports = function register(app) {
  /**
   * 冷启动：注册即自动发放全部可用新人券（templateCode 以 NEW 开头、启用中且在领券窗口内）。
   * 幂等：逐张按「每人限领」判存，已领过/限领满/被抢光静默跳过，失败不影响注册主流程。
   * 与 Java AuthController → CouponService#grantNewbieCoupons 同口径（手动领取走 /api/coupons/claim 的
   * 「首单前 + 设备限领」风控，自动发放免设备指纹，只按账号限领幂等）。
   */
  const grantNewbieCoupons = (userId) => {
    let granted = 0;
    const nowMs = Date.now();
    for (const t of db.state.couponTemplates) {
      if (!(t.templateCode || '').startsWith('NEW') || t.status !== 1) continue;
      try {
        if (nowMs < new Date(t.startTime.replace(' ', 'T') + '+08:00').getTime()
          || nowMs >= new Date(t.endTime.replace(' ', 'T') + '+08:00').getTime()) continue;
        const mine = db.state.userCoupons.filter((c) => c.userId === userId && c.templateId === t.id).length;
        if (mine >= (t.perLimit || 1)) continue;
        t.claimedCount += 1;
        db.state.userCoupons.push({
          id: db.nextId('userCoupons'), userId, templateId: t.id,
          couponCode: `C${t.id}-${userId}-${nowMs % 100000}`, status: 'UNUSED',
          claimedAt: U.fmt(nowMs), expireAt: U.fmt(nowMs + (t.validDays || 30) * U.DAY),
          usedAt: null, orderNo: null, deviceId: null
        });
        granted += 1;
      } catch (e) { /* 单张失败不影响注册 */ }
    }
    return granted;
  };

  /* 注册 */
  app.post('/api/auth/register', (ctx) => {
    const { username, password, nickname, phone, role, shopName, inviteCode } = ctx.body;
    if (!username || !/^[a-zA-Z0-9_\u4e00-\u9fa5]{4,20}$/.test(username)) throw biz('用户名须为 4-20 位字母、数字、下划线或中文');
    if (!password || password.length < 6 || password.length > 20) throw biz('密码长度须为 6-20 位');
    if (phone && !validPhone(phone)) throw biz('手机号格式不正确');
    if (db.state.users.some((u) => u.username === username)) throw biz('用户名已存在');
    // 邀请码先校验（非法直接拒绝注册），注册成功后绑定并双向发积分
    const inviterId = inviteCode && String(inviteCode).trim() ? IV.resolveInviter(inviteCode) : null;
    const r = role === 'MERCHANT' ? 'MERCHANT' : 'USER';
    const id = db.nextId('users');
    const user = {
      id, username, password: pwd.hashPassword(password), nickname: nickname || username, phone: phone || null,
      email: `${username}@fresh.local`, avatar: null, role: r, status: 1,
      points: 0, growth: 0, memberLevelId: 1, createdAt: Date.now(), revokedAt: null
    };
    db.state.users.push(user);
    if (r === 'MERCHANT') {
      db.state.merchants.push({
        id: db.nextId('merchants'), userId: id, shopName: shopName || `${user.nickname}的店铺`, logo: '🏪',
        description: '', contactName: user.nickname, contactPhone: phone || null, address: '',
        coldChainCertified: 0, auditStatus: 'PENDING', auditRemark: null,
        latitude: null, longitude: null, deliveryRadiusKm: 10, halfHourEnabled: 0,
        businessStart: '09:00', businessEnd: '20:00', commissionRate: 0.05,
        fund: { balance: 0, frozenBalance: 0, totalSettled: 0, totalCommission: 0, totalWithdrawn: 0 },
        createdAt: Date.now(), updatedAt: Date.now()
      });
    }
    if (inviterId) IV.bind(inviterId, id, inviteCode);
    grantNewbieCoupons(id);
    db.save();
    ctx.ok(id);
  });

  /* 密码登录 */
  app.post('/api/auth/login', (ctx) => {
    const { username, password } = ctx.body;
    let u = db.state.users.find((x) => x.username === username);
    // 手机号 + 密码登录：验证码登录自动注册的账号用户名为 sms_手机号，
    // 用户无须记忆系统用户名，直接用手机号即可登录
    if (!u && /^1[3-9]\d{9}$/.test(username || '')) {
      u = db.state.users.find((x) => x.phone === username);
    }
    if (!u || !pwd.verifyPassword(password, u.password)) throw biz('用户名或密码错误');
    if (u.status === 0) throw biz('账号已被禁用，请联系平台');
    if (u.status === 2) throw biz('该账号已注销，请使用其他账号');
    replyWithToken(ctx, u);
  });

  /* 当前用户 */
  app.get('/api/auth/profile', (ctx) => {
    ctx.ok(D.userVO(ctx.requireUser()));
  });

  /* 登出（吊销全部在飞令牌） */
  app.post('/api/auth/logout', (ctx) => {
    const u = ctx.requireUser();
    u.revokedAt = Date.now();
    db.save();
    ctx.clearAuthCookie();
    ctx.ok(null);
  });

  /* 图形验证码 */
  app.get('/api/auth/captcha', (ctx) => {
    let code = '';
    for (let i = 0; i < 4; i++) code += CAPTCHA_CHARS[Math.floor(Math.random() * CAPTCHA_CHARS.length)];
    const key = U.randHex(16);
    db.state.captchas.push({ key, code, expireAt: Date.now() + 3 * 60e3 });
    ctx.ok({ key, image: captchaSvg(code) });
  });

  /* 短信通道策略（前端据此决定是否展示图形码；不含任何凭证） */
  app.get('/api/auth/sms/config', (ctx) => {
    const provider = CLOUD.enabled() ? 'cloud' : 'mock';
    ctx.ok({
      provider,
      mock: provider === 'mock',
      captchaRequired: provider !== 'mock'
    });
  });

  /* 发送短信验证码（mock 回显；cloud 走真实 OTP，不下发验证码） */
  app.post('/api/auth/sms/send', async (ctx) => {
    const { phone, scene, userId } = ctx.body;
    if (!SMS_SCENES.includes(scene)) throw biz('不支持的验证码场景');
    let target = phone;
    if (scene === 'RESET' && userId) {
      const u = db.state.users.find((x) => x.id === Number(userId));
      if (!u) throw biz('账号不存在');
      target = u.phone;
    }
    // CHANGE 场景（登录态修改密码）兜底：userVO 返回的是脱敏手机号（183****9164），前端回传必然
    // 挂格式校验。验证码必须发往当前账号绑定手机号，直接以登录态解析，同时杜绝发往任意手机号
    if (!validPhone(target) && scene === 'CHANGE' && ctx.user) target = ctx.user.phone;
    if (!validPhone(target)) throw biz('手机号格式不正确');
    // RESET 场景在发码时即校验已注册，避免用户走完验证码流程后才在提交步报「未注册」
    if (scene === 'RESET' && !db.state.users.some((x) => x.phone === target && x.status === 1)) {
      throw biz('该手机号未注册');
    }
    if (!CLOUD.enabled() && (scene === 'LOGIN' || scene === 'RESET')) rejectPrivilegedSms(target);
    if (CLOUD.enabled()) {
      // 真实短信：公共场景强制图形码 + 手机号频控，防撞库/短信轰炸
      if (scene === 'LOGIN' || scene === 'RESET') {
        if (!verifyCaptcha(ctx.body.captchaKey, ctx.body.captchaCode)) {
          throw biz('图形验证码错误，请重新输入');
        }
      }
      const reject = acquireSmsQuota(target);
      if (reject) throw biz(reject);
      let sent;
      try {
        sent = await CLOUD.send(target);
      } catch (e) {
        console.warn('[sms] cloud send failed:', e.message);
        throw biz('短信发送失败，请稍后重试');
      }
      db.state.smsCodes = db.state.smsCodes.filter((r) => !(r.phone === target && r.scene === scene));
      db.state.smsCodes.push({
        phone: target, scene, verificationId: sent.verificationId, verifiedAt: null,
        wrong: 0, expireAt: Date.now() + (sent.expiresIn || 300) * 1000
      });
      db.save();
      ctx.ok({ mock: false, expireSeconds: sent.expiresIn || 300, phone: U.maskPhone(target) });
      return;
    }
    const code = U.randDigits(6);
    db.state.smsCodes = db.state.smsCodes.filter((r) => !(r.phone === target && r.scene === scene));
    db.state.smsCodes.push({ phone: target, scene, code, wrong: 0, expireAt: Date.now() + 5 * 60e3 });
    db.save();
    ctx.ok({ mock: true, expireSeconds: 300, phone: U.maskPhone(target), code });
  });

  /* 邮箱通道策略；未配置真实 SMTP 时前端隐藏邮箱登录 */
  app.get('/api/auth/email/config', (ctx) => {
    const enabled = EMAIL.enabled();
    ctx.ok({ provider: enabled ? 'smtp' : 'mock', mock: !enabled, enabled, captchaRequired: enabled });
  });

  /* 发送邮箱验证码；收件人可为任意邮箱域，发件使用 EMAIL_SMTP_* 配置 */
  app.post('/api/auth/email/send', async (ctx) => {
    const email = normalizeEmail(ctx.body.email);
    const scene = String(ctx.body.scene || 'LOGIN').trim().toUpperCase();
    if (!EMAIL_SCENES.includes(scene)) throw biz('不支持的邮箱验证码场景');
    if (!validEmail(email)) throw biz('邮箱格式不正确');
    if (!EMAIL.enabled()) throw biz('邮箱通道未配置，暂不可用');
    if (scene === 'LOGIN' && !verifyCaptcha(ctx.body.captchaKey, ctx.body.captchaCode)) {
      throw biz('图形验证码错误，请重新输入');
    }
    const reject = acquireEmailQuota(email);
    if (reject) throw biz(reject);
    const code = U.randDigits(6);
    if (!Array.isArray(db.state.emailCodes)) db.state.emailCodes = [];
    db.state.emailCodes = db.state.emailCodes.filter((r) => !(r.email === email && r.scene === scene));
    db.state.emailCodes.push({ email, scene, code, wrong: 0, expireAt: Date.now() + 5 * 60e3 });
    db.save();
    try {
      await EMAIL.send(email, '【鲜达生鲜】邮箱验证码',
        `您的验证码是 ${code}，5 分钟内有效。如非本人操作，请忽略本邮件。`);
    } catch (e) {
      console.warn('[email] send failed:', e.message);
      throw biz('邮件发送失败，请稍后重试');
    }
    ctx.ok({ mock: false, expireSeconds: 300, email: maskEmail(email) });
  });

  /* 邮箱验证码登录：已绑定邮箱的消费者直接登录；未注册邮箱验证后自动注册 */
  app.post('/api/auth/email/login', async (ctx) => {
    const email = normalizeEmail(ctx.body.email);
    if (!validEmail(email)) throw biz('邮箱格式不正确');
    const owners = db.state.users.filter((u) => u.email && normalizeEmail(u.email) === email);
    if (!owners.length) {
      await consumeEmailCode(email, 'LOGIN', ctx.body.code);
      const username = emailUsername(email);
      const user = {
        id: db.nextId('users'), username, password: pwd.hashPassword(U.randDigits(10)),
        nickname: '邮箱用户', phone: null, email, avatar: null, role: 'USER', status: 1,
        points: 0, growth: 0, memberLevelId: 1, createdAt: Date.now(), revokedAt: null
      };
      db.state.users.push(user);
      grantNewbieCoupons(user.id);
      db.save();
      replyWithToken(ctx, user, { registered: true, generatedUsername: username });
      return;
    }
    const users = owners.filter((u) => u.role === 'USER');
    if (!users.length) throw biz('该邮箱账号暂不支持验证码登录，请使用密码登录');
    if (users.length > 1) throw biz('该邮箱关联多个账号，请使用密码登录');
    if (users[0].status !== 1) throw biz('账号已被禁用或注销');
    await consumeEmailCode(email, 'LOGIN', ctx.body.code);
    replyWithToken(ctx, users[0]);
  });

  /* 绑定/更换邮箱（登录态；验证码发往待绑定邮箱，邮箱唯一） */
  app.post('/api/auth/email/bind', async (ctx) => {
    const u = ctx.requireUser();
    const email = normalizeEmail(ctx.body.email);
    if (!validEmail(email)) throw biz('邮箱格式不正确');
    if (u.email === email) throw biz('该邮箱已是当前账号绑定邮箱');
    if (db.state.users.some((x) => x.id !== u.id && x.email && normalizeEmail(x.email) === email)) {
      throw biz('该邮箱已被其他账号绑定');
    }
    await consumeEmailCode(email, 'BIND', ctx.body.code);
    u.email = email;
    db.save();
    ctx.ok({ bound: true, email: maskEmail(email) });
  });

  /* 验证码登录 */
  app.post('/api/auth/sms/login', async (ctx) => {
    const { phone, code } = ctx.body;
    if (!validPhone(phone)) throw biz('手机号格式不正确');
    const users = db.state.users.filter((u) => u.phone === phone && u.status === 1);
    if (users.length && !CLOUD.enabled()) rejectPrivilegedSms(phone);
    if (!users.length) {
      // 未注册手机号：自动注册
      await consumeSmsCode(phone, 'LOGIN', code);
      const id = db.nextId('users');
      const username = `sms_${phone}`;
      const user = {
        id, username, password: pwd.hashPassword(U.randDigits(10)), nickname: `用户${phone.slice(-4)}`, phone,
        email: `${username}@fresh.local`, avatar: null, role: 'USER', status: 1,
        points: 0, growth: 0, memberLevelId: 1, createdAt: Date.now(), revokedAt: null
      };
      db.state.users.push(user);
      grantNewbieCoupons(user.id);
      db.save();
      replyWithToken(ctx, user, { registered: true, generatedUsername: username });
      return;
    }
    if (users.length > 1) {
      // 多账号同号：先校验但不消费（云端验码结果会缓存），转到 confirm 再消费
      await consumeSmsCode(phone, 'LOGIN', code, { consume: false });
      ctx.ok({
        needSelect: true,
        candidates: users.map((u) => ({ id: u.id, username: u.username, nickname: u.nickname, role: u.role }))
      });
      return;
    }
    await consumeSmsCode(phone, 'LOGIN', code);
    replyWithToken(ctx, users[0]);
  });

  /* 多账号确认登录 */
  app.post('/api/auth/sms/login/confirm', async (ctx) => {
    const { phone, code, userId } = ctx.body;
    await consumeSmsCode(phone, 'LOGIN', code);
    const u = db.state.users.find((x) => x.id === Number(userId));
    if (!u || u.phone !== phone) throw biz('账号与手机号不匹配');
    if (!CLOUD.enabled()) rejectPrivilegedSms(phone);
    replyWithToken(ctx, u);
  });

  /* 验证码找回密码 */
  app.post('/api/auth/sms/reset', async (ctx) => {
    const { phone, code, newPassword } = ctx.body;
    if (!newPassword || newPassword.length < 6 || newPassword.length > 20) throw biz('新密码长度须为 6-20 位');
    const users = db.state.users.filter((u) => u.phone === phone && u.status === 1);
    if (!users.length) throw biz('该手机号未注册');
    if (!CLOUD.enabled()) rejectPrivilegedSms(phone);
    if (users.length > 1) {
      await consumeSmsCode(phone, 'RESET', code, { consume: false });
      ctx.ok({ needSelect: true, candidates: users.map((u) => ({ id: u.id, username: u.username, nickname: u.nickname, role: u.role })) });
      return;
    }
    await consumeSmsCode(phone, 'RESET', code);
    if (pwd.isHashed(users[0].password) && pwd.verifyPassword(newPassword, users[0].password)) {
      throw biz('新密码不能与旧密码相同');
    }
    if (!pwd.isHashed(users[0].password) && users[0].password === newPassword) {
      throw biz('新密码不能与旧密码相同');
    }
    users[0].password = pwd.hashPassword(newPassword);
    users[0].revokedAt = Date.now();
    db.save();
    ctx.ok({ reset: true });
  });

  app.post('/api/auth/sms/reset/confirm', async (ctx) => {
    const { phone, code, userId, newPassword } = ctx.body;
    if (!newPassword || newPassword.length < 6 || newPassword.length > 20) throw biz('新密码长度须为 6-20 位');
    await consumeSmsCode(phone, 'RESET', code);
    let u;
    if (userId) {
      u = db.state.users.find((x) => x.id === Number(userId));
      if (!u || u.phone !== phone) throw biz('账号与手机号不匹配');
    } else {
      const list = db.state.users.filter((x) => x.phone === phone && x.status === 1);
      if (list.length !== 1) throw biz('账号与手机号不匹配');
      u = list[0];
    }
    if (!CLOUD.enabled()) rejectPrivilegedSms(phone);
    if (pwd.isHashed(u.password) && pwd.verifyPassword(newPassword, u.password)) {
      throw biz('新密码不能与旧密码相同');
    }
    if (!pwd.isHashed(u.password) && u.password === newPassword) {
      throw biz('新密码不能与旧密码相同');
    }
    u.password = pwd.hashPassword(newPassword);
    u.revokedAt = Date.now();
    db.save();
    ctx.ok({ reset: true });
  });

  /* 修改密码（需登录） */
  app.post('/api/auth/sms/change', async (ctx) => {
    const u = ctx.requireUser();
    const { code, newPassword } = ctx.body;
    if (!newPassword || newPassword.length < 6 || newPassword.length > 20) throw biz('新密码长度须为 6-20 位');
    if (!u.phone) throw biz('当前账号未绑定手机号');
    await consumeSmsCode(u.phone, 'CHANGE', code);
    if (pwd.isHashed(u.password) && pwd.verifyPassword(newPassword, u.password)) throw biz('新密码不能与旧密码相同');
    if (!pwd.isHashed(u.password) && u.password === newPassword) throw biz('新密码不能与旧密码相同');
    u.password = pwd.hashPassword(newPassword);
    u.revokedAt = Date.now();
    db.save();
    ctx.ok({ changed: true });
  });

  /* 绑定 / 换绑手机号 */
  app.post('/api/auth/phone/bind', async (ctx) => {
    const u = ctx.requireUser();
    const { phone, code } = ctx.body;
    if (!validPhone(phone)) throw biz('手机号格式不正确');
    if (phone === u.phone) throw biz('新手机号不能与当前绑定手机号相同');
    if (db.state.users.some((x) => x.phone === phone && x.id !== u.id && x.status === 1)) throw biz('该手机号已被其他账号绑定');
    await consumeSmsCode(phone, 'BIND', code);
    const oldPhone = u.phone;
    u.phone = phone;
    // 自动生成的用户名跟随新手机号，避免「登录用户名」显示过期号码并误导登录凭证
    if (u.username === 'sms_' + oldPhone && !db.state.users.some((x) => x.username === 'sms_' + phone && x.id !== u.id)) {
      u.username = 'sms_' + phone;
    }
    db.save();
    ctx.ok({ bound: true, phone: U.maskPhone(phone) });
  });

  /* 注销账号 */
  app.post('/api/auth/deactivate', async (ctx) => {
    const u = ctx.requireUser();
    const { password } = ctx.body;
    // 凭证二选一：登录密码，或「登录密码」卡片发出的 CHANGE 短信验证码——
    // 验证码注册账号的初始密码是随机的，若只认密码则此类账号永远无法注销（死胡同）
    const byPwd = !!password && pwd.verifyPassword(password, u.password);
    let bySms = false;
    if (!byPwd && password && u.phone) {
      try { await consumeSmsCode(u.phone, 'CHANGE', password); bySms = true; } catch (e) { bySms = false; }
    }
    if (!byPwd && !bySms) throw biz('密码或短信验证码不正确，无法注销账号');
    const active = db.state.orders.some((o) => o.userId === u.id && ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED'].includes(o.status));
    if (active) throw biz('有进行中的订单，暂无法注销账号');
    u.status = 2;
    u.phone = null;
    u.email = null;
    u.avatar = null;
    u.username = `del_${u.id}_${U.randCode(6)}`;
    u.nickname = '已注销用户';
    u.points = 0;
    u.growth = 0;
    u.memberLevelId = 1;
    u.revokedAt = Date.now();
    const m = db.state.merchants.find((x) => x.userId === u.id);
    if (m) m.auditStatus = 'DISABLED';
    db.save();
    ctx.ok(null);
  });
};
