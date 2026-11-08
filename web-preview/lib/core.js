'use strict';
/** 请求上下文 / 统一响应 / 路由匹配 / 鉴权 */
const jwt = require('./jwt');
const db = require('./store');
const { toBool } = require('./util');

class HttpError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const biz = (msg) => new HttpError(200, 500, msg);       // 业务失败：HTTP 200 + code 500
const unauth = (msg = '未登录或登录已过期') => new HttpError(401, 401, msg);
const forbidden = (msg = '无权执行该操作') => new HttpError(403, 403, msg);  // 权限不足：HTTP 403 + code 403（与后端 RoleInterceptor.ForbiddenException 对齐）

function send(res, status, obj, extraHeaders) {
  const body = JSON.stringify(obj);
  const headers = {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store'
  };
  if (extraHeaders) Object.assign(headers, extraHeaders);
  res.writeHead(status, headers);
  res.end(body);
}

class Ctx {
  constructor(req, res, params, query, body) {
    this.req = req;
    this.res = res;
    this.params = params || {};
    this.query = query || {};
    this.body = body || {};
    this._user = null;
    this._userResolved = false;
    this._authCookie = null; // 待下发的 Set-Cookie（登录种 cookie / 登出清除）
  }

  /**
   * 解析 JWT（白名单接口也可携带，用于个性化推荐）。
   * 发布平台的分享网关会向每个请求注入自己的 Authorization 头，并可能改写 Cookie，
   * 因此不能简单按优先级取第一个来源——穷举全部来源逐个验签，取第一个有效载荷：
   *   1) Authorization: Bearer <token>（本地/直连）
   *   2) X-Auth-Token: <token>（自定义头，可穿透网关）
   *   3) Cookie: token=<jwt>（同源自动携带）
   *   4) ?token=<jwt> 查询参数（API 客户端兜底）
   */
  get user() {
    if (!this._userResolved) {
      this._userResolved = true;
      const h = this.req.headers;
      const candidates = [];
      const auth = h.authorization || '';
      if (auth.startsWith('Bearer ')) candidates.push(auth.slice(7).trim());
      if (h['x-auth-token']) candidates.push(String(h['x-auth-token']).replace(/^Bearer\s+/i, '').trim());
      if (h.cookie) {
        const m = /(?:^|;\s*)token=([^;]+)/.exec(h.cookie);
        if (m) candidates.push(decodeURIComponent(m[1]));
      }
      if (this.query.token) candidates.push(String(this.query.token));
      for (const token of candidates) {
        const payload = token ? jwt.verify(token) : null;
        if (!payload) continue; // 验不过（如网关注入的令牌）→ 尝试下一个来源
        const u = db.state.users.find((x) => x.id === payload.userId);
        // 用户不存在 / 已禁用 / 已注销 / 令牌已被吊销 → 视为未登录
        if (u && u.status === 1 && !(u.revokedAt && payload.iatMs < u.revokedAt)) {
          this._user = u;
        }
        break; // 已验签的令牌即终止，避免多来源相互覆盖
      }
    }
    return this._user;
  }

  /** 登录成功后种下 HttpOnly 登录 Cookie（与 JWT 同为 24h） */
  setAuthCookie(token) {
    this._authCookie = `token=${encodeURIComponent(token)}; Path=/; Max-Age=86400; HttpOnly; SameSite=Lax`;
  }

  /** 登出 / 吊销时清除登录 Cookie */
  clearAuthCookie() {
    this._authCookie = 'token=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax';
  }

  ok(data) {
    send(this.res, 200, { code: 200, message: 'success', data: data === undefined ? null : data },
      this._authCookie ? { 'Set-Cookie': this._authCookie } : null);
  }

  fail(msg) {
    send(this.res, 200, { code: 500, message: msg, data: null });
  }

  requireUser() {
    const u = this.user;
    if (!u) throw unauth();
    return u;
  }

  requireRole(...roles) {
    const u = this.requireUser();
    if (!roles.includes(u.role)) throw forbidden('无权执行该操作');
    return u;
  }

  /** 解析当前商家（须已入驻且审核通过） */
  requireMerchant() {
    const u = this.requireRole('MERCHANT');
    const m = db.state.merchants.find((x) => x.userId === u.id);
    if (!m || m.auditStatus !== 'APPROVED') throw forbidden('商家店铺尚未通过平台审核，暂无法使用商家中心');
    return m;
  }

