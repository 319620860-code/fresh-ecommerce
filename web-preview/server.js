'use strict';
/**
 * 鲜达生鲜电商 · 演示镜像（薄代理模式）
 *
 * 职责只有两件事，不再维护第二套业务实现：
 *   1. 托管 Vue3 SPA 静态产物（index.html / assets / products / promo / uploads）
 *   2. 把 /api/** 原样反向代理到 Java 后端（BACKEND_BASE_URL，默认 http://127.0.0.1:8081）
 *
 * 后端不可达时：静态页面照常打开，API 返回 503 + 结构化 JSON，前端提示「演示后端暂不可用」，
 * 既不白屏也不静默失败。
 *
 * 旧版内置 Mock API 已归档到 web-preview-legacy/（仅作备查，不再启动）。
 * 零第三方依赖，Node >= 18。
 */
const http = require('http');
const https = require('https');
const fs = require('fs');
const path = require('path');

// 平台侧只有数据库/文件存储/身份认证/数据统计等配置面，故保留 runtime.env 注入；
// 环境里已有的同名变量优先，不被文件覆盖。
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

const PORT = parseInt(process.env.PORT || '3000', 10);
const ROOT = __dirname;
const BACKEND_BASE_URL = (process.env.BACKEND_BASE_URL || 'http://127.0.0.1:8081').replace(/\/+$/, '');
const PROXY_TIMEOUT_MS = parseInt(process.env.PROXY_TIMEOUT_MS || '20000', 10);
const QUIET = process.env.QUIET === '1';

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

/** 允许直出的静态目录/文件（其余带扩展名的路径一律 404，避免把 index.html 当图片返回） */
function isPublicStatic(rel) {
  if (rel === 'index.html' || rel === 'favicon.svg') return true;
  return rel.startsWith('assets/') || rel.startsWith('products/')
    || rel.startsWith('promo/') || rel.startsWith('uploads/');
}

function safeJoin(base, rel) {
  // 仅前缀比较会让 web-preview-x 这类同前缀兄弟目录穿透；rel 以 / 开头，必须 join 而非 resolve
  const root = path.resolve(base);
  const p = path.normalize(path.join(root, rel));
  const relToRoot = path.relative(root, p);
  if (relToRoot === '') return p;
  return relToRoot.startsWith('..') || path.isAbsolute(relToRoot) ? null : p;
}

function sendFile(res, fp, status) {
  const ext = path.extname(fp).toLowerCase();
  const headers = { 'Content-Type': MIME[ext] || 'application/octet-stream' };
  if (ext === '.html') headers['Cache-Control'] = 'no-cache';
  else headers['Cache-Control'] = 'public, max-age=604800';
  res.writeHead(status || 200, headers);
  fs.createReadStream(fp).pipe(res);
}

function sendJson(res, status, payload) {
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': String(body.length),
    'Cache-Control': 'no-store'
  });
  res.end(body);
}

/** 后端不可用时的统一结构化错误：前端据此展示「演示后端暂不可用」 */
function backendUnavailable(res, detail) {
  sendJson(res, 503, {
    code: 503,
    message: '演示后端暂不可用：镜像未连接到 Java 后端，请稍后重试或联系演示维护人员',
    detail: detail || undefined,
    backend: BACKEND_BASE_URL
  });
}

function proxyApi(req, res) {
  let target;
  try {
    target = new URL(BACKEND_BASE_URL);
  } catch (e) {
    backendUnavailable(res, 'BACKEND_BASE_URL 配置非法');
    return;
  }
  const isHttps = target.protocol === 'https:';
  const upstream = (isHttps ? https : http).request({
    protocol: target.protocol,
    hostname: target.hostname,
    port: target.port || (isHttps ? 443 : 80),
    method: req.method,
    path: req.url, // 保持原始 path + query，不做任何业务改写
    headers: Object.assign({}, req.headers, { host: target.host }),
    timeout: PROXY_TIMEOUT_MS
  }, (up) => {
    res.writeHead(up.statusCode || 502, up.headers);
    up.pipe(res);
  });

  upstream.on('timeout', () => upstream.destroy(new Error('upstream timeout')));
  upstream.on('error', (err) => {
    if (!QUIET) console.warn('[proxy] 后端不可达 ' + req.method + ' ' + req.url + ' → ' + err.message);
    if (!res.headersSent) backendUnavailable(res, err.code || err.message);
    else res.end();
  });
  // 把请求体原样转发（表单/JSON/文件上传都适用）
  req.pipe(upstream);
}

const server = http.createServer((req, res) => {
  let pathname;
  try {
    pathname = decodeURIComponent(new URL(req.url, 'http://127.0.0.1').pathname);
  } catch (e) {
    sendJson(res, 400, { code: 400, message: '请求路径非法' });
    return;
  }

  // 1) API 一律转发给 Java 后端（唯一业务源）
  if (pathname === '/api' || pathname.startsWith('/api/')) {
    proxyApi(req, res);
    return;
  }

  // 2) 静态产物
  const rel = pathname === '/' ? 'index.html' : pathname.replace(/^\/+/, '');
  const ext = path.extname(rel).toLowerCase();
  if (ext) {
    const fp = isPublicStatic(rel) ? safeJoin(ROOT, rel) : null;
    if (fp && fs.existsSync(fp) && fs.statSync(fp).isFile()) {
      sendFile(res, fp, 200);
      return;
    }
    // 缺失的图片/脚本明确 404，不能落到 SPA 回退（否则 HTML 会以 200 冒充图片被长期缓存）
    sendJson(res, 404, { code: 404, message: '资源不存在' });
    return;
  }

  // 3) SPA history fallback：深链直出 index.html
  const index = path.join(ROOT, 'index.html');
  if (fs.existsSync(index)) {
    sendFile(res, index, 200);
    return;
  }
  sendJson(res, 500, { code: 500, message: '静态产物缺失：index.html 不存在，请先执行前端构建' });
});

server.listen(PORT, '0.0.0.0', () => {
  console.log('[web-preview] 薄代理已启动：http://127.0.0.1:' + PORT + ' → 后端 ' + BACKEND_BASE_URL);
  console.log('[web-preview] 旧内置 Mock API 已归档到 web-preview-legacy/，本进程不再加载');
});
