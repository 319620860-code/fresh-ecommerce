'use strict';
/** 通用工具：时间（UTC+8）、金额、ID、随机码、分页 */

const DAY = 86400000;

function pad(n, w = 2) {
  return String(n).padStart(w, '0');
}

/** 服务器可能运行在 UTC 时区，统一按 Asia/Shanghai (UTC+8) 格式化 */
function shift8(d) {
  const t = d instanceof Date ? d.getTime() : Number(d);
  return new Date(t + 8 * 3600 * 1000);
}

function fmt(d) {
  const t = shift8(d);
  return `${t.getUTCFullYear()}-${pad(t.getUTCMonth() + 1)}-${pad(t.getUTCDate())} ${pad(t.getUTCHours())}:${pad(t.getUTCMinutes())}:${pad(t.getUTCSeconds())}`;
}

function fmtDate(d) {
  const t = shift8(d);
  return `${t.getUTCFullYear()}-${pad(t.getUTCMonth() + 1)}-${pad(t.getUTCDate())}`;
}

function fmtClock(d) {
  const t = shift8(d);
  return `${pad(t.getUTCHours())}:${pad(t.getUTCMinutes())}`;
}

/** 'MM-dd'，用于图表类接口 */
function fmtMD(d) {
  const t = shift8(d);
  return `${pad(t.getUTCMonth() + 1)}-${pad(t.getUTCDate())}`;
}

function round2(n) {
  // 先消除二进制浮点噪声（如 37.904999999999995 → 37.905），再四舍五入到分
  const clean = Number((Number(n) || 0).toPrecision(12));
  return Math.round(clean * 100) / 100;
}