  q(name, dft) {
    const v = this.query[name];
    return v === undefined || v === '' ? dft : v;
  }

  qBool(name) {
    return toBool(this.query[name]);
  }
}

/* ---------------- 路由 ---------------- */

function matchPath(pattern, pathname) {
  const p = pattern.split('/');
  const s = pathname.split('/');
  if (p.length !== s.length) return null;
  const params = {};
  for (let i = 0; i < p.length; i++) {
    if (p[i].startsWith(':')) {
      params[p[i].slice(1)] = decodeURIComponent(s[i]);
    } else if (p[i] !== s[i]) {
      return null;
    }
  }
  return params;
}

class App {
  constructor() {
    this.routes = [];
  }
  add(method, pattern, handler) {
    this.routes.push({ method, pattern, handler });
    return this;
  }
  get(p, h) { return this.add('GET', p, h); }
  post(p, h) { return this.add('POST', p, h); }
  put(p, h) { return this.add('PUT', p, h); }
  delete(p, h) { return this.add('DELETE', p, h); }

  match(method, pathname) {
    const cands = [];
    for (const r of this.routes) {
      if (r.method !== method) continue;
      const params = matchPath(r.pattern, pathname);
      if (params) {
        // 静态段较多的模式优先（如 /products/hot 优先于 /products/:id）
        const staticSegs = r.pattern.split('/').filter((s) => s && !s.startsWith(':')).length;
        cands.push({ r, params, score: staticSegs });
      }
    }
    if (!cands.length) return null;
    cands.sort((a, b) => b.score - a.score);
    return cands[0];
  }
}

/* ---------------- 公开路径白名单（与后端 JwtInterceptor 一致） ---------------- */
const PUBLIC_PATTERNS = [
  'POST /api/auth/register', 'POST /api/auth/login', 'GET /api/auth/captcha',
  'GET /api/auth/sms/config',
  'POST /api/auth/sms/send', 'POST /api/auth/sms/login', 'POST /api/auth/sms/login/confirm',
  'POST /api/auth/sms/reset', 'POST /api/auth/sms/reset/confirm',
  'GET /api/auth/email/config',
  'POST /api/auth/email/send', 'POST /api/auth/email/login',
  'GET /api/categories',
  'GET /api/products', 'GET /api/products/hot', 'GET /api/products/recommend',
  'GET /api/products/:id', 'GET /api/products/search-suggest',
  'GET /api/products/:id/cold-chain',
  'GET /api/reviews/product/:productId',
  'GET /api/config/freight', 'GET /api/config/amap', 'GET /api/delivery-zones',
  'GET /api/seckills', 'GET /api/seckills/:id', 'GET /api/seckills/solar-term',
  'GET /api/presales', 'GET /api/presales/:id',
  'GET /api/blind-boxes', 'GET /api/blind-boxes/:id',
  'POST /api/behaviors',           // 后端语义：未登录静默忽略
  'GET /api/public/promo-qr',      // 宣传页页尾二维码图片（公开分享页使用，商家在后台上传）
  'GET /api/public/promo-img',     // 宣传页自定义图片（首屏主视觉 / 品类格，商家在后台上传）
  'GET /api/public/promo-shops',   // 品牌馆商家列表（商城首页「品牌故事」楼层使用）
  'GET /api/public/shops/:id/hours', // 到店营业时段查询（公开只读，对齐 Java WebMvcConfig 白名单）
  'POST /api/internal/alerts/dispatch',
  'GET /api/payments/alipay/return',   // 支付宝同步回跳：浏览器跳回来，无令牌；入账仍以网关验签查询为准
  'GET /api/delivery/:orderNo/report-info', // 骑手端上报页：订单级 HMAC 令牌即凭证，无账号体系
  'POST /api/delivery/:orderNo/report',
  'POST /api/cold-chain/report',       // 车载探针/骑手端温度上报，同上按令牌放行
  'GET /api/system/diag'            // 运行状态与落盘健康度（不含业务数据，供线上排障）
];

function isPublic(method, pathname) {
  for (const pat of PUBLIC_PATTERNS) {
    const [m, p] = pat.split(' ');
    if (m !== method) continue;
    if (!p.includes(':') && p === pathname) return true;
    if (matchPath(p, pathname)) return true;
  }
  return false;
}

