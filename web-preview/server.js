'use strict';
/**
 * 鲜达生鲜电商 · 全功能演示服务
 * - 托管 Vue3 SPA 构建产物（index.html / assets / products）
 * - 内置 Mock API（/api/**），零第三方依赖
 * - 数据为内存态 + JSON 持久化（data/state.json，PERSIST=0 可关闭）
 */
const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

// 平台侧没有部署环境变量配置面（云服务面板只有数据库/文件存储/身份认证/数据统计），
// 所以随包放一个 runtime.env 由这里读进来。已在环境里的同名变量优先，不被文件覆盖。
(function loadRuntimeEnv() {
  const file = path.join(__dirname, 'runtime.env');
  if (!fs.existsSync(file)) return;
  let injected = 0;
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const kv = /^\s*([A-Z][A-Z0-9_]*)\s*=\s*(.*?)\s*$/.exec(line);
    if (kv && process.env[kv[1]] === undefined && kv[2] !== '') {
      process.env[kv[1]] = kv[2];
      injected += 1;
    }
  }
  if (injected && process.env.QUIET !== '1') {
    console.log('[runtime-env] 已从 runtime.env 注入 ' + injected + ' 个配置项（只报数量，不报值）');
  }
})();

const { App, Ctx, HttpError, isPublic, guardWrite } = require('./lib/core');
const RL = require('./lib/rate-limit');

// BIND_PORT 供构建脚本（预渲染）在本地起临时端口；不设置 PORT 以跳过发布门禁
const PORT = parseInt(process.env.BIND_PORT || process.env.PORT || '3000', 10);
const ROOT = __dirname;

const app = new App();
require('./routes/auth')(app);
require('./routes/catalog')(app);
require('./routes/user')(app);
require('./routes/order')(app);
require('./routes/platform')(app);
require('./routes/activity')(app);
require('./routes/merchant')(app);
require('./routes/admin')(app);
require('./routes/ops')(app);
require('./routes/growth')(app);
require('./routes/ai')(app);
require('./routes/geo')(app);
require('./routes/blind-box')(app);
require('./routes/system')(app);
// 新版前端新增的运营洞察模块（竞品快照/风控事件/价格日志/数据质量/秒杀对账/运力风险）
require('./routes/insight')(app);

const MIME = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8', '.png': 'image/png', '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg', '.webp': 'image/webp', '.avif': 'image/avif',
  '.svg': 'image/svg+xml', '.ico': 'image/x-icon', '.woff': 'font/woff',
  '.woff2': 'font/woff2', '.ttf': 'font/ttf', '.map': 'application/json',
  '.txt': 'text/plain; charset=utf-8', '.eml': 'message/rfc822',
  '.pdf': 'application/pdf'
};

function safeJoin(base, rel) {
  // 用 path.relative 判断归属：仅前缀比较会让 web-preview-x 这类同前缀兄弟目录穿透；
  // rel 来自 URL（以 / 开头），必须用 join 而非 resolve，否则会被当成盘符绝对路径
  const root = path.resolve(base);
  const p = path.normalize(path.join(root, rel));
  const relToRoot = path.relative(root, p);
  if (relToRoot === '') return p;
  return relToRoot.startsWith('..') || path.isAbsolute(relToRoot) ? null : p;
}

function sendFile(res, fp, cache) {
  const ext = path.extname(fp).toLowerCase();
  const headers = {
    'Content-Type': MIME[ext] || 'application/octet-stream',
    'Cache-Control': cache || 'no-cache'
  };
  try {
    const stat = fs.statSync(fp);
    headers['Content-Length'] = stat.size;
    res.writeHead(200, headers);
    if (res.req && res.req.method === 'HEAD') { res.end(); return; }
    fs.createReadStream(fp).pipe(res);
  } catch {
    res.writeHead(404);
    res.end('Not Found');
  }
}

function sendNotFound(res) {
  res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end('Not Found');
}

/**
 * ===== 深链的分享卡片文案（可分享性）=====
 * 链接粘进聊天工具/浏览器时只有 index.html 那一个全站通用 title，等于一张空卡片。
 * 这里在 SPA 兜底那一跳按路径改写 title/description/og:*，与 Java 侧
 * `com.fresh.controller.SpaMetaController` 同口径（同路径、同取值、同转义），
 * 双侧断言逐字比 og:title。认不出的路径保持原样直出，不让这层破坏兜底。
 */

