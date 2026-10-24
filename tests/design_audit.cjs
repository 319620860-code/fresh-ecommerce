#!/usr/bin/env node
/**
 * design_audit.cjs — 全站设计一致性静态审计
 * 扫描 frontend/src 下所有 .vue 的 <style> 块与 .css 文件，检测：
 *   D1 硬编码色值（未走 var(--*) 的 hex/rgb，按色值频次聚合）
 *   D2 散落字号（font-size 非 token 且 px 不在已登记字阶白名单）
 *   D3 散落圆角（border-radius 非 token 且 px 不在白名单）
 *   D4 散落阴影（box-shadow 非 token）
 *   D5 !important 滥用
 *   D6 重复样式模式（同选择器在多文件重复定义 ≥3 次）
 * 输出：design_raw.json + 控制台摘要
 */
const fs = require('fs');
const path = require('path');

const SRC = path.resolve(__dirname, '..', 'frontend', 'src');
const TOKEN_FILE = path.join(SRC, 'styles', 'index.css');

// 已登记字阶白名单（含 11px 历史遗留与少量 hero 大字，不报；其余 px 一律报散落）
const FS_WHITELIST = new Set([11, 12, 13, 14, 15, 16, 18, 20, 22, 24, 26, 28, 30, 32, 36, 40, 48, 56, 64]);
const RADIUS_WHITELIST = new Set([4, 6, 8, 10, 12, 14, 16, 20, 999, 50, 2]);

/** 递归收集所有样式文件（.vue 提取 style 块内容，.css 直接读） */
function collectStyleFiles(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...collectStyleFiles(p));
    else if (entry.name.endsWith('.vue')) {
      const src = fs.readFileSync(p, 'utf8');
      const blocks = [...src.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/g)];
      if (blocks.length) {
        out.push({ file: path.relative(SRC, p), css: blocks.map((b) => b[1]).join('\n'), isToken: false });
      }
    } else if (entry.name.endsWith('.css')) {
      const isToken = path.resolve(p) === TOKEN_FILE;
      out.push({ file: path.relative(SRC, p), css: fs.readFileSync(p, 'utf8'), isToken });
    }
  }
  return out;
}

