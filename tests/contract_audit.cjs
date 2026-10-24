#!/usr/bin/env node
/**
 * contract_audit.cjs — 前后端契约审查 Part A：endpoint 集合对比
 * 1. 提取前端 src/api/*.js 所有 request.<method>('...') 调用（模板变量归一为 {param}）
 * 2. 提取后端 controller 类级 @RequestMapping + 方法级 @*Mapping
 * 3. 集合对比：前端调↔后端供；mock(web-preview) ↔ 后端
 */
const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const FE_API = path.join(ROOT, 'frontend', 'src', 'api');
const BE_CTRL = path.join(ROOT, 'backend', 'src', 'main', 'java', 'com', 'fresh');
const MOCK_DIR = path.join(ROOT, 'web-preview', 'routes');

/** 统一归一化：`${id}` / `{id}` / `:id` 三种参数表示法 → `{param}`；
 *  段内参数（如 `/reserve${q}` 归一后 `/reserve{param}`，param 紧跟字母）视为 query 拼接变量剥掉 */
function normPath(p) {
  return p
    .replace(/\$\{[^}]*\}/g, '{param}')
    .replace(/\{[^}]*\}/g, '{param}')
    .replace(/:(\w+)/g, '{param}')
    .replace(/([a-zA-Z])\{param\}/g, '$1')
    .split('?')[0]
    .replace(/\/+$/, '') || '/';
}

