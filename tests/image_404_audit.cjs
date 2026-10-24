'use strict';
/**
 * 商品图数据质量审计（P0-1 验收）
 * 1) 扫描种子/运行时状态里引用的 /products/*.jpg|png，检查主图与 -300/-600 三格式变体是否齐全
 * 2) 校验扩展名与内容一致（PNG 内容伪装 .jpg = 不合格）
 * 3) 校验尺寸：主图与 -600 变体实际宽度 ≥ 600
 *
 * 用法: node tests/image_404_audit.cjs
 */
const fs = require('fs');
const path = require('path');

const ROOT = path.join(__dirname, '..');
const PRODUCTS = path.join(ROOT, 'web-preview', 'products');
const SOURCES = [
  path.join(ROOT, 'web-preview', 'data', 'seed.js'),
  path.join(ROOT, 'web-preview', 'data', 'state.json'),
  path.join(ROOT, 'app-data', 'state.json')
];
const EXT = ['jpg', 'webp', 'avif'];

function contentFormat(file) {
  const b = fs.readFileSync(file);
  if (b.slice(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return 'png';
  if (b[0] === 0xff && b[1] === 0xd8) return 'jpg';
  if (b.slice(0, 4).toString() === 'RIFF' && b.slice(8, 12).toString() === 'WEBP') return 'webp';
  if (b.slice(4, 12).toString().includes('ftyp')) return 'avif';
  return '?';
}

function imageWidth(file) {
  const b = fs.readFileSync(file);
  if (b.toString('hex', 0, 8) === '89504e470d0a1a0a') return b.readUInt32BE(16);
  if (b[0] === 0xff && b[1] === 0xd8) {
    let i = 2;
    while (i < b.length - 9) {
      if (b[i] !== 0xff) { i++; continue; }
      const m = b[i + 1];
      if (m >= 0xc0 && m <= 0xcf && m !== 0xc4 && m !== 0xc8 && m !== 0xcc) return b.readUInt16BE(i + 7);
      i += 2 + b.readUInt16BE(i + 2);
    }
  }
  if (b.slice(0, 4).toString() === 'RIFF' && b.slice(8, 12).toString() === 'WEBP') {
    const chunk = b.toString('ascii', 12, 16);
    if (chunk === 'VP8X') return 1 + b.readUIntLE(24, 3);
    if (chunk === 'VP8 ') return b.readUInt16LE(26) & 0x3fff;
    if (chunk === 'VP8L') {
      const bits = b.readUInt32LE(21);
      return 1 + (bits & 0x3fff);
    }
    return 0;
  }
  if (b.slice(4, 12).toString().includes('ftyp')) {
    const idx = b.indexOf('ispe');
    return idx >= 0 ? b.readUInt32BE(idx + 8) : 0;
  }
  return 0;
}

const refs = new Set();
for (const src of SOURCES) {
  if (!fs.existsSync(src)) continue;
  const text = fs.readFileSync(src, 'utf8');
  for (const m of text.matchAll(/\/products\/([\w.-]+\.(?:jpg|jpeg|png))/g)) refs.add(m[1]);
}

let missing = 0, mismatched = 0, small = 0;
console.log(`引用主图: ${refs.size} 个（来源 ${SOURCES.filter(fs.existsSync).length} 份）`);

for (const ref of [...refs].sort()) {
  const base = ref.replace(/\.\w+$/, '');
  const isUpload = base.startsWith('p_');
  const main = path.join(PRODUCTS, ref);
  if (!fs.existsSync(main)) {
    console.log(`  ✘ 主图缺失 ${ref}`); missing++; continue;
  }
  const expect = ref.endsWith('.png') ? 'png' : 'jpg';
  if (contentFormat(main) !== expect) {
    console.log(`  ✘ 扩展名/内容不符 ${ref}（实际 ${contentFormat(main)}）`); mismatched++;
  }
  if (imageWidth(main) < 600) {
    console.log(`  ✘ 主图过小 ${ref}（${imageWidth(main)}px < 600）`); small++;
  }
  if (isUpload) continue;
  for (const w of [300, 600]) {
    for (const ext of EXT) {
      const f = path.join(PRODUCTS, `${base}-${w}.${ext}`);
      if (!fs.existsSync(f)) { console.log(`  ✘ 变体缺失 ${base}-${w}.${ext}`); missing++; continue; }
      if (ext === 'jpg' && contentFormat(f) !== 'jpg') { console.log(`  ✘ 变体格式不符 ${base}-${w}.jpg`); mismatched++; }
      if (w === 600 && imageWidth(f) < 600) { console.log(`  ✘ 假 600 ${base}-600.${ext}（${imageWidth(f)}px）`); small++; }
    }
  }
}

const bad = missing + mismatched + small;
console.log(`\n结果: 缺失 ${missing} / 格式不符 ${mismatched} / 尺寸不足 ${small}`);
if (bad) { console.log('FAIL: 图片 404 或质量问题未清零'); process.exit(1); }
console.log('PASS: 图片 404=0，主图 ≥600px，扩展名与内容一致');