/** 确定性伪随机（mulberry32），保证种子数据可复现 */
function mulberry32(seed) {
  let a = seed >>> 0;
  return function () {
    a |= 0;
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const CODE_CHARS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

function randCode(n, rng = Math.random) {
  let s = '';
  for (let i = 0; i < n; i++) s += CODE_CHARS[Math.floor(rng() * CODE_CHARS.length)];
  return s;
}

function randDigits(n, rng = Math.random) {
  let s = '';
  for (let i = 0; i < n; i++) s += Math.floor(rng() * 10);
  return s;
}

function randHex(n) {
  let s = '';
  for (let i = 0; i < n; i++) s += Math.floor(Math.random() * 16).toString(16);
  return s;
}

/** 当天 00:00（UTC+8 口径的毫秒偏移量，直接参与毫秒运算） */
function startOfDayOffset(d = new Date()) {
  const ms = d instanceof Date ? d.getTime() : Number(d);
  const t = shift8(ms);
  return ms - (t.getUTCHours() * 3600 + t.getUTCMinutes() * 60 + t.getUTCSeconds()) * 1000 - t.getUTCMilliseconds();
}

function daysAgo(n, from = Date.now()) {
  return from - n * DAY;
}

function daysAfter(n, from = Date.now()) {
  return from + n * DAY;
}

/** MyBatis-Plus Page 结构 */
function page(arr, pageNo = 1, size = 10) {
  const p = Math.max(1, parseInt(pageNo, 10) || 1);
  // 与 Java 端 PaginationInnerInterceptor.maxLimit=100 对齐，避免 ?size=99999 拉出超大响应
  const s = Math.min(100, Math.max(1, parseInt(size, 10) || 10));
  const total = arr.length;
  const pages = Math.max(1, Math.ceil(total / s));
  // 不把越界页夹回末页：current 回传调用方请求的真实页号，超页返回空数组。
  // 夹取会让前端「翻到第 99 页却看到第 2 页的数据」，分页器与内容对不上。
  const current = p;
  const records = p > pages ? [] : arr.slice((current - 1) * s, current * s);
  return { records, total, size: s, current, pages };
}

/**  Haversine 距离（km） */
function distanceKm(lat1, lon1, lat2, lon2) {
  const toRad = (x) => (x * Math.PI) / 180;
  const R = 6371;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return round2(2 * R * Math.asin(Math.sqrt(a)));
}

function maskPhone(phone) {
  if (!phone || phone.length < 7) return phone || '';
  return phone.slice(0, 3) + '****' + phone.slice(-4);
}

/** 收货人姓名：留首字，其余每字一个 *（最多 2 个），与 Java PrivacyMask.maskName 逐字对齐 */
function maskName(name) {
  if (!name) return '';
  const s = String(name).trim();
  if (s.length <= 1) return s;
  return s.charAt(0) + '*'.repeat(Math.min(2, s.length - 1));
}

/** 地址：只到区县（含首个区/县），识别不到时取前 10 字，末尾统一 ***（对齐 Java PrivacyMask.maskAddress） */
function maskAddress(address) {
  if (!address) return '';
  const s = String(address).trim();
  let end = -1;
  for (let i = 0; i < s.length; i++) {
    if (s.charAt(i) === '区' || s.charAt(i) === '县') { end = i + 1; break; }
  }
  if (end <= 0) end = Math.min(10, s.length);
  return s.slice(0, end) + '***';
}

function maskNickname(name) {
  if (!name) return '';
  if (name.length <= 1) return name;
  if (name.length === 2) return name[0] + '*';
  return name[0] + '*'.repeat(name.length - 2) + name[name.length - 1];
}

function clamp(n, min, max) {
  return Math.min(max, Math.max(min, n));
}

function toInt(v, dft = 0) {
  const n = parseInt(v, 10);
  return Number.isNaN(n) ? dft : n;
}

/** 小数数量（1.5 / "1.5"）不可静默截断成整数，调用方应直接拒绝 */
function isFractionalNumber(v) {
  if (typeof v === 'number') return !Number.isInteger(v);
  if (typeof v === 'string') return /^-?\d+\.\d+$/.test(v.trim());
  return false;
}

function toNum(v, dft = 0) {
  const n = Number(v);
  return Number.isNaN(n) ? dft : n;
}

/** 宽松布尔：1/'1'/true/'true' → true */
function toBool(v) {
  if (v === true || v === 1) return true;
  if (typeof v === 'string') return v === '1' || v.toLowerCase() === 'true';
  return false;
}

/** 卡密码元表（Crockford Base32）：去掉易混的 I L O U，人工抄读不会认错 */
const CARD_ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const CARD_GROUPS = 4;
const CARD_GROUP_LEN = 4;

/** 生成 PREFIX-XXXX-XXXX-XXXX-XXXX 卡密：16 位码元 ≈ 80 bit 熵（与 Java generateCode 同格式） */
function cardCode(prefix) {
  let out = String(prefix || 'VIP');
  for (let g = 0; g < CARD_GROUPS; g++) {
    out += '-';
    for (let c = 0; c < CARD_GROUP_LEN; c++) {
      out += CARD_ALPHABET[Math.floor(Math.random() * CARD_ALPHABET.length)];
    }
  }
  return out;
}

/** 卡密输入归一化：大写、剔除非字母数字、按固定分组补回短横线；长度不符返回 ''
 *  码体不含 I L O U，但归一化不剔除它们——前缀可由运营自定义（VIP 就含 I），剔除会削短合法码 */
function cardCodeCanonical(input) {
  const cleaned = String(input || '').toUpperCase().replace(/[^0-9A-Z]/g, '');
  if (cleaned.length !== 3 + CARD_GROUPS * CARD_GROUP_LEN) return '';
  let out = cleaned.slice(0, 3);
  for (let g = 0; g < CARD_GROUPS; g++) {
    out += '-' + cleaned.slice(3 + g * CARD_GROUP_LEN, 3 + (g + 1) * CARD_GROUP_LEN);
  }
  return out;
}

module.exports = {
  DAY, fmt, fmtDate, fmtClock, fmtMD, round2, mulberry32, randCode, randDigits, randHex,
  startOfDayOffset, daysAgo, daysAfter, page, distanceKm, maskPhone, maskName, maskAddress, maskNickname,
  clamp, toInt, toNum, toBool, isFractionalNumber, shift8, pad, cardCode, cardCodeCanonical
};
