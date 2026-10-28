'use strict';
/**
 * 商品图背景去除（纯 JS / 零第三方依赖，对齐后端 BackgroundRemover）。
 *
 * 算法与 Java 版逐段对应：四边采样 + 确定性 K-Means 背景建模 → 容差估计 →
 * 软阈值 alpha → 3x3 多数表决去噪 → 四边泛洪补洞 → 两轮 3x3 羽化 → PNG 输出。
 *
 * 边界：演示镜像没有图像解码库，像素层只实现 PNG（8bit，灰度/RGB/调色板/带 alpha，
 * 非隔行）；JPG / WebP 由调用方返回明确的业务提示，Java 后端为完整能力。
 */
const zlib = require('zlib');

const K = 4;
const KMEANS_ITERS = 12;
const MAX_BORDER_SAMPLES = 24000;
const TOL_FLOOR = 10;
const TOL_CEIL = 60;
const TOL_FACTOR = 2.2;
const SOFT_WIDTH = 2.5;
const MIN_SIDE = 16;
const ALPHA_TRANSPARENT = 32;
/** 解码后像素上限（4096×4096，RGBA 约 64MB）：挡住「小体积高压缩比」的解压炸弹 */
const MAX_PIXELS = 16 * 1024 * 1024;

const PNG_SIG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

const CRC_TABLE = (() => {
  const t = new Int32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c;
  }
  return t;
})();

function crc32(buf) {
  let c = -1;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ -1) >>> 0;
}

function isPng(buf) {
  return buf.length > 8 && buf.subarray(0, 8).equals(PNG_SIG);
}

/** PNG → { width, height, data(RGBA) }；仅 8bit、非隔行 */
function decodePng(buf) {
  if (!isPng(buf)) throw new Error('PNG_SIGNATURE');
  let pos = 8;
  let w = 0;
  let h = 0;
  let depth = 0;
  let colorType = -1;
  let interlace = 0;
  let palette = null;
  let trns = null;
  const idat = [];
  while (pos + 12 <= buf.length) {
    const len = buf.readUInt32BE(pos);
    const type = buf.toString('ascii', pos + 4, pos + 8);
    const data = buf.subarray(pos + 8, pos + 8 + len);
    pos += 12 + len;
    if (type === 'IHDR') {
      w = data.readUInt32BE(0);
      h = data.readUInt32BE(4);
      depth = data[8];
      colorType = data[9];
      interlace = data[12];
    } else if (type === 'PLTE') palette = data;
    else if (type === 'tRNS') trns = data;
    else if (type === 'IDAT') idat.push(data);
    else if (type === 'IEND') break;
  }
  if (!w || !h) throw new Error('PNG_NO_IHDR');
  if (w * h > MAX_PIXELS) throw new Error('PNG_TOO_LARGE');
  if (depth !== 8) throw new Error('PNG_DEPTH');
  if (interlace !== 0) throw new Error('PNG_INTERLACE');
  const channels = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[colorType];
  if (!channels) throw new Error('PNG_COLOR_TYPE');
  if (colorType === 3 && !palette) throw new Error('PNG_NO_PALETTE');

  // 解压输出按 IHDR 期望尺寸封顶：超出的 IDAT 直接抛错，不再吃满内存
  const raw = zlib.inflateSync(Buffer.concat(idat), { maxOutputLength: (w * channels + 1) * h });
  const bpp = channels;
  const stride = w * bpp;
  if (raw.length < (stride + 1) * h) throw new Error('PNG_TRUNCATED');
  const out = Buffer.alloc(w * h * 4);
  let prev = Buffer.alloc(stride);
  let off = 0;
  for (let y = 0; y < h; y++) {
    const filter = raw[off++];
    const line = Buffer.from(raw.subarray(off, off + stride));
    off += stride;
    for (let i = 0; i < stride; i++) {
      const a = i >= bpp ? line[i - bpp] : 0;
      const b = prev[i];
      const c = i >= bpp ? prev[i - bpp] : 0;
      let v = line[i];
      if (filter === 1) v += a;
      else if (filter === 2) v += b;
      else if (filter === 3) v += (a + b) >> 1;
      else if (filter === 4) {
        const p = a + b - c;
        const pa = Math.abs(p - a);
        const pb = Math.abs(p - b);
        const pc = Math.abs(p - c);
        v += pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
      } else if (filter !== 0) throw new Error('PNG_FILTER');
      line[i] = v & 0xff;
    }
    for (let x = 0; x < w; x++) {
      const o = (y * w + x) * 4;
      if (colorType === 2) {
        out[o] = line[x * 3];
        out[o + 1] = line[x * 3 + 1];
        out[o + 2] = line[x * 3 + 2];
        out[o + 3] = 255;
      } else if (colorType === 6) {
        out[o] = line[x * 4];
        out[o + 1] = line[x * 4 + 1];
        out[o + 2] = line[x * 4 + 2];
        out[o + 3] = line[x * 4 + 3];
      } else if (colorType === 0) {
        const g = line[x];
        out[o] = out[o + 1] = out[o + 2] = g;
        out[o + 3] = 255;
      } else if (colorType === 4) {
        const g = line[x * 2];
        out[o] = out[o + 1] = out[o + 2] = g;
        out[o + 3] = line[x * 2 + 1];
      } else {
        const idx = line[x];
        out[o] = palette[idx * 3] || 0;
        out[o + 1] = palette[idx * 3 + 1] || 0;
        out[o + 2] = palette[idx * 3 + 2] || 0;
        out[o + 3] = trns && idx < trns.length ? trns[idx] : 255;
      }
    }
    prev = line;
  }
  return { width: w, height: h, data: out };
}

function pngChunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length, 0);
  const t = Buffer.from(type, 'ascii');
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(Buffer.concat([t, data])), 0);
  return Buffer.concat([len, t, data, crc]);
}

/** { width, height, data(RGBA) } → 8bit RGBA PNG */
function encodePng(width, height, rgba) {
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (stride + 1)] = 0;
    rgba.copy(raw, y * (stride + 1) + 1, y * stride, y * stride + stride);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  return Buffer.concat([
    PNG_SIG,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    pngChunk('IEND', Buffer.alloc(0))
  ]);
}

function dist2(r, g, b, c) {
  const dr = r - c[0];
  const dg = g - c[1];
  const db = b - c[2];
  return dr * dr + dg * dg + db * db;
}

/** 确定性 K-Means：等步长取初始色心，空簇保持原色心（与 Java 版一致） */
function kMeans(samples, k, iters) {
  const cent = [];
  const stride = Math.max(1, Math.floor(samples.length / k));
  for (let j = 0; j < k; j++) {
    const c = samples[Math.min(samples.length - 1, j * stride)];
    cent.push([c[0], c[1], c[2]]);
  }
  const assign = new Int32Array(samples.length);
  for (let it = 0; it < iters; it++) {
    let changed = false;
    for (let i = 0; i < samples.length; i++) {
      const s = samples[i];
      let best = 0;
      let bd = Infinity;
      for (let j = 0; j < cent.length; j++) {
        const d = dist2(s[0], s[1], s[2], cent[j]);
        if (d < bd) {
          bd = d;
          best = j;
        }
      }
      if (assign[i] !== best) {
        assign[i] = best;
        changed = true;
      }
    }
    if (!changed) break;
    const sr = new Float64Array(k);
    const sg = new Float64Array(k);
    const sb = new Float64Array(k);
    const cnt = new Int32Array(k);
    for (let i = 0; i < samples.length; i++) {
      const j = assign[i];
      const s = samples[i];
      sr[j] += s[0];
      sg[j] += s[1];
      sb[j] += s[2];
      cnt[j]++;
    }
    for (let j = 0; j < k; j++) {
      if (cnt[j] > 0) {
        cent[j][0] = sr[j] / cnt[j];
        cent[j][1] = sg[j] / cnt[j];
        cent[j][2] = sb[j] / cnt[j];
      }
    }
  }
  return cent;
}

function tolerance(samples, cent) {
  const sum = new Float64Array(cent.length);
  const cnt = new Int32Array(cent.length);
  for (const s of samples) {
    let best = 0;
    let bd = Infinity;
    for (let j = 0; j < cent.length; j++) {
      const d = dist2(s[0], s[1], s[2], cent[j]);
      if (d < bd) {
        bd = d;
        best = j;
      }
    }
    sum[best] += Math.sqrt(bd);
    cnt[best]++;
  }
  let maxMean = 0;
  for (let j = 0; j < cent.length; j++) {
    if (cnt[j] > 0) maxMean = Math.max(maxMean, sum[j] / cnt[j]);
  }
  return Math.min(TOL_CEIL, Math.max(TOL_FLOOR, maxMean * TOL_FACTOR));
}

function majorityVote(alpha, w, h) {
  const bin = new Uint8Array(w * h);
  for (let i = 0; i < alpha.length; i++) bin[i] = alpha[i] >= 128 ? 1 : 0;
  for (let y = 1; y < h - 1; y++) {
    for (let x = 1; x < w - 1; x++) {
      const i = y * w + x;
      let cnt = 0;
      for (let dy = -1; dy <= 1; dy++) {
        for (let dx = -1; dx <= 1; dx++) cnt += bin[i + dy * w + dx];
      }
      if (cnt >= 5) bin[i] = 1;
      else if (cnt <= 3) bin[i] = 0;
    }
  }
  return bin;
}

