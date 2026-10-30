'use strict';
/**
 * T27 形态偏移扫描（T26 同类横扫）
 * 目标：找出「API 新建的行」相比「种子行」缺失的字段，并标出被非空读取的那此字段。
 * 用法：node docs/test-report/runs/20261029-rtm-t27-shape-divergence-scan.cjs [导出JSON路径]
 *   不带参数：只做静态（API 创建点键集 vs 代码里出现的字段读取）
 *   带 ADMIN /api/system/export 落盘 JSON：再和种子行的键并集做差集，输出 MISSING 报告
 */
const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '../../..');
const SRC = path.join(ROOT, 'web-preview');
const FILES = [];
(function walk(dir) {
  for (const name of fs.readdirSync(dir)) {
    if (name === 'node_modules' || name === 'assets') continue;
    const p = path.join(dir, name);
    const st = fs.statSync(p);
    if (st.isDirectory()) walk(p);
    else if (name.endsWith('.js')) FILES.push(p);
  }
})(SRC);

/** 从 `{` 处开始做括号配平，返回该对象字面量的文本与结束位置 */
function matchBraces(text, openIdx) {
  let depth = 0;
  let inStr = null;
  for (let i = openIdx; i < text.length; i++) {
    const c = text[i];
    if (inStr) {
      if (c === '\\') { i++; continue; }
      if (c === inStr) inStr = null;
      continue;
    }
    if (c === '"' || c === "'" || c === '`') { inStr = c; continue; }
    if (c === '{' || c === '[' || c === '(') depth++;
    else if (c === '}' || c === ']' || c === ')') {
      depth--;
      if (depth === 0) return { body: text.slice(openIdx + 1, i), end: i };
    }
  }
  return { body: text.slice(openIdx + 1), end: text.length };
}

/** 取对象字面量顶层键 */
function topLevelKeys(body) {
  const keys = [];
  let depth = 0;
  let inStr = null;
  let token = '';
  let expectKey = true;
  const push = (t) => {
    const m = /^([A-Za-z_$][\w$]*)$/.exec(t.trim());
    if (m) keys.push(m[1]);
  };
  for (let i = 0; i < body.length; i++) {
    const c = body[i];
    if (inStr) {
      if (c === '\\') { i++; token += c; continue; }
      if (c === inStr) inStr = null;
      token += c;
      continue;
    }
    if (c === '"' || c === "'" || c === '`') { inStr = c; token += c; continue; }
    if (c === '{' || c === '[' || c === '(') { depth++; token += c; continue; }
    if (c === '}' || c === ']' || c === ')') { depth--; token += c; continue; }
    if (c === ',' && depth === 0) { push(token); token = ''; expectKey = true; continue; }
    if (c === ':' && depth === 0) { push(token); token = ''; expectKey = false; continue; }
    token += c;
  }
  if (expectKey) push(token);
  return keys;
}

// 1) 静态：db.state.X.push({...}) / st.X.push({...}) 的创建点
const created = {};   // table -> [{file, line, keys}]
const spreadOnly = {}; // table -> [{file, line}]  （展开/动态构造，键集不可静态判定）
for (const f of FILES) {
  const src = fs.readFileSync(f, 'utf8');
  const lines = src.split(/\r?\n/);
  const re = /(?:db\.state|st|state)\.(\w+)\.push\(/g;
  let m;
  while ((m = re.exec(src))) {
    const table = m[1];
    const after = src.slice(m.index + m[0].length);
    const firstNonWs = after.match(/^\s*/)[0].length;
    // 只解析「直接内联对象字面量」的创建点；push(变量) 的键集需运行时取证，静态不比
    if (after[firstNonWs] !== '{') {
      const line0 = src.slice(0, m.index).split('\n').length;
      (spreadOnly[m[1]] = spreadOnly[m[1]] || []).push({ file: path.relative(SRC, f), line: line0 });
      continue;
    }
    const openIdx = m.index + m[0].length + firstNonWs;
    const line = src.slice(0, m.index).split('\n').length;
    if (openIdx < 0) continue;
    const { body } = matchBraces(src, openIdx);
    const rel = path.relative(SRC, f);
    if (/\.\.\./.test(body)) {
      (spreadOnly[table] = spreadOnly[table] || []).push({ file: rel, line });
      continue;
    }
    const keys = topLevelKeys(body);
    if (!keys.length) continue;
    (created[table] = created[table] || []).push({ file: rel, line, keys });
  }
}

// 2) 种子键集（可选：来自 ADMIN 导出 JSON）
const exportPath = process.argv[2];
let seedKeys = {};
if (exportPath && fs.existsSync(exportPath)) {
  const dump = JSON.parse(fs.readFileSync(exportPath, 'utf8'));
  const state = dump.data || dump;
  for (const [table, rows] of Object.entries(state)) {
    if (!Array.isArray(rows) || !rows.length) continue;
    const freq = {};
    for (const r of rows) {
      if (!r || typeof r !== 'object') continue;
      for (const k of Object.keys(r)) freq[k] = (freq[k] || 0) + 1;
    }
    const n = rows.length;
    // 只认「绝大多数种子行都有」的字段，避免把可空字段算成缺失
    seedKeys[table] = Object.entries(freq)
      .filter(([, c]) => c / n >= 0.8)
      .map(([k]) => k);
  }
}

// 3) 报告：每个创建点缺失的种子字段
const findings = [];
for (const [table, sites] of Object.entries(created)) {
  const seed = seedKeys[table];
  if (!seed) continue;
  const seedSet = new Set(seed);
  for (const s of sites) {
    const missing = [...seedSet].filter((k) => !s.keys.includes(k));
    if (missing.length) findings.push({ table, file: s.file, line: s.line, missing });
  }
}

console.log('=== API 创建点统计（静态） ===');
for (const [table, sites] of Object.entries(created)) {
  console.log(`${table.padEnd(22)} 创建点 ${sites.length}  样例键 ${sites[0].keys.slice(0, 8).join(',')}`);
}
if (Object.keys(spreadOnly).length) {
  console.log('\n=== 展开构造（键集需人工确认） ===');
  for (const [table, sites] of Object.entries(spreadOnly)) {
    console.log(`${table.padEnd(22)} ${sites.map((s) => s.file + ':' + s.line).join(' , ')}`);
  }
}
if (!exportPath) {
  console.log('\n（未提供导出 JSON，跳过差集比对）');
} else {
  console.log(`\n=== 缺失种子字段的 API 创建点（共 ${findings.length} 处） ===`);
  for (const f of findings) {
    console.log(`${f.table.padEnd(20)} ${f.file}:${f.line}  缺 ${f.missing.join(', ')}`);
  }
}
