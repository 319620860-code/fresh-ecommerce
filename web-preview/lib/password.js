'use strict';
/**
 * 密码哈希（scrypt，Node 内置，无第三方依赖，零成本落地）。
 * 存储格式：scrypt$<saltHex>$<hashHex>
 *  - 注册 / 改密 / 重置后落库的是哈希值，明文永不写盘、不进导出。
 *  - verifyPassword 同时兼容历史明文（迁移前存量），以便平滑切换。
 */
const crypto = require('crypto');

const KEYLEN = 64;
const SCRYPT_PARAMS = { N: 16384, r: 8, p: 1, maxmem: 64 * 1024 * 1024 };

function hashPassword(plain) {
  const salt = crypto.randomBytes(16);
  const derived = crypto.scryptSync(String(plain), salt, KEYLEN, SCRYPT_PARAMS);
  return `scrypt$${salt.toString('hex')}$${derived.toString('hex')}`;
}

function verifyPassword(plain, stored) {
  if (!stored) return false;
  if (typeof stored === 'string' && stored.startsWith('scrypt$')) {
    const parts = stored.split('$');
    if (parts.length !== 3) return false;
    let salt, expected;
    try {
      salt = Buffer.from(parts[1], 'hex');
      expected = Buffer.from(parts[2], 'hex');
    } catch (e) {
      return false;
    }
    let derived;
    try {
      derived = crypto.scryptSync(String(plain), salt, KEYLEN, SCRYPT_PARAMS);
    } catch (e) {
      return false;
    }
    if (derived.length !== expected.length) return false;
    return crypto.timingSafeEqual(derived, expected);
  }
  // 兼容迁移前的明文存储
  return stored === String(plain);
}

function isHashed(pw) {
  return typeof pw === 'string' && pw.startsWith('scrypt$');
}

module.exports = { hashPassword, verifyPassword, isHashed, KEYLEN };
