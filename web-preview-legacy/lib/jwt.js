'use strict';
/**
 * 极简 HS256 JWT（与后端 com.fresh.common.JwtUtils 的 claims 结构保持一致）。
 *
 * 安全约束（修复：已知硬编码密钥可被匿名伪造管理员令牌接管平台）：
 *  - 优先使用外部注入的强密钥 process.env.JWT_SECRET（长度 ≥ 16）。
 *  - 未注入时，生成一次性随机密钥并持久化到数据目录（与 state.json 同生命周期），
 *    既保证跨重启稳定，又绝不包含任何源码内硬编码常量 —— 攻击者无法预知。
 *  - 极端情况下（连数据目录都不可写）才退化为进程内一次性随机（重启即失效）。
 */
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

function resolveSecret() {
  if (process.env.JWT_SECRET && process.env.JWT_SECRET.length >= 16) {
    return process.env.JWT_SECRET;
  }
  const candidates = [
    process.env.STATE_DIR,
    path.join(__dirname, '..', '..', 'app-data'),
    path.join(__dirname, '..', 'data')
  ].filter(Boolean);
  for (const dir of candidates) {
    try {
      fs.mkdirSync(dir, { recursive: true });
      const f = path.join(dir, '.jwt-secret');
      if (fs.existsSync(f)) return fs.readFileSync(f, 'utf8').trim();
      const s = crypto.randomBytes(48).toString('hex');
      fs.writeFileSync(f, s, { mode: 0o600 });
      console.warn('[jwt] 未注入 JWT_SECRET，已生成并持久化一次性随机密钥（位于 ' + f + '）。生产环境建议显式注入强密钥。');
      return s;
    } catch (e) {
      // 尝试下一个候选目录
    }
  }
  console.warn('[jwt] 无任何可写目录，JWT_SECRET 退化为进程内一次性随机（重启失效）。');
  return crypto.randomBytes(48).toString('hex');
}

const DEMO_SECRET = resolveSecret();
const EXPIRATION = parseInt(process.env.JWT_EXPIRATION || '86400000', 10); // 24h

function b64url(buf) {
  return Buffer.from(buf).toString('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
}

function b64urlDecode(str) {
  str = str.replace(/-/g, '+').replace(/_/g, '/');
  while (str.length % 4) str += '=';
  return Buffer.from(str, 'base64');
}

function sign(payload) {
  const header = { alg: 'HS256', typ: 'JWT' };
  const now = Date.now();
  const body = {
    sub: payload.username,
    userId: payload.userId,
    role: payload.role,
    iatMs: now,
    iat: Math.floor(now / 1000),
    exp: Math.floor((now + EXPIRATION) / 1000)
  };
  const data = `${b64url(JSON.stringify(header))}.${b64url(JSON.stringify(body))}`;
  const sig = crypto.createHmac('sha256', DEMO_SECRET).update(data).digest('base64')
    .replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
  return `${data}.${sig}`;
}

function verify(token) {
  try {
    const parts = String(token || '').split('.');
    if (parts.length !== 3) return null;
    const data = `${parts[0]}.${parts[1]}`;
    const expect = crypto.createHmac('sha256', DEMO_SECRET).update(data).digest('base64')
      .replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
    if (expect !== parts[2]) return null;
    const body = JSON.parse(b64urlDecode(parts[1]).toString('utf8'));
    if (!body.exp || body.exp * 1000 < Date.now()) return null;
    return body;
  } catch {
    return null;
  }
}

/**
 * 设备上报令牌：给骑手端 H5 / 冷链温度探针这类「没有账号体系的外设」用。
 * HMAC(签名密钥, scope + ':' + orderNo) 截 20 位十六进制——服务端可重算校验，
 * 不落库、不下发密钥；泄露只影响单个订单的配送上报，且可重新发货覆盖。
 */
function deviceToken(scope, data) {
  return crypto.createHmac('sha256', DEMO_SECRET).update(scope + ':' + data).digest('hex').slice(0, 20);
}

function verifyDeviceToken(scope, data, token) {
  const expect = deviceToken(scope, data);
  const got = String(token || '');
  if (got.length !== expect.length) return false;
  try {
    return crypto.timingSafeEqual(Buffer.from(expect), Buffer.from(got));
  } catch (e) {
    return false;
  }
}

module.exports = { sign, verify, EXPIRATION, deviceToken, verifyDeviceToken };
