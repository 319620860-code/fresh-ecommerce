#!/usr/bin/env node
/**
 * coverage_audit.cjs — 接口测试覆盖统计
 * 后端 145 endpoint vs tests/ 下所有 e2e 脚本（.cjs/.py）实际请求过的路径
 */
const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const contract = require('./contract_raw.json');
const endpoints = contract.backendEndpoints;

/** 归一化路径：${x} / {id} / :id / 纯数字段 → {param}，query 剥离 */
function norm(p) {
  return p
    .replace(/\$\{[^}]*\}/g, '{param}')
    .replace(/\{[^}]*\}/g, '{param}')
    .replace(/:(\w+)/g, '{param}')
    .replace(/\/\d+/g, '/{param}')
    .replace(/%\(\w+\)s/g, '{param}')
    .replace(/%[sd]/g, '{param}')
    .replace(/([a-zA-Z])\{param\}/g, '$1')
    .split('?')[0]
    .replace(/\/+$/, '') || '/';
}

/** 从测试文件提取 URL 字面量 */
function extractTestPaths() {
  const dirs = [path.join(ROOT, 'tests'), path.join(ROOT, 'backend', 'src', 'test')];
  const files = [];
  (function walk(d) {
    if (!fs.existsSync(d)) return;
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p);
      else if (/\.(cjs|js|py)$/.test(e.name)) files.push(p);
    }
  })(dirs[0]);
  (function walk(d) {
    if (!fs.existsSync(d)) return;
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p);
      else if (/\.(java)$/.test(e.name)) files.push(p);
    }
  })(dirs[1]);

  // 后端 endpoint 的路径段集合（用于匹配测试里的裸路径）
  const segs = new Set();
  endpoints.forEach((e) => e.path.split('/').filter(Boolean).forEach((s) => { if (!s.startsWith('{')) segs.add(s); }));
  const segAlt = [...segs].sort((a, b) => b.length - a.length).map((s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('|');

  const hits = new Map(); // normPath -> Set(file)
  const addHit = (p, file) => {
    const k = norm(p);
    if (!hits.has(k)) hits.set(k, new Set());
    hits.get(k).add(file);
  };
  for (const fp of files) {
    const src = fs.readFileSync(fp, 'utf8');
    const file = path.relative(ROOT, fp).replace(/\\/g, '/');
    // 模式1：/api/xxx 形式（明确 API 调用；段内允许 ${a.b} 模板变量与查询参数）
    const re1 = new RegExp('/api/((?:' + segAlt + ')(?:/[\\w-.${}%()\\?=&]+)*)', 'g');
    let m;
    while ((m = re1.exec(src))) addHit('/api/' + m[1], file);
    // 模式2：裸路径 '/products' / `${API}/products/%s` 形式（页面遍历或模板拼接，视为间接覆盖）
    const re2 = new RegExp('[\'"`}]/((?:' + segAlt + ')(?:/[^\\s\'"`]+)*)[\'"`]', 'g');
    while ((m = re2.exec(src))) addHit('/api/' + m[1], file);
  }
  return hits;
}

const hits = extractTestPaths();

const covered = [];
const uncovered = [];
endpoints.forEach((e) => {
  const k = `${e.method} ${e.path}`;
  const hitFiles = hits.get(e.path);
  if (hitFiles && hitFiles.size) covered.push({ ...e, testFiles: [...hitFiles] });
  else uncovered.push(e);
});

const out = {
  counts: { total: endpoints.length, covered: covered.length, uncovered: uncovered.length, testFiles: new Set([...hits.values()].flatMap((s) => [...s])).size },
  covered,
  uncovered,
};
fs.writeFileSync(path.join(__dirname, 'coverage_raw.json'), JSON.stringify(out, null, 1));

console.log('=== 接口测试覆盖统计 ===');
console.log(`后端 endpoint ${out.counts.total} 个 | 被 e2e 覆盖 ${out.counts.covered} 个（${(out.counts.covered / out.counts.total * 100).toFixed(0)}%）| 未覆盖 ${out.counts.uncovered} 个`);
console.log(`涉及测试文件 ${out.counts.testFiles} 个`);
console.log('\n未覆盖清单（按 Controller 分组）:');
const byFile = {};
uncovered.forEach((e) => { (byFile[e.file] = byFile[e.file] || []).push(`${e.method} ${e.path}`); });
Object.entries(byFile).sort((a, b) => b[1].length - a[1].length).forEach(([f, list]) => {
  console.log(`  ${f}（${list.length}）`);
  list.slice(0, 8).forEach((x) => console.log('    ·', x));
  if (list.length > 8) console.log(`    ... 另 ${list.length - 8} 个`);
});