/* ---------------- 写接口频控（对齐后端 WriteRateLimitInterceptor） ---------------- */
const WRITE_LIMIT = Math.max(1, parseInt(process.env.WRITE_RATE_LIMIT || '120', 10) || 120);
const WRITE_WINDOW_MS = Math.max(1000, parseInt(process.env.WRITE_RATE_WINDOW_MS || '60000', 10) || 60000);
/**
 * 结算链路独立额度（与 Java WriteRateLimitInterceptor.SETTLE_* 同口径）：
 * 建单 + 建支付单是一次业务动作的两笔写，若都计入全局 120 桶，压力场景下第 121 笔会落在
 * 「支付单创建」上，出现「订单已成、支付单没成」。这里单独计数，互不挤占，但仍有上限。
 */
const SETTLE_LIMIT = Math.max(1, parseInt(process.env.SETTLE_RATE_LIMIT || '40', 10) || 40);
const SETTLE_WINDOW_MS = Math.max(1000, parseInt(process.env.SETTLE_RATE_WINDOW_MS || '60000', 10) || 60000);
const SETTLE_PATHS = new Set(['/api/orders', '/api/payments/create', '/api/payments/group/create']);
const WRITE_METHODS = new Set(['POST', 'PUT', 'DELETE', 'PATCH']);
/** 高频或令牌式写路径豁免（与 Java WriteRateLimitInterceptor.EXEMPT 同口径） */
const WRITE_EXEMPT = new Set(['/api/behaviors', '/api/cold-chain/report', '/api/payments/alipay/notify']);
const WRITE_HITS = new Map();
const SETTLE_HITS = new Map();

/**
 * 频控维度：登录用户优先，否则按客户端 IP。
 * 只有显式 `TRUST_PROXY=1` 才读 `X-Forwarded-For` 第一跳——直连部署下该头可被伪造，
 * 不设开关时一律用 socket 地址，防止换头换桶绕过频控。反代部署（WorkBuddy/EdgeOne）再开启。
 */
function writeSubject(req, user) {
  if (user && user.id != null) return 'u' + user.id;
  const trustProxy = process.env.TRUST_PROXY === '1';
  const xff = trustProxy
    ? String((req.headers && req.headers['x-forwarded-for']) || '').split(',')[0].trim()
    : '';
  const ip = xff || (req.socket && req.socket.remoteAddress) || 'unknown';
  return 'ip' + ip;
}

/**
 * 滑动窗口计数：命中上限返回 true（调用方直接 429），否则记一次并返回 false。
 * 匿名 IP 维度可能无限增长：只清理窗口已空的 key，不误删活跃 key。
 */
function overLimit(map, key, limit, windowMs, now) {
  const arr = map.get(key) || [];
  while (arr.length && now - arr[0] > windowMs) arr.shift();
  if (arr.length >= limit) return true;
  arr.push(now);
  map.set(key, arr);
  if (map.size > 20000) {
    for (const [k, v] of map) {
      if (!v.length || now - v[v.length - 1] > windowMs) map.delete(k);
    }
  }
  return false;
}

/**
 * 写接口频控：普通写默认 120 次 / 60 秒；结算链路（建单 / 建支付单 / 合单支付）走独立桶，
 * 默认 40 次 / 60 秒，不占全局额度也不被全局额度挤掉。
 * 豁免：multipart 上传（由各上传接口自校验体积/类型）、埋点、冷链上报、支付宝异步通知、
 * 内部告警、骑手上报页（订单级 HMAC 令牌即凭证）。
 * @returns {boolean} true 表示本次请求应直接返回 429
 */
function guardWrite(req, pathname, user, hasFiles) {
  const method = req.method === 'HEAD' ? 'GET' : req.method;
  if (!WRITE_METHODS.has(method)) return false;
  if (hasFiles) return false;
  const type = String((req.headers && req.headers['content-type']) || '').toLowerCase();
  if (type.startsWith('multipart/')) return false;
  if (WRITE_EXEMPT.has(pathname)) return false;
  if (pathname.startsWith('/api/internal/') || pathname.startsWith('/api/delivery/')) return false;
  const now = Date.now();
  const key = writeSubject(req, user);
  if (SETTLE_PATHS.has(pathname)) return overLimit(SETTLE_HITS, key, SETTLE_LIMIT, SETTLE_WINDOW_MS, now);
  return overLimit(WRITE_HITS, key, WRITE_LIMIT, WRITE_WINDOW_MS, now);
}

module.exports = { App, Ctx, HttpError, biz, unauth, send, isPublic, matchPath, guardWrite };
