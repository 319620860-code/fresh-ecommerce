#!/usr/bin/env node
/**
 * compatibility_audit.cjs — 浏览器兼容矩阵静态扫描
 * 扫描 frontend/src 下 .vue/.css/.scss 中的「危险 CSS 特性」，
 * 结合硬编码的 caniuse 支持矩阵计算兼容风险，并检测缺失的厂商前缀。
 *
 * 产出：tests/compat_raw.json（机器可读）+ 控制台矩阵
 */
const fs = require('fs');
const path = require('path');

const SRC = path.resolve(__dirname, '../frontend/src');
const OUT = path.resolve(__dirname, 'compat_raw.json');

const EXT = new Set(['.vue', '.css', '.scss', '.less', '.sass']);

// ---- 特性定义：正则 + 支持矩阵 + 风险 + 修复建议 ----
// support: 各引擎最低支持版本；null 表示需前缀/无原生支持
const FEATURES = [
  {
    id: 'flex-gap',
    label: 'Flexbox gap（flex 容器用 gap）',
    // 匹配 flex 上下文中 gap 用法：粗略匹配 "gap:" 出现于含 display:flex 附近，这里统计全部 gap 用法
    re: /\bgap\s*:/,
    needsPrefix: false,
    support: { chrome: '84', edge: '84', firefox: '63', safari: '14.1', ios: '14.5' },
    risk: 'high',
    fix: '旧 Safari/iOS(<14.1/14.5) 不支持 flex gap。构建期无法加前缀，需用 postcss-gap-properties 降级为 margin，或对关键布局手写 @supports not (gap:1px) 兜底。',
  },
  {
    id: 'grid-gap',
    label: 'CSS Grid gap（grid 容器用 gap）',
    re: /grid-template-columns|grid-template-rows/,
    needsPrefix: false,
    support: { chrome: '57', edge: '16', firefox: '52', safari: '10.1', ios: '10.3' },
    risk: 'low',
    fix: 'Grid 早已广泛支持，无兼容问题。',
  },
  {
    id: 'backdrop-filter',
    label: 'backdrop-filter（毛玻璃）',
    re: /backdrop-filter\s*:/,
    prefix: '-webkit-backdrop-filter',
    support: { chrome: '76', edge: '79', firefox: '103', safari: '9 (需 -webkit-)', ios: '9 (需 -webkit-)' },
    risk: 'medium',
    fix: 'Safari/iOS 必须带 -webkit-backdrop-filter 前缀，否则整块背景模糊失效（背景变透明/错乱）。加 autoprefixer 自动补全。',
  },
  {
    id: 'sticky',
    label: 'position: sticky',
    re: /position\s*:\s*sticky/,
    prefix: 'position: -webkit-sticky',
    support: { chrome: '56', edge: '16', firefox: '52', safari: '6.1 (需 -webkit-)', ios: '6.1 (需 -webkit-)' },
    risk: 'low',
    fix: '旧 Safari(<13) 需 -webkit-sticky 值前缀。加 autoprefixer 自动补全。',
  },
  {
    id: 'aspect-ratio',
    label: 'aspect-ratio（宽高比锁定）',
    re: /aspect-ratio\s*:/,
    needsPrefix: false,
    support: { chrome: '88', edge: '88', firefox: '89', safari: '15', ios: '15' },
    risk: 'medium',
    fix: 'Safari/iOS(<15) 不支持。用 padding-top 百分比 hack 兜底，或接受在旧端比例失真。',
  },
  {
    id: 'inset',
    label: 'inset 简写（inset:0 定位）',
    re: /\binset\s*:/,
    needsPrefix: false,
    support: { chrome: '87', edge: '87', firefox: '66', safari: '14.1', ios: '14.5' },
    risk: 'low',
    fix: '旧 Safari(<14.1) 不支持 inset 简写。可展开为 top/right/bottom/left，autoprefixer 不处理，需手写或接受的局限。',
  },
  {
    id: 'clamp',
    label: 'clamp() 流式取值',
    re: /clamp\s*\(/,
    needsPrefix: false,
    support: { chrome: '79', edge: '79', firefox: '75', safari: '13.1', ios: '13.4' },
    risk: 'low',
    fix: '现代浏览器均支持，无兼容问题。',
  },
  {
    id: 'css-minmax',
    label: 'minmax() / min() / max() 函数',
    re: /(minmax|[^a-z]min\s*\(|[^a-z]max\s*\()/,
    needsPrefix: false,
    support: { chrome: '57', edge: '16', firefox: '52', safari: '10.1', ios: '10.3' },
    risk: 'low',
    fix: 'Grid minmax() 与 CSS min()/max() 早已支持。',
  },
  {
    id: 'css-vars',
    label: 'CSS 自定义属性（var()）',
    re: /var\s*\(--/,
    needsPrefix: false,
    support: { chrome: '49', edge: '15', firefox: '31', safari: '9.1', ios: '9.3' },
    risk: 'low',
    fix: '广泛支持；IE 不支持但不在目标范围。',
  },
  {
    id: 'env-safe',
    label: 'env() 安全区（刘海屏）',
    re: /env\s*\(/,
    needsPrefix: false,
    support: { chrome: '69', edge: '69', firefox: '68', safari: '11.1', ios: '11.1' },
    risk: 'low',
    fix: '需配合 constant() 旧写法兜底刘海屏；无 env 时回退默认值即可。',
  },
  {
    id: 'has-selector',
    label: ':has() 父选择器',
    re: /:has\s*\(/,
    needsPrefix: false,
    support: { chrome: '105', edge: '105', firefox: '121', safari: '15.4', ios: '15.4' },
    risk: 'none',
    fix: '本项目未使用。',
  },
  {
    id: 'color-mix',
    label: 'color-mix()',
    re: /color-mix\s*\(/,
    needsPrefix: false,
    support: { chrome: '111', edge: '111', firefox: '113', safari: '16.2', ios: '16.2' },
    risk: 'none',
    fix: '本项目未使用。',
  },
];

function walk(dir, acc = []) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p, acc);
    else if (EXT.has(path.extname(e.name))) acc.push(p);
  }
  return acc;
}

const files = walk(SRC);
const findings = [];
let totalUnprefixedRisk = 0;

for (const f of FEATURES) {
  const hitFiles = [];
  let occurrences = 0;
  let unprefixedFiles = 0;
  for (const fp of files) {
    const txt = fs.readFileSync(fp, 'utf8');
    const hasFeature = f.re.test(txt);
    if (!hasFeature) continue;
    const occ = (txt.match(f.re) || []).length;
    occurrences += occ;
    const hasPrefix = f.prefix ? txt.includes(f.prefix) : true;
    if (f.prefix && !hasPrefix) unprefixedFiles++;
    const rel = path.relative(SRC, fp).replace(/\\/g, '/');
    hitFiles.push({ file: rel, occ, unprefixed: f.prefix && !hasPrefix });
  }
  if (!hitFiles.length) {
    findings.push({ id: f.id, label: f.label, used: false, risk: f.risk === 'none' ? 'none' : 'none', support: f.support, fix: f.fix });
    continue;
  }
  const filesMissingPrefix = hitFiles.filter((h) => h.unprefixed).map((h) => h.file);
  if (f.prefix && filesMissingPrefix.length) totalUnprefixedRisk += filesMissingPrefix.length;
  findings.push({
    id: f.id,
    label: f.label,
    used: true,
    filesCount: hitFiles.length,
    occurrences,
    support: f.support,
    risk: f.risk,
    prefix: f.prefix || null,
    filesMissingPrefix,
    fix: f.fix,
    samples: hitFiles.slice(0, 8),
  });
}

const summary = {
  scannedFiles: files.length,
  generatedAt: new Date().toISOString(),
  totals: {
    usedFeatures: findings.filter((f) => f.used).length,
    highRisk: findings.filter((f) => f.used && f.risk === 'high').map((f) => f.id),
    mediumRisk: findings.filter((f) => f.used && f.risk === 'medium').map((f) => f.id),
    lowRisk: findings.filter((f) => f.used && f.risk === 'low').map((f) => f.id),
    filesMissingPrefix: totalUnprefixedRisk,
  },
  findings,
};

fs.writeFileSync(OUT, JSON.stringify(summary, null, 2), 'utf8');

// ---- 控制台矩阵 ----
const R = { high: '🔴 高', medium: '🟡 中', low: '🟢 低', none: '⚪ 无' };
console.log('=== 浏览器兼容矩阵扫描 ===');
console.log(`扫描文件: ${files.length} 个 (.vue/.css/.scss)`);
console.log('特性 | 命中文件 | 出现次数 | 风险 | Safari/iOS 最低 | 缺前缀文件');
console.log('-'.repeat(110));
for (const f of findings) {
  if (!f.used) { console.log(`${f.label.padEnd(38)} | 未使用 | - | - | - | -`); continue; }
  const sup = f.support;
  const supStr = `S${sup.safari || '-'}/iOS${sup.ios || '-'}`;
  const miss = f.filesMissingPrefix ? f.filesMissingPrefix.length : 0;
  console.log(`${f.label.padEnd(36)} | ${String(f.filesCount).padStart(4)} | ${String(f.occurrences).padStart(5)} | ${R[f.risk].padEnd(4)} | ${supStr.padEnd(18)} | ${miss}`);
}
console.log('-'.repeat(110));
console.log(`高风险: ${summary.totals.highRisk.join(', ') || '无'}`);
console.log(`中风险: ${summary.totals.mediumRisk.join(', ') || '无'}`);
console.log(`缺厂商前缀文件合计: ${totalUnprefixedRisk}`);
console.log(`原始数据已写入: ${OUT}`);
