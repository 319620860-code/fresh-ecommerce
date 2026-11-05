'use strict';
/**
 * 枚举限流（轻量滑动窗口，进程内）：
 * 仅作用于公开枚举类读端点（扫码 / 参数对比），按 IP+路径 限制 60 次/分钟，
 * 超出返回 HTTP 429。演示口径；生产应由网关层承担。
 */
const WINDOW_MS = parseInt(process.env.ENUM_RATE_WINDOW_MS || '60000', 10);
const LIMIT = parseInt(process.env.ENUM_RATE_LIMIT || '60', 10);
const LIMITED = new Set(['/api/products/scan', '/api/products/compare']);
const HITS = new Map();

function clientIp(req) {
  const fwd = req.headers['x-forwarded-for'];
  if (fwd) return String(fwd).split(',')[0].trim();
  return (req.socket && req.socket.remoteAddress) || 'unknown';
}

/** 返回 true 表示已超限（调用方应回 429） */
function hit(req, pathname) {
  if (!LIMITED.has(pathname)) return false;
  const key = clientIp(req) + '|' + pathname;
  const now = Date.now();
  let arr = HITS.get(key);
  if (!arr) {
    arr = [];
    HITS.set(key, arr);
  }
  while (arr.length && now - arr[0] > WINDOW_MS) arr.shift();
  if (arr.length >= LIMIT) return true;
  arr.push(now);
  return false;
}

module.exports = { hit, LIMITED, LIMIT, WINDOW_MS };