/** 四边泛洪：与外界不连通的背景像素改判前景（保住高光/水滴） */
function fillHoles(bin, w, h) {
  const reached = new Uint8Array(w * h);
  const stack = new Int32Array(w * h);
  let sp = 0;
  // 入栈即标记：出栈才标记会让全背景图（无主体）被邻居重复压栈而溢出/丢像素
  const seed = (i) => {
    if (!reached[i] && bin[i] === 0) {
      reached[i] = 1;
      stack[sp++] = i;
    }
  };
  for (let x = 0; x < w; x++) {
    seed(x);
    seed((h - 1) * w + x);
  }
  for (let y = 0; y < h; y++) {
    seed(y * w);
    seed(y * w + w - 1);
  }
  while (sp > 0) {
    const i = stack[--sp];
    const x = i % w;
    const y = (i / w) | 0;
    if (x > 0) seed(i - 1);
    if (x < w - 1) seed(i + 1);
    if (y > 0) seed(i - w);
    if (y < h - 1) seed(i + w);
  }
  for (let i = 0; i < bin.length; i++) {
    if (bin[i] === 0 && !reached[i]) bin[i] = 1;
  }
}

function maskToAlpha(bin, w, h) {
  const out = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let sum = 0;
      let n = 0;
      for (let dy = -1; dy <= 1; dy++) {
        const yy = y + dy;
        if (yy < 0 || yy >= h) continue;
        for (let dx = -1; dx <= 1; dx++) {
          const xx = x + dx;
          if (xx < 0 || xx >= w) continue;
          sum += bin[yy * w + xx];
          n++;
        }
      }
      out[y * w + x] = Math.round((sum * 255) / n);
    }
  }
  return out;
}

function smoothAlpha(alpha, w, h) {
  const out = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let sum = 0;
      let n = 0;
      for (let dy = -1; dy <= 1; dy++) {
        const yy = y + dy;
        if (yy < 0 || yy >= h) continue;
        for (let dx = -1; dx <= 1; dx++) {
          const xx = x + dx;
          if (xx < 0 || xx >= w) continue;
          sum += alpha[yy * w + xx];
          n++;
        }
      }
      out[y * w + x] = Math.round(sum / n);
    }
  }
  return out;
}

/** 输入 { width, height, data(RGBA) }，返回同尺寸、背景透明的结果 */
function removeBackground(src) {
  const w = src.width;
  const h = src.height;
  const px = Buffer.from(src.data);
  if (w < MIN_SIDE || h < MIN_SIDE) return { width: w, height: h, data: px };

  const border = [];
  const step = Math.max(1, Math.ceil((2 * (w + h)) / MAX_BORDER_SAMPLES));
  const addOpaque = (i) => {
    if (px[i * 4 + 3] >= ALPHA_TRANSPARENT) border.push([px[i * 4], px[i * 4 + 1], px[i * 4 + 2]]);
  };
  for (let x = 0; x < w; x += step) {
    addOpaque(x);
    addOpaque((h - 1) * w + x);
  }
  for (let y = 0; y < h; y += step) {
    addOpaque(y * w);
    addOpaque(y * w + w - 1);
  }
  if (!border.length) border.push([255, 255, 255]);

  const cent = kMeans(border, K, KMEANS_ITERS);
  const tol = tolerance(border, cent);
  const tolLo = tol;
  const tolHi = tol * SOFT_WIDTH;
  const invBand = 255 / (tolHi - tolLo);

  const alpha = new Uint8Array(w * h);
  for (let i = 0; i < w * h; i++) {
    if (px[i * 4 + 3] < ALPHA_TRANSPARENT) {
      alpha[i] = 0;
      continue;
    }
    const r = px[i * 4];
    const g = px[i * 4 + 1];
    const b = px[i * 4 + 2];
    let d2min = Infinity;
    for (const c of cent) {
      const d2 = dist2(r, g, b, c);
      if (d2 < d2min) d2min = d2;
      if (d2min <= tolLo * tolLo) break;
    }
    const d = Math.sqrt(d2min);
    alpha[i] = d <= tolLo ? 0 : d >= tolHi ? 255 : Math.round((d - tolLo) * invBand);
  }

  const bin = majorityVote(alpha, w, h);
  fillHoles(bin, w, h);
  const feather = smoothAlpha(maskToAlpha(bin, w, h), w, h);
  for (let i = 0; i < w * h; i++) px[i * 4 + 3] = feather[i];
  return { width: w, height: h, data: px };
}

/** 入口：PNG 字节 → 透明底 PNG 字节 */
function toPngBuffer(input) {
  const res = removeBackground(decodePng(input));
  return encodePng(res.width, res.height, res.data);
}

module.exports = { isPng, decodePng, encodePng, removeBackground, toPngBuffer };