/** Part 1: 前端 API 调用清单 */
function extractFrontend() {
  const calls = [];
  for (const f of fs.readdirSync(FE_API)) {
    if (!f.endsWith('.js')) continue;
    const src = fs.readFileSync(path.join(FE_API, f), 'utf8');
    const lines = src.split('\n');
    // request.get('/x') / request.post(`/x/${id}`) / request({ url: '/x', method: 'post' })
    const re = /request\.(get|post|put|delete|patch)\(\s*[`'"]([^`'"]+)[`'"]/gi;
    let m;
    while ((m = re.exec(src))) {
      const line = src.slice(0, m.index).split('\n').length;
      calls.push({ file: `api/${f}`, line, method: m[1].toUpperCase(), path: normPath(m[2]) });
    }
    // request({ url: ... , method: ...}) 形式
    const re2 = /request\(\s*\{\s*url:\s*[`'"]([^`'"]+)[`'"]\s*,\s*method:\s*[`'"]([a-z]+)[`'"]/gi;
    while ((m = re2.exec(src))) {
      const line = src.slice(0, m.index).split('\n').length;
      calls.push({ file: `api/${f}`, line, method: m[2].toUpperCase(), path: normPath(m[1]) });
    }
  }
  return calls;
}

/** Part 2: 后端 endpoint 清单 */
function extractBackend() {
  const endpoints = [];
  const files = [];
  (function walk(d) {
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.endsWith('Controller.java')) files.push(p);
    }
  })(BE_CTRL);

  for (const fp of files) {
    const src = fs.readFileSync(fp, 'utf8');
    const file = path.relative(ROOT, fp).replace(/\\/g, '/');
    const clsM = src.match(/@RequestMapping\(\s*(?:"([^"]*)"|value\s*=\s*"([^"]*)")/);
    const clsPath = (clsM && (clsM[1] ?? clsM[2])) || '';
    // 按方法切分：找每个 @*Mapping 前的注释与注解本身
    const methodRe = /@(Get|Post|Put|Delete|Patch)Mapping(?:\(\s*(?:"([^"]*)"|value\s*=\s*"([^"]*)"|value\s*=\s*\{([^}]*)\})\s*\))?/g;
    let m;
    while ((m = methodRe.exec(src))) {
      const method = m[1].toUpperCase();
      let sub = m[2] ?? m[3] ?? '';
      if (m[4]) sub = m[4].split(',')[0].trim().replace(/"/g, '');
      const line = src.slice(0, m.index).split('\n').length;
      const full = normPath('/' + [clsPath.replace(/^\//, ''), sub.replace(/^\//, '')].filter(Boolean).join('/'));
      // 找方法名（注解后第一个 public ... xxx( ）
      const after = src.slice(m.index + m[0].length, m.index + m[0].length + 400);
      const fn = after.match(/public\s+[\w<>,\s\[\]]+\s+(\w+)\s*\(/);
      endpoints.push({ file, line, method, path: full, handler: fn ? fn[1] : '?' });
    }
  }
  return endpoints;
}

/** Part 3: mock 路由清单（web-preview/routes/*.js 里的路由注册） */
function extractMock() {
  const routes = [];
  if (!fs.existsSync(MOCK_DIR)) return routes;
  for (const f of fs.readdirSync(MOCK_DIR)) {
    if (!f.endsWith('.js')) continue;
    const src = fs.readFileSync(path.join(MOCK_DIR, f), 'utf8');
    // 常见模式：app.get('/api/xxx', ...) / router.get('/api/xxx') / route('GET', '/api/xxx')
    const re = /(?:app|router|server)\.(get|post|put|delete|patch)\(\s*[`'"]([^`'"]+)[`'"]/gi;
    let m;
    while ((m = re.exec(src))) {
      const line = src.slice(0, m.index).split('\n').length;
      routes.push({ file: `web-preview/routes/${f}`, line, method: m[1].toUpperCase(), path: normPath(m[2]) });
    }
  }
  return routes;
}

const fe = extractFrontend();
const be = extractBackend();
const mock = extractMock();

const feSet = new Set(fe.map((c) => `${c.method} ${c.path}`));
const beSet = new Set(be.map((e) => `${e.method} ${e.path}`));
const mockSet = new Set(mock.map((r) => `${r.method} ${r.path}`));

// 前端调了但后端没有（去掉 /api 前缀差异后再比）
function stripApi(p) { return p.replace(/^\/api/, ''); }
const beNorm = new Set([...beSet].map((s) => { const [m, p] = s.split(' '); return `${m} ${stripApi(p)}`; }));
const feNorm = new Set([...feSet].map((s) => { const [m, p] = s.split(' '); return `${m} ${stripApi(p)}`; }));
const mockNorm = new Set([...mockSet].map((s) => { const [m, p] = s.split(' '); return `${m} ${stripApi(p)}`; }));

const feOnly = [...feNorm].filter((s) => !beNorm.has(s));       // 前端调用，后端无 → 404 风险
const beOnly = [...beNorm].filter((s) => !feNorm.has(s));       // 后端有，前端无 → 死接口
const mockOnly = [...mockNorm].filter((s) => !beNorm.has(s));   // mock 有，后端无 → 演示与真实脱节
const mockMissing = [...beNorm].filter((s) => !mockNorm.has(s)); // 后端有，mock 无 → 演示缺接口

const out = {
  counts: { frontendCalls: fe.length, backendEndpoints: be.length, mockRoutes: mock.length, feOnly: feOnly.length, beOnly: beOnly.length, mockOnly: mockOnly.length, mockMissing: mockMissing.length },
  frontendCalls: fe,
  backendEndpoints: be,
  mockRoutes: mock,
  feOnly, beOnly, mockOnly, mockMissing,
};
fs.writeFileSync(path.join(__dirname, 'contract_raw.json'), JSON.stringify(out, null, 1));

console.log('=== 前后端契约审查 · Part A endpoint 集合 ===');
console.log(`前端 API 调用 ${out.counts.frontendCalls} 处 / 后端 endpoint ${out.counts.backendEndpoints} 个 / mock 路由 ${out.counts.mockRoutes} 条`);
console.log(`\n前端调用但后端不存在（404 风险）: ${feOnly.length}`);
feOnly.slice(0, 40).forEach((s) => console.log('  ✗', s));
console.log(`\n后端存在但前端未调用（潜在死接口）: ${beOnly.length}`);
beOnly.slice(0, 25).forEach((s) => console.log('  ·', s));
console.log(`\nmock 有但后端无（演示与真实脱节）: ${mockOnly.length}`);
mockOnly.slice(0, 15).forEach((s) => console.log('  !', s));
console.log(`\n后端有但 mock 无（演示缺接口）: ${mockMissing.length}`);
mockMissing.slice(0, 25).forEach((s) => console.log('  ?', s));
