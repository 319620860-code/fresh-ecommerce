'use strict';
/** 零依赖图片尺寸探测：PNG / JPEG / WebP / GIF / SVG（用于商家端商品图巡检） */
const fs = require('fs');

function readHeader(file, len) {
  const fd = fs.openSync(file, 'r');
  try {
    const buf = Buffer.alloc(len);
    const n = fs.readSync(fd, buf, 0, len, 0);
    return buf.subarray(0, n);
  } finally {
    fs.closeSync(fd);
  }
}

function probe(file) {
  let buf;
  try {
    buf = readHeader(file, 64);
  } catch {
    return null;
  }
  if (buf.length < 8) return null;

  // PNG: 89 50 4E 47 0D 0A 1A 0A, IHDR at 16..24
  if (buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47) {
    if (buf.length < 24) return null;
    return { width: buf.readUInt32BE(16), height: buf.readUInt32BE(20), format: 'PNG' };
  }
  // GIF
  if (buf[0] === 0x47 && buf[1] === 0x49 && buf[2] === 0x46) {
    return { width: buf.readUInt16LE(6), height: buf.readUInt16LE(8), format: 'GIF' };
  }
  // JPEG: 扫描 SOF 段
  if (buf[0] === 0xff && buf[1] === 0xd8) {
    const fd = fs.openSync(file, 'r');
    try {
      const size = fs.fstatSync(fd).size;
      const whole = Buffer.alloc(size);
      fs.readSync(fd, whole, 0, size, 0);
      let off = 2;
      while (off + 9 < whole.length) {
        if (whole[off] !== 0xff) { off++; continue; }
        const marker = whole[off + 1];
        if (marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc) {
          return { width: whole.readUInt16BE(off + 7), height: whole.readUInt16BE(off + 5), format: 'JPEG' };
        }
        const segLen = whole.readUInt16BE(off + 2);
        off += 2 + segLen;
      }
      return null;
    } finally {
      fs.closeSync(fd);
    }
  }
  // WebP: RIFF....WEBP
  if (buf.length >= 12 && buf.toString('ascii', 0, 4) === 'RIFF' && buf.toString('ascii', 8, 12) === 'WEBP') {
    const fourcc = buf.toString('ascii', 12, 16);
    if (fourcc === 'VP8 ') {
      return { width: buf.readUInt16LE(26) & 0x3fff, height: buf.readUInt16LE(28) & 0x3fff, format: 'WEBP' };
    }
    if (fourcc === 'VP8L') {
      const b = buf.readUInt32LE(21);
      return { width: (b & 0x3fff) + 1, height: ((b >> 14) & 0x3fff) + 1, format: 'WEBP' };
    }
    if (fourcc === 'VP8X') {
      const w = 1 + (buf[24] | (buf[25] << 8) | (buf[26] << 16));
      const h = 1 + (buf[27] | (buf[28] << 8) | (buf[29] << 16));
      return { width: w, height: h, format: 'WEBP' };
    }
  }
  // SVG: 读全文找 width/height 或 viewBox
  if (buf.toString('ascii', 0, 5).includes('<?xml') || buf.toString('ascii', 0, 4).includes('<svg')) {
    try {
      const text = fs.readFileSync(file, 'utf8').slice(0, 4096);
      const wm = text.match(/<svg[^>]*\bwidth="([\d.]+)/);
      const hm = text.match(/<svg[^>]*\bheight="([\d.]+)/);
      if (wm && hm) return { width: Math.round(parseFloat(wm[1])), height: Math.round(parseFloat(hm[1])), format: 'SVG' };
      const vb = text.match(/viewBox="0 0 ([\d.]+) ([\d.]+)"/);
      if (vb) return { width: Math.round(parseFloat(vb[1])), height: Math.round(parseFloat(vb[2])), format: 'SVG' };
      return null;
    } catch {
      return null;
    }
  }
  return null;
}

module.exports = { probe };
