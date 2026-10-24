'use strict';
/** 极简 HS256 JWT（与后端 com.fresh.common.JwtUtils 的 claims 结构保持一致） */
const crypto = require('crypto');

const DEMO_SECRET = process.env.JWT_SECRET || 'fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod';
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

module.exports = { sign, verify, EXPIRATION };