/** 去掉注释，避免注释里的示例色值被误报 */
function stripComments(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

function audit() {
  const files = collectStyleFiles(SRC);
  const colors = {}; // hex -> { count, files:Set }
  const rgbColors = {}; // rgba(...) 规范字符串 -> count
  const fsByFile = []; // { file, items:[{line,value,text}] }
  const radiusByFile = [];
  const shadowByFile = [];
  const important = []; // { file, count }
  const selectors = {}; // selector -> files:Set

  for (const { file, css, isToken } of files) {
    const clean = stripComments(css);
    if (isToken) continue; // token 定义文件本身不审

    const lines = clean.split('\n');
    const fsItems = [], radiusItems = [], shadowItems = [];
    let impCount = 0;

    lines.forEach((line, i) => {
      // D1 硬编码 hex 色值（var() 内的不匹配，因为 var 不含 #）
      const hexes = line.match(/#[0-9a-fA-F]{3,8}\b/g) || [];
      for (const h of hexes) {
        // #fff 归一化为 #ffffff 便于聚合
        const norm = h.length === 4 ? '#' + h[1] + h[1] + h[2] + h[2] + h[3] + h[3] : h.toLowerCase();
        colors[norm] = colors[norm] || { count: 0, files: new Set() };
        colors[norm].count++;
        colors[norm].files.add(file);
      }
      // D1b rgba/rgb 字面量（排除 var() 与 rgba(0,0,0,0) 透明占位）
      const rgbs = line.match(/rgba?\([^)]+\)/g) || [];
      for (const r of rgbs) {
        const norm = r.replace(/\s+/g, '');
        if (/rgba\(0,0,0,0\)/.test(norm)) continue;
        rgbColors[norm] = (rgbColors[norm] || 0) + 1;
      }

      // D2 散落字号
      const fsM = line.match(/font-size:\s*([^;]+);/);
      if (fsM) {
        const v = fsM[1].trim();
        if (v.startsWith('var(')) {
          // var 引用：检查引用的是否是字阶 token
          const name = v.match(/var\((--[a-z0-9-]+)/)?.[1];
          if (name && !/^--fs-/.test(name)) fsItems.push({ line: i + 1, value: v, kind: 'var-non-scale' });
        } else {
          const px = parseFloat(v);
          if (!Number.isNaN(px) && /px$/.test(v) && !FS_WHITELIST.has(px)) {
            fsItems.push({ line: i + 1, value: v, kind: 'raw-px' });
          }
        }
      }

      // D3 散落圆角
      const rM = line.match(/border-radius:\s*([^;]+);/);
      if (rM) {
        const v = rM[1].trim();
        if (!v.startsWith('var(')) {
          const nums = [...v.matchAll(/(\d+(?:\.\d+)?)px/g)].map((m) => parseFloat(m[1]));
          if (nums.length && !nums.every((n) => RADIUS_WHITELIST.has(n))) {
            radiusItems.push({ line: i + 1, value: v });
          }
        }
      }

      // D4 散落阴影
      const sM = line.match(/box-shadow:\s*([^;]+);/);
      if (sM && !sM[1].trim().startsWith('var(') && !/^none$/.test(sM[1].trim())) {
        shadowItems.push({ line: i + 1, value: sM[1].trim().slice(0, 70) });
      }

      // D5 !important
      if (/!important/.test(line)) impCount += (line.match(/!important/g) || []).length;
    });

    if (fsItems.length) fsByFile.push({ file, items: fsItems });
    if (radiusItems.length) radiusByFile.push({ file, items: radiusItems });
    if (shadowItems.length) shadowByFile.push({ file, items: shadowItems });
    if (impCount) important.push({ file, count: impCount });

    // D6 选择器重复（粗粒度：取行首选择器）
    const selRe = /^([.#@\[a-zA-Z][^{\n]*)\{/gm;
    let m;
    while ((m = selRe.exec(clean))) {
      const sel = m[1].trim().replace(/\s+/g, ' ');
      if (sel.startsWith('@') || sel.length > 80) continue;
      selectors[sel] = selectors[sel] || new Set();
      selectors[sel].add(file);
    }
  }

  // 聚合输出
  const colorRank = Object.entries(colors)
    .map(([hex, v]) => ({ hex, count: v.count, files: [...v.files] }))
    .sort((a, b) => b.count - a.count);
  const rgbRank = Object.entries(rgbColors).map(([v, c]) => ({ v, count: c })).sort((a, b) => b.count - a.count);
  const dupSelectors = Object.entries(selectors)
    .filter(([, f]) => f.size >= 3)
    .map(([sel, f]) => ({ sel, files: [...f] }))
    .sort((a, b) => b.files.length - a.files.length);

  const report = {
    summary: {
      styleFiles: files.filter((f) => !f.isToken).length,
      hardcodedHexCount: colorRank.reduce((s, c) => s + c.count, 0),
      hardcodedHexUnique: colorRank.length,
      hardcodedRgbCount: rgbRank.reduce((s, c) => s + c.count, 0),
      fsScatterCount: fsByFile.reduce((s, f) => s + f.items.length, 0),
      fsScatterFiles: fsByFile.length,
      radiusScatterCount: radiusByFile.reduce((s, f) => s + f.items.length, 0),
      shadowScatterCount: shadowByFile.reduce((s, f) => s + f.items.length, 0),
      importantCount: important.reduce((s, f) => s + f.count, 0),
      dupSelectorGroups: dupSelectors.length,
    },
    colors: colorRank,
    rgbColors: rgbRank,
    fsScatter: fsByFile,
    radiusScatter: radiusByFile,
    shadowScatter: shadowByFile,
    important,
    dupSelectors,
  };

  fs.writeFileSync(path.join(__dirname, 'design_raw.json'), JSON.stringify(report, null, 1));
  return report;
}

const r = audit();
console.log('=== 全站设计一致性审计 ===');
console.log(`样式文件数（不含 token 定义）: ${r.summary.styleFiles}`);
console.log(`D1 硬编码 hex 色值: ${r.summary.hardcodedHexCount} 处 / ${r.summary.hardcodedHexUnique} 种`);
console.log(`D1b 硬编码 rgb/rgba: ${r.summary.hardcodedRgbCount} 处`);
console.log(`D2 散落字号: ${r.summary.fsScatterCount} 处 / ${r.summary.fsScatterFiles} 个文件`);
console.log(`D3 散落圆角: ${r.summary.radiusScatterCount} 处`);
console.log(`D4 散落阴影: ${r.summary.shadowScatterCount} 处`);
console.log(`D5 !important: ${r.summary.importantCount} 处`);
console.log(`D6 跨文件重复选择器: ${r.summary.dupSelectorGroups} 组`);
console.log('\n--- 高频硬编码色 Top 15 ---');
r.colors.slice(0, 15).forEach((c) => console.log(`  ${c.hex}  ×${c.count}  ${c.files.slice(0, 3).join(', ')}`));