/** 注入的都是库里的商品名/店名（商家可自改），不转义就是给自己开一个存储型 XSS */
function escAttr(s) {
  return String(s)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/** 场次令牌 `20261103-14` → 「11月3日 14点场」：纯函数不查库，两侧对同一链接必然同结果 */
function sessionLabel(token) {
  const m = /^(\d{4})(\d{2})(\d{2})-(\d{2})$/.exec(String(token || ''));
  return m ? `${Number(m[2])}月${Number(m[3])}日 ${Number(m[4])}点场` : null;
}

function spaShareMeta(pathname, search) {
  const db = require('./lib/store');
  const state = db && db.state;
  if (!state || !state.products) return null;
  const q = new URLSearchParams(search || '');

  const prod = /^\/product\/(\d+)$/.exec(pathname);
  if (prod) {
    const p = state.products.find((x) => x.id === Number(prod[1]) && x.status === 1);
    if (!p) return null;
    return {
      type: 'product',
      title: `${p.name} · 鲜达生鲜`,
      description: `${p.subtitle || '产地直采 · 冷链直达'} 现价 ¥${p.price}/${p.unit || '份'}${
        p.originPlace ? ` · 产地${p.originPlace}` : ''
      }`,
      image: p.mainImage || null,
      url: pathname
    };
  }
  if (pathname === '/promotion') {
    const s = sessionLabel(q.get('session'));
    return {
      type: 'website',
      title: s ? `活动 · ${s}` : '活动 · 限时秒杀与产地预售',
      description: s
        ? `${s}：秒杀与预售共用一条场次轴，临期批次自动折扣，先到先得`
        : '限时秒杀与产地预售共用一条场次轴，可按场次直达',
      image: null,
      url: pathname + (search || '')
    };
  }
  if (pathname === '/solar-term') {
    const t = require('./lib/solar-term').currentTerm(Date.now());
    return {
      type: 'website',
      title: `节气秒杀专场 · ${t.name}`,
      description: `${t.name}当季好货的商家采纳推荐场次，${t.seasonLabel || ''}时令直采`,
      image: null,
      url: pathname
    };
  }
  if (pathname === '/blind-box') {
    return {
      type: 'website',
      title: '惜食盲盒 · 临期批次打包低价',
      description: '把到期前卖不完的批次打包出售，减少到期报废',
      image: null,
      // 带 ?box= 的分享链接要把参数留在 og:url 上，否则规范地址指向会场列表而不是那一盒
      url: pathname + (search || '')
    };
  }
  if (pathname === '/products') {
    const kw = (q.get('keyword') || '').trim();
    return {
      type: 'website',
      title: kw ? `搜索「${kw}」 - 鲜达生鲜` : '全部商品 · 时令果蔬肉禽蛋水产',
      description: kw
        ? `${kw} 的在售生鲜商品，产地直采、冷链直达`
        : '时令果蔬、肉禽蛋品、海鲜水产，产地直采、冷链直达',
      image: null,
      url: pathname + (search || '')
    };
  }
  if (pathname === '/scan') {
    // /scan 参数化：?barcode= 合法且对应在售商品 → 直出该商品的分享卡，否则通用扫码文案
    const p = scanProduct(q.get('barcode'));
    if (p) {
      return {
        type: 'product',
        title: `${p.name} · 鲜达生鲜`,
        description: `扫码直达 · ${p.subtitle || '产地直采 · 冷链直达'} 现价 ¥${p.price}/${p.unit || '份'}`,
        image: p.mainImage || null,
        url: pathname + (search || '')
      };
    }
    return {
      type: 'website',
      title: '扫码购 · 条码查商品',
      description: '输入或扫描商品包装条码，直达在售商品',
      image: null,
      url: pathname
    };
  }
  if (pathname === '/brand-hall') {
    // 品牌深链：?shop=<id> 定位到具体商家，标题带店名；找不到/未过审退回通用文案
    const sid = Number(q.get('shop'));
    const m = sid
      ? (state.merchants || []).find((x) => x.id === sid && x.auditStatus === 'APPROVED')
      : null;
    if (m) {
      return {
        type: 'website',
        title: `品牌馆 · ${m.shopName}`,
        description: `${m.shopName}：${m.description || '已认证入驻，产地直供全程冷链'}`,
        image: null,
        url: pathname + (search || '')
      };
    }
    return {
      type: 'website',
      title: '品牌馆 · 认证入驻商家',
      description: '已认证入驻的生鲜商家与冷链资质',
      image: null,
      url: pathname
    };
  }
  return null;
}

/**
 * 条码 → 在售商品：与 /api/products/scan 同一套规则（69 + 8 位商品号 + Luhn 校验位，
 * 见 routes/catalog.js 与 Java ProductServiceImpl.scan），非法条码/下架商品返回 null，
 * 分享文案退化成通用扫码页，绝不把 500 或空卡递给爬虫。
 */
function scanProduct(code) {
  const c = String(code || '').trim();
  if (c.length !== 11 || !c.startsWith('69') || !/^\d+$/.test(c) || !require('./lib/barcode').luhnValid(c)) {
    return null;
  }
  const id = Number(c.slice(2, 10));
  const db = require('./lib/store');
  return (db.state && db.state.products) ? db.state.products.find((x) => x.id === id && x.status === 1) || null : null;
}

function applyShareMeta(html, meta, origin) {
  const title = escAttr(meta.title);
  const desc = escAttr(meta.description || '');
  const tags = [
    `<meta property="og:type" content="${escAttr(meta.type || 'website')}" />`,
    `<meta property="og:title" content="${title}" />`,
    `<meta property="og:description" content="${desc}" />`
  ];
  if (meta.image && origin) tags.push(`<meta property="og:image" content="${escAttr(origin + meta.image)}" />`);
  if (origin) tags.push(`<meta property="og:url" content="${escAttr(origin + (meta.url || '/'))}" />`);
  // 用函数做替换：标题里可能带 $& 这类串，字符串替换会被当成捕获组引用
  let out = html.replace(/<title>[\s\S]*?<\/title>/, () => `<title>${title}</title>\n    ${tags.join('\n    ')}`);
  const at = out.indexOf('name="description"');
  if (at >= 0) {
    const s = out.indexOf('content="', at);
    const e = out.indexOf('"', s + 9);
    if (s >= 0 && e > s) out = out.slice(0, s + 9) + desc + out.slice(e);
  }
  return out;
}

/** 取 X-Forwarded-* 的第一跳并验形状：这是外部可写的头，直接拼进 og:url 就是主机头注入 */
function firstHop(v) {
  const s = String(Array.isArray(v) ? v[0] : (v == null ? '' : v)).split(',')[0].trim();
  return /^[A-Za-z0-9._-]{1,253}$/.test(s) && !s.includes('..') ? s : '';
}

/**
 * og:* 需要的绝对地址基座，三层取值（与 Java SpaMetaController#origin 同口径）：
 * ① 显式公网基址 SITE_PUBLIC_BASE（发布配置里给，最可靠）；
 * ② 网关转发的 X-Forwarded-Host（第一跳，形状校验后配 X-Forwarded-Proto）；
 * ③ 请求自带 Host。
 * 为什么必须有 ①/②：线上 CloudStudio 网关把 Host 置成沙箱内网名
 * （http://3000-xxxx.e2b.bj7.sandbox.cloudstudio.club），照它拼出的 og:image 外部爬虫根本抓不到。
 */
function publicOrigin(res) {
  const cfg = String(process.env.SITE_PUBLIC_BASE || '').trim().replace(/\/+$/, '');
  if (cfg && /^https?:\/\//i.test(cfg)) return cfg;
  const h = (res.req && res.req.headers) || {};
  const xfh = firstHop(h['x-forwarded-host']);
  if (xfh) {
    const p = firstHop(h['x-forwarded-proto']);
    const proto = p === 'http' ? 'http' : 'https';
    return `${proto}://${xfh}`;
  }
  const host = h.host || '';
  return host ? `http://${host}` : '';
}

function sendSpaHtml(res, indexFile, pathname, search) {
  let html;
  try {
    html = fs.readFileSync(indexFile, 'utf8');
  } catch {
    return sendNotFound(res);
  }
  const meta = spaShareMeta(pathname, search);
  if (meta) html = applyShareMeta(html, meta, publicOrigin(res));
  const buf = Buffer.from(html);
  res.writeHead(200, {
    'Content-Type': 'text/html; charset=utf-8',
    'Content-Length': buf.length,
    // no-store：发布换 bundle 后绝不允许浏览器/网关再吐旧入口（曾致深链落到旧路由表渲染 404）
    'Cache-Control': 'no-store, must-revalidate'
  });
  if (res.req && res.req.method === 'HEAD') {
    res.end();
    return;
  }
  res.end(buf);
}

/**
 * 售后凭证不是公开静态资源：必须带 token 且校验归属（本人 / 本店商家 / 管理员），
 * 响应头改为 private, no-store，避免被浏览器或中间网关长期缓存后匿名复用。
 * 注意：本文件两处副本（web-preview / web-online）必须保持一致——发布预处理会用
 * web-preview/server.js 覆盖 web-online/server.js，缺这段就等于发布后取消鉴权。
 */
function serveEvidence(res, pathname) {
  const fp = safeJoin(path.join(ROOT, 'uploads', 'evidence'), pathname.slice('/uploads/evidence/'.length));
  if (!fp || !fs.existsSync(fp) || !fs.statSync(fp).isFile()) return sendNotFound(res);
  const req = res.req;
  const query = {};
  try {
    const q = new URL(req.url, 'http://localhost').searchParams;
    for (const [k, v] of q) query[k] = v;
  } catch (e) { /* URL 解析失败按未登录处理 */ }
  const ctx = new Ctx(req, res, {}, query, {});
  const user = ctx.user;
  if (!user) return sendText(res, 401, '未登录或登录已过期，无法查看该凭证', 'text/plain; charset=utf-8');
  if (user.role !== 'ADMIN') {
    let allowed = false;
    try {
      const db = require('./lib/store');
      const name = path.basename(fp);
      const tickets = (db.state.aftersaleTickets || [])
        .filter((t) => (t.evidenceUrls || []).some((u) => String(u).includes(name)));
      allowed = tickets.some((t) => t.userId === user.id)
        || (user.role === 'MERCHANT' && tickets.some((t) => {
          const order = (db.state.orders || []).find((o) => o.id === t.orderId);
          return order && order.merchantId === user.merchantId;
        }));
    } catch (e) {
      allowed = false;
    }
    if (!allowed) return sendText(res, 403, '无权查看该凭证', 'text/plain; charset=utf-8');
  }
  return sendFile(res, fp, 'private, no-store');
}

function serveStatic(res, pathname, search) {
  // 商品图：内置 products/ 优先，回退 uploads/
  if (pathname.startsWith('/products/')) {
    const rel = pathname.slice('/products/'.length);
    // 只允许「文件名级」图片：rel 里带 / 或 \ 一律 404。
    // 回退基座含 uploads/ 根目录，早先 /products/evidence/<文件名> 会命中 uploads/evidence/，
    // 绕过 serveEvidence() 的登录与归属校验，直接以 200 + public 缓存头把售后凭证吐给匿名访客。
    if (rel.includes('/') || rel.includes('\\')) return sendNotFound(res);
    for (const base of [path.join(ROOT, 'products'), path.join(ROOT, 'uploads', 'products'), path.join(ROOT, 'uploads')]) {
      const fp = safeJoin(base, rel);
      if (fp && fs.existsSync(fp) && fs.statSync(fp).isFile()) {
        return sendFile(res, fp, 'public, max-age=86400');
      }
    }
    // 商品图缺失：明确 404，不落入 SPA 回退（否则 index.html 会以 200 冒充图片，被浏览器缓存后持续显示占位图）
    return sendNotFound(res);
  }
  // 售后凭证：鉴权 + 归属校验，绝不能走下面的公开静态白名单
  if (pathname.startsWith('/uploads/evidence/')) {
    return serveEvidence(res, pathname);
  }
  // 宣传页：/promo 301 补斜杠（保留查询参数，保证页内相对资源路径与分享参数正确），/promo/ 返回宣传页
  if (pathname === '/promo') {
    res.writeHead(301, { Location: '/promo/' + (search || '') });
    res.end();
    return;
  }
  if (pathname === '/promo/') {
    const fp = safeJoin(ROOT, 'promo/index.html');
    if (fp && fs.existsSync(fp)) {
      // 宣传页按商家多实例：?shop=<商家id> 决定页头店名与页尾导流（data-link/data-qr）；
      // 无参时回退第一家已配置商家（现有分享链接保持可用）；
      // 商家未配置链接/二维码时 daoliu.js 自行回落到本站商城首页并即时生成二维码
      let html = fs.readFileSync(fp, 'utf8');
      const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
      const q = new URLSearchParams(search || '');
      const shopId = parseInt(q.get('shop'), 10) || null;
      const { merchant, slot } = require('./lib/store').resolvePromoMerchant(shopId);
      const shopName = merchant ? merchant.shopName : '鲜达生鲜';
      const isFlagship = !merchant || merchant.shopName === '优选生鲜旗舰店';
      html = html.replace('<title>鲜达生鲜 · 一个刻度</title>', `<title>${esc(shopName)} · 一个刻度</title>`);
      html = html.replace('alt="鲜达生鲜的饺子"', `alt="${esc(shopName)}的饺子"`);
      html = html.replace(
        '<div class="topbar"><div class="brand"><b>鲜达生鲜</b><span>优选生鲜旗舰店</span></div></div>',
        `<div class="topbar"><div class="brand"><b>${esc(shopName)}</b>${isFlagship ? '<span>优选生鲜旗舰店</span>' : ''}</div></div>`
      );
      html = html.replace(
        '<p class="fine-brand">鲜达生鲜 · 优选生鲜旗舰店</p>',
        `<p class="fine-brand">${esc(shopName)}</p>`
      );
      let attrs = '';
      if (merchant && slot) {
        if (slot.link) attrs += ` data-link="${esc(slot.link)}"`;
        if (slot.qrFile) attrs += ` data-qr="/api/public/promo-qr?shop=${merchant.id}&v=${encodeURIComponent(slot.updatedAt || '')}"`;
      }
      html = html.replace(
        '<script src="kit/daoliu.js?v=20261024c" data-shop="鲜达生鲜"></script>',
        `<script src="kit/daoliu.js?v=20261024c" data-shop="${esc(shopName)}"${
          merchant ? ` data-shop-id="${merchant.id}"` : ''
        }${attrs}></script>`
      );
      // 商家自定义图片：有配置就替换对应 src（首屏主视觉 + 品类六格），未配置保持默认图
      if (merchant && slot && slot.imgs) {
        const imgV = encodeURIComponent(slot.updatedAt || '');
        for (const [slotName, rec] of Object.entries(slot.imgs)) {
          if (!rec || !rec.file) continue;
          const def = slotName === 'hero' ? 'hero-dumpling.webp' : `cat-${slotName.slice(4)}.webp`;
          const custom = `/api/public/promo-img?shop=${merchant.id}&slot=${slotName}&v=${imgV}`;
          html = html.replaceAll(`src="${def}"`, `src="${custom}"`);
        }
      }
      const buf = Buffer.from(html);
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': buf.length, 'Cache-Control': 'no-store, must-revalidate' });
      if (res.req && res.req.method === 'HEAD') { res.end(); return; }
      res.end(buf);
      return;
    }
  }
  const rel = pathname === '/' ? '/index.html' : pathname;
  const fp = safeJoin(ROOT, rel);
  // 白名单直出：构建产物、宣传页、商品图与售后凭证（服务端生成的 UUID 文件名）；
  // server.js / lib / routes / data/state.json 等此前可被直接下载（泄露源码与用户数据），
  // 必须按「相对 ROOT 的规范路径」判定，否则 /assets/../server.js 这类带 .. 或反斜杠的写法能绕过前缀检查。
  const relNorm = fp ? path.relative(path.resolve(ROOT), fp).split(path.sep).join('/') : '';
  const publicFile = relNorm === 'index.html' || relNorm === 'favicon.svg'
    || relNorm.startsWith('assets/') || relNorm.startsWith('promo/')
    || relNorm.startsWith('products/')
    // uploads/ 公开，但售后凭证目录必须排除：/uploads//evidence/xxx 或 /uploads/./evidence/xxx
    // 规范化后是 uploads/evidence/xxx，会绕过 serveEvidence 分支命中这条白名单。
    || (relNorm.startsWith('uploads/') && !relNorm.startsWith('uploads/evidence/'));
  if (fp && publicFile && fs.existsSync(fp) && fs.statSync(fp).isFile()) {
    const ext = path.extname(fp).toLowerCase();
    const cache = ext === '.html' ? 'no-store, must-revalidate' : 'public, max-age=31536000, immutable';
    return sendFile(res, fp, cache);
  }
  // 带扩展名的资源请求（图片/字体/脚本等）不存在或不在白名单时直接 404，避免 SPA 回退把 HTML 当静态资源返回
  if (/\.[a-zA-Z0-9]{2,5}$/.test(pathname)) return sendNotFound(res);
  // SPA history fallback（深链直出，带按路径的分享 meta）
  const index = path.join(ROOT, 'index.html');
  if (fs.existsSync(index)) return sendSpaHtml(res, index, pathname, search);
  return sendNotFound(res);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (c) => {
      size += c.length;
      if (size > 12 * 1024 * 1024) {
        reject(new HttpError(200, 400, '请求体过大'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

function parseMultipart(raw, boundary) {
  const body = {};
  const files = {};
  const text = raw.toString('latin1');
  let idx = text.indexOf(boundary);
  while (idx !== -1) {
    const start = idx + boundary.length;
    if (text.slice(start, start + 2) === '--') break;
    const nextIdx = text.indexOf(boundary, start);
    const partEnd = nextIdx === -1 ? text.length : nextIdx;
    const part = raw.subarray(start, partEnd);
    const headerEnd = part.indexOf('\r\n\r\n');
    if (headerEnd === -1) { idx = nextIdx; continue; }
    const headers = part.subarray(0, headerEnd).toString('utf8');
    let data = part.subarray(headerEnd + 4);
    if (data.length >= 2 && data[data.length - 2] === 13 && data[data.length - 1] === 10) {
      data = data.subarray(0, data.length - 2);
    }
    const disp = headers.match(/name="([^"]*)"/);
    const fn = headers.match(/filename="([^"]*)"/);
    if (disp) {
      if (fn && fn[1]) {
        files[disp[1]] = {
          filename: fn[1],
          contentType: (headers.match(/Content-Type:\s*([^\r\n]+)/i) || [])[1] || 'application/octet-stream',
          data
        };
      } else {
        body[disp[1]] = data.toString('utf8');
      }
    }
    idx = nextIdx;
  }
  return { body, files };
}

async function parseBody(req) {
  const type = req.headers['content-type'] || '';
  const raw = await readBody(req);
  if (!raw.length) return { body: {}, files: null };
  if (type.includes('multipart/form-data')) {
    const m = type.match(/boundary=(?:"([^"]+)"|([^;]+))/);
    if (!m) return { body: {}, files: null };
    return parseMultipart(raw, '--' + (m[1] || m[2]));
  }
  if (type.includes('application/x-www-form-urlencoded')) {
    const params = new URLSearchParams(raw.toString('utf8'));
    const body = {};
    for (const [k, v] of params) body[k] = v;
    return { body, files: null };
  }
  try {
    const parsed = JSON.parse(raw.toString('utf8'));
    return { body: parsed && typeof parsed === 'object' ? parsed : {}, files: null };
  } catch {
    throw new HttpError(200, 400, '请求体格式错误');
  }
}

function sendJson(res, status, obj) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(obj));
}

/** robots.txt / sitemap.xml 这类纯文本资源：HEAD 同语义丢体，no-store 让下架商品尽快从索引里消失 */
function sendText(res, status, body, contentType) {
  const buf = Buffer.from(body);
  res.writeHead(status, {
    'Content-Type': contentType,
    'Content-Length': buf.length,
    'Cache-Control': 'no-store'
  });
  res.end(res.req && res.req.method === 'HEAD' ? undefined : buf);
}

/**
 * 发布前种子数据闸门的运行时强制点。
 *
 * WorkBuddy 的 workbuddy_sites_deploy 只上传 web-online 并执行 startCmd，没有 pre-deploy 钩子；
 * 所以闸门结果由 scripts/prepublish_seed_check.py 写成 data/prepublish_gate.json，
 * 本进程启动时校验：没有新鲜 PASS 令牌、令牌与当前产物哈希不一致，都直接拒绝起服务。
 * 本地 web-preview 没有 data/prepublish_gate_required 标记，也没有注入 PORT，因此不受影响。
 */
const GATE_ARTIFACT_PATHS = [
  'index.html', 'favicon.svg', 'server.js', 'package.json',
  'lib', 'routes', 'data/seed.js', 'assets', 'products', 'promo'
];

function gateHashAdd(hash, abs, rel) {
  const stat = fs.lstatSync(abs);
  if (stat.isDirectory()) {
    for (const name of fs.readdirSync(abs).sort()) {
      gateHashAdd(hash, path.join(abs, name), `${rel}/${name}`);
    }
  } else if (stat.isFile()) {
    hash.update(rel);
    hash.update('\0');
    hash.update(crypto.createHash('sha256').update(fs.readFileSync(abs)).digest());
  }
}

function gateArtifactSha256() {
  const hash = crypto.createHash('sha256');
  for (const rel of GATE_ARTIFACT_PATHS) {
    const abs = path.join(ROOT, rel);
    if (fs.existsSync(abs)) gateHashAdd(hash, abs, rel);
  }
  return hash.digest('hex');
}

function gateFail(message) {
  console.error(`[prepublish-gate] BLOCKED：${message}`);
  process.exit(1);
}

function gateManifestDiff(files) {
  const missing = [];
  const changed = [];
  for (const item of files) {
    if (!item || typeof item.path !== 'string' || typeof item.sha256 !== 'string') {
      changed.push(String(item && item.path));
      continue;
    }
    let buf;
    try {
      buf = fs.readFileSync(path.join(ROOT, item.path));
    } catch (e) {
      missing.push(item.path);
      continue;
    }
    if (crypto.createHash('sha256').update(buf).digest('hex') !== item.sha256) {
      changed.push(item.path);
    }
  }
  return { missing, changed };
}

function enforcePrepublishGate() {
  const marker = path.join(ROOT, 'data', 'prepublish_gate_required');
  const tokenFile = path.join(ROOT, 'data', 'prepublish_gate.json');
  // 仅发布目录（web-online）在注入 PORT 时强制闸门；web-preview 演示镜像本地跑检查脚本也会设 PORT，
  // 若无 marker 不应被误判为发布上下文（否则 tests/*_check.cjs 全被 BLOCKED）。
  const required = fs.existsSync(marker) || (process.env.PORT !== undefined && path.basename(ROOT) === 'web-online');
  if (!required) return;

  if (!fs.existsSync(tokenFile)) {
    gateFail('缺少 data/prepublish_gate.json。先在仓库根目录执行 '
      + 'python scripts/prepublish_seed_check.py（或 node scripts/publish_preprocess.cjs），通过后再发布。');
  }
  let token;
  try {
    token = JSON.parse(fs.readFileSync(tokenFile, 'utf8'));
  } catch (e) {
    gateFail(`data/prepublish_gate.json 无法解析：${e.message}`);
  }
  if (token.result !== 'PASS') {
    gateFail(`闸门结论不是 PASS：${token.result || '未知'}`);
  }
  const ttlHours = Number(process.env.PREPUBLISH_GATE_TTL_HOURS || '4');
  const ageMs = Date.now() - Number(token.checkedAtMs);
  if (ttlHours > 0 && (!Number.isFinite(ageMs) || ageMs < 0 || ageMs > ttlHours * 3600 * 1000)) {
    gateFail(`闸门记录已过期（有效期 ${ttlHours}h，检查于 ${token.checkedAt || '未知'}）。重新执行闸门后再发布。`);
  }
  const actual = gateArtifactSha256();
  const manifest = Array.isArray(token.artifactFiles) ? token.artifactFiles : null;
  if (manifest && manifest.length > 0) {
    // 以逐文件清单为准：清单内文件必须存在且字节一致。
    // 不比对目录里“多出来的文件”——WorkBuddy 部署是 tar 解到旧 /workspace 不清理，
    // 历史构建产物会残留，用聚合哈希会把残留也算进去，导致云端永远判不一致。
    const { missing, changed } = gateManifestDiff(manifest);
    if (missing.length || changed.length) {
      gateFail(`发布产物与令牌不一致（缺失 ${missing.length} 个${missing.length ? '：' + missing.slice(0, 3).join(', ') : ''}；`
        + `内容变化 ${changed.length} 个${changed.length ? '：' + changed.slice(0, 3).join(', ') : ''}）。重新执行闸门后再发布。`);
    }
    console.log(`[prepublish-gate] PASS：检查于 ${token.checkedAt}，数据库 ${token.database}，`
      + `清单 ${manifest.length} 个文件全部一致（参考哈希 ${actual.slice(0, 12)}…）`);
    return;
  }
  // 兼容旧令牌：只有聚合哈希时按整目录比对（沙箱目录有残留时会不一致）
  if (!token.artifactSha256 || token.artifactSha256 !== actual) {
    gateFail(`发布产物已变化（令牌 ${String(token.artifactSha256).slice(0, 12)}…，`
      + `当前 ${actual.slice(0, 12)}…）。重新执行闸门后再发布。`);
  }
  console.log(`[prepublish-gate] PASS：检查于 ${token.checkedAt}，数据库 ${token.database}，`
    + `产物 ${actual.slice(0, 12)}…`);
}

enforcePrepublishGate();

const server = http.createServer(async (req, res) => {
  res.req = req;
  // 基础安全响应头（与 Java SecurityHeadersFilter 同口径）
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'SAMEORIGIN');
  res.setHeader('Referrer-Policy', 'strict-origin-when-cross-origin');
  // HSTS：网关按 https 对外时生效；http 下浏览器会忽略，不影响本地调试
  res.setHeader('Strict-Transport-Security', 'max-age=15552000; includeSubDomains');
  // CSP：脚本只允许同源产物 + 高德地图 JS SDK（DeliveryTrackMap 动态插入 webapi.amap.com/maps）；
  // 与 Java SecurityHeadersFilter 同口径，SDK 的样式、瓦片 Worker 一并放行。
  // CF Web Analytics 由 CSP 拦截，勿放开：static.cloudflareinsights.com 不在白名单内，
  // 边缘注入的 beacon.min.js 会被浏览器拒绝执行，这是预期行为。
  // 高德 JS SDK 2.0 内部用 new Function 初始化地图引擎、用 javascript:void(0) iframe 监听容器尺寸，
  // 故 script-src 还需 'unsafe-eval' + 'unsafe-inline'：缺前者地图 canvas 宽高为 0（只剩标记与 logo），
  // 缺后者控制台报 CSP 错；Vite 产物本身无内联脚本，其余指令（object-src/base-uri/form-action/
  // connect-src/img-src/worker-src）仍全部保留。Element Plus 运行时注入 <style>，样式需 unsafe-inline。
  res.setHeader('Content-Security-Policy', [
    "default-src 'self'",
    "script-src 'self' 'unsafe-inline' 'unsafe-eval' https://webapi.amap.com https://*.amap.com",
    "style-src 'self' 'unsafe-inline' https://webapi.amap.com https://*.amap.com",
    "img-src 'self' data: blob: https:",
    "font-src 'self' data:",
    "connect-src 'self' https:",
    "worker-src 'self' blob:",
    "media-src 'self' https: blob:",
    "frame-ancestors 'self'",
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'self'"
  ].join('; '));
  const started = Date.now();
  const finish = (status) => {
    if (process.env.QUIET === '1') return;
    const ms = Date.now() - started;
    if (!req.url.startsWith('/assets') && !req.url.startsWith('/products')) {
      console.log(`${req.method} ${req.url} -> ${status} (${ms}ms)`);
    }
  };
  try {
    const url = new URL(req.url, 'http://localhost');
    const pathname = decodeURIComponent(url.pathname);

    if (pathname.startsWith('/api/')) {
      // HEAD 与 GET 同语义（RFC 9110）：健康检查/预检普遍用 HEAD，Java 侧 Spring 也自动支持；
      // 按原方法匹配会让 HEAD /api/** 全部 404，与 GET 的可达性不一致。Node 对 HEAD 自动丢弃响应体。
      const method = req.method === 'HEAD' ? 'GET' : req.method;
      // 枚举限流：扫码/参数对比等公开枚举端点按 IP+路径 60 次/分钟（超出 429）
      if (method === 'GET' && RL.hit(req, pathname)) {
        sendJson(res, 429, { code: 429, message: '请求过于频繁，请稍后再试', data: null });
        finish(429);
        return;
      }
      const matched = app.match(method, pathname);
      if (!matched) {
        sendJson(res, 404, { code: 404, message: `接口不存在：${req.method} ${pathname}`, data: null });
        finish(404);
        return;
      }
      const query = Object.fromEntries(url.searchParams.entries());
      let body = {};
      let files = null;
      if (method !== 'GET') {
        try {
          ({ body, files } = await parseBody(req));
        } catch (e) {
          if (e instanceof HttpError) {
            sendJson(res, e.status === 200 ? 200 : e.status, { code: e.code, message: e.message, data: null });
            finish(400);
            return;
          }
          throw e;
        }
      }
      // 鉴权闸门（白名单外的接口必须携带有效 JWT）
      if (!isPublic(method, pathname)) {
        const probe = new Ctx(req, res, matched.params, query, body);
        if (!probe.user) {
          sendJson(res, 401, { code: 401, message: '未登录或登录已过期', data: null });
          finish(401);
          return;
        }
      }
      const ctx = new Ctx(req, res, matched.params, query, body);
      ctx.files = files;
      // 全局写接口频控：登录用户 → IP，默认 120 次/60 秒，超限 429（对齐后端 WriteRateLimitInterceptor）
      if (guardWrite(req, pathname, ctx.user, files)) {
        sendJson(res, 429, { code: 429, message: '操作过于频繁，请稍后再试', data: null });
        finish(429);
        return;
      }
      try {
        await matched.r.handler(ctx);
        finish(200);
      } catch (e) {
        if (e instanceof HttpError) {
          if (e.status === 200) {
            sendJson(res, 200, { code: e.code || 500, message: e.message, data: null });
          } else {
            sendJson(res, e.status, { code: e.code, message: e.message, data: null });
          }
          finish(e.status === 200 ? 200 : e.status);
        } else {
          console.error(`[api-error] ${req.method} ${pathname}`, e);
          sendJson(res, 200, { code: 500, message: '系统繁忙，请稍后重试', data: null });
          finish(500);
        }
      }
      return;
    }

    if (req.method === 'GET' || req.method === 'HEAD') {
      // 爬虫入口：robots.txt 指向 sitemap，sitemap 列公开页 + 全部在售商品（与 Java SpaMetaController 同口径）
      if (pathname === '/robots.txt') {
        const origin = publicOrigin(res) || `http://localhost:${PORT}`;
        const body = 'User-agent: *\nAllow: /\nDisallow: /api/\nSitemap: ' + origin + '/sitemap.xml\n';
        sendText(res, 200, body, 'text/plain; charset=utf-8');
        finish(200);
        return;
      }
      if (pathname === '/sitemap.xml') {
        const origin = publicOrigin(res) || `http://localhost:${PORT}`;
        const db = require('./lib/store');
        const buildDate = new Date().toISOString().slice(0, 10);
        const products = ((db.state && db.state.products) || []).filter((p) => p.status === 1);
        const paths = ['/', '/products', '/promotion', '/solar-term', '/blind-box', '/brand-hall', '/scan']
          .concat(products.map((p) => `/product/${p.id}`));
        // 与 Java SpaMetaController 同口径：商品用 updatedAt，栏目页用构建当天
        const lastmod = new Map(
          products.map((p) => [
            `/product/${p.id}`,
            p.updatedAt ? String(p.updatedAt).slice(0, 10) : buildDate
          ])
        );
        const body =
          '<?xml version="1.0" encoding="UTF-8"?>\n' +
          '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n' +
          paths
            .map(
              (p) =>
                `  <url><loc>${escAttr(origin + p)}</loc><lastmod>${
                  lastmod.get(p) || buildDate
                }</lastmod></url>`
            )
            .join('\n') +
          '\n</urlset>\n';
        sendText(res, 200, body, 'application/xml; charset=utf-8');
        finish(200);
        return;
      }
      serveStatic(res, pathname, url.search);
      finish(200);
      return;
    }
    sendNotFound(res);
    finish(404);
  } catch (e) {
    console.error('[server-error]', e);
    if (!res.headersSent) {
      sendJson(res, 500, { code: 500, message: '服务器内部错误', data: null });
    }
  }
});

server.listen(PORT, '0.0.0.0', () => {
  const db = require('./lib/store');
  console.log('==========================================');
  console.log('  鲜达生鲜电商 · 全功能演示服务已启动');
  console.log(`  地址: http://0.0.0.0:${PORT}`);
  console.log('  演示账号（密码均为 123456）：');
  console.log('    消费者 user   |  商家 shop   |  平台管理员 admin');
  console.log(`  数据规模: 用户 ${db.state.users.length} · 商品 ${db.state.products.length} · 订单 ${db.state.orders.length} · API ${app.routes.length} 个端点`);
  console.log('==========================================');
});
