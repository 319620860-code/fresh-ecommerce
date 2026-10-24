/**
 * 商品图片处理共享管线（编辑器预览 / 批量上传共用同一套渲染逻辑，保证 WYSIWYG）
 * 纯前端 Canvas 实现：裁剪 → 基础调色（brightness/contrast/saturate）→ 色温 → 锐化 → WebP 压缩
 * 注：颜色一律从 @/utils/brandPalette 取，本文件不定义色值
 */
import {
  WHITE,
  CANVAS_BG_GRAY,
  PRESET_SWATCH,
  TEMPERATURE_WARM_RGB,
  TEMPERATURE_COOL_RGB,
  alphaColor
} from '@/utils/brandPalette'

/** 编辑器视口边长（px，交互几何基准） */
export const STAGE = 340
/** 导出边长（px，平台主图规范 1:1 方图） */
export const OUT = 800

/** 默认调整参数（全部居中 = 原图） */
export const DEFAULT_ADJUSTMENTS = {
  brightness: 0, // 亮度 -50..50
  contrast: 0, // 对比度 -50..50
  saturation: 0, // 饱和度 -50..50
  warmth: 0, // 色温 -50..50（负 = 冷调）
  sharpen: 0, // 锐化 0..100
  purify: 0, // 白底净化 0..100（清理灰白/泛白背景，推向纯白）
  bg: 'white', // 画布底色：white 纯白 | gray 浅灰 | transparent 透明
  removeBg: false, // 本地智能抠图（flood-fill 去背景，纯色/浅色背景适用）
  removeBgTolerance: 32 // 抠图容差 8..80（越大去得越「狠」，越小越保守）
}

/** 滑块定义（顺序即面板顺序） */
export const ADJ_SLIDERS = [
  { key: 'brightness', label: '亮度', min: -50, max: 50 },
  { key: 'contrast', label: '对比度', min: -50, max: 50 },
  { key: 'saturation', label: '饱和度', min: -50, max: 50 },
  { key: 'warmth', label: '色温', min: -50, max: 50 },
  { key: 'sharpen', label: '锐化', min: 0, max: 100 },
  { key: 'purify', label: '白底净化', min: 0, max: 100 }
]

/** 画布底色模式（导出 PNG 时 transparent 保留透明通道） */
export const BG_MODES = [
  { key: 'white', label: '纯白' },
  { key: 'gray', label: '浅灰' },
  { key: 'transparent', label: '透明' }
]

/**
 * 生鲜预设：一键适配品类视觉诉求
 * - 鲜亮：叶菜/水果，提亮增饱和，突出鲜活色泽
 * - 暖阳：熟食/烘焙，暖色温增进食欲
 * - 清爽：水产/冰品，冷色温传达洁净冷链感
 * - 厚味：肉类/根茎，重对比重饱和，突出质感
 */
export const ADJ_PRESETS = [
  { key: 'origin', label: '原图', color: PRESET_SWATCH.origin, adj: { ...DEFAULT_ADJUSTMENTS } },
  {
    key: 'vivid',
    label: '鲜亮',
    color: PRESET_SWATCH.vivid,
    adj: { brightness: 8, contrast: 12, saturation: 20, warmth: 4, sharpen: 25 }
  },
  {
    key: 'warm',
    label: '暖阳',
    color: PRESET_SWATCH.warm,
    adj: { brightness: 5, contrast: 4, saturation: 8, warmth: 28, sharpen: 12 }
  },
  {
    key: 'cool',
    label: '清爽',
    color: PRESET_SWATCH.cool,
    adj: { brightness: 7, contrast: 8, saturation: 6, warmth: -20, sharpen: 18 }
  },
  {
    key: 'rich',
    label: '厚味',
    color: PRESET_SWATCH.rich,
    adj: { brightness: 3, contrast: 20, saturation: 24, warmth: 14, sharpen: 35 }
  }
]

/** 加载图片（File 走 ObjectURL，字符串走原路径） */
export function loadImage(fileOrUrl) {
  const url = typeof fileOrUrl === 'string' ? fileOrUrl : URL.createObjectURL(fileOrUrl)
  const revoke = typeof fileOrUrl !== 'string'
  return new Promise((resolve, reject) => {
    const img = new Image()
    img.onload = () => resolve(img)
    img.onerror = () => {
      if (revoke) URL.revokeObjectURL(url)
      reject(new Error('图片加载失败，请确认文件未损坏'))
    }
    img.src = url
  })
}

/** 图片铺满方形视口的基准缩放（等效 object-fit: cover） */
export function baseScaleFor(nw, nh, stage = STAGE) {
  return Math.max(stage / nw, stage / nh)
}

/**
 * 由交互参数计算源图裁剪矩形（源坐标系，与输出尺寸无关）
 * @param nw nh 原图自然尺寸
 * @param crop { scale, x, y } scale 为用户缩放倍率（1..3），x/y 为视口内平移
 */
export function computeCropRect(nw, nh, crop, stage = STAGE) {
  const base = baseScaleFor(nw, nh, stage)
  const s = base * (crop.scale || 1)
  const side = stage / s
  let sx = nw / 2 - (stage / 2 + (crop.x || 0)) / s
  let sy = nh / 2 - (stage / 2 + (crop.y || 0)) / s
  sx = Math.min(Math.max(0, sx), Math.max(0, nw - side))
  sy = Math.min(Math.max(0, sy), Math.max(0, nh - side))
  return { sx, sy, side }
}

/** ctx.filter 特性检测（Chrome/Edge/Firefox/Safari18+ 支持） */
let _filterOK = null
export function canvasFilterSupported(ctx) {
  if (_filterOK === null) {
    try {
      ctx.filter = 'brightness(1.1)'
      _filterOK = ctx.filter === 'brightness(1.1)' || ctx.filter !== ''
      ctx.filter = 'none'
    } catch {
      _filterOK = false
    }
  }
  return _filterOK
}

/** 调整参数 → CSS filter 字符串 */
export function filterString(adj) {
  const b = 1 + (adj.brightness || 0) / 100 // 0.5..1.5
  const c = 1 + (adj.contrast || 0) / 100 // 0.5..1.5
  const s = 1 + (adj.saturation || 0) / 50 // 0..2
  return `brightness(${b.toFixed(3)}) contrast(${c.toFixed(3)}) saturate(${s.toFixed(3)})`
}

const clamp255 = (v) => (v < 0 ? 0 : v > 255 ? 255 : v)

/** JS 兜底：亮度/对比度/饱和度逐像素处理（ctx.filter 不可用时） */
function applyBasicJS(ctx, size, adj) {
  const b = 1 + adj.brightness / 100
  const c = 1 + adj.contrast / 100
  const s = 1 + adj.saturation / 50
  if (b === 1 && c === 1 && s === 1) return
  const id = ctx.getImageData(0, 0, size, size)
  const d = id.data
  for (let i = 0; i < d.length; i += 4) {
    let r = d[i] * b
    let g = d[i + 1] * b
    let bl = d[i + 2] * b
    r = (r - 128) * c + 128
    g = (g - 128) * c + 128
    bl = (bl - 128) * c + 128
    const gray = 0.2126 * r + 0.7152 * g + 0.0722 * bl
    r = gray + (r - gray) * s
    g = gray + (g - gray) * s
    bl = gray + (bl - gray) * s
    d[i] = clamp255(r)
    d[i + 1] = clamp255(g)
    d[i + 2] = clamp255(bl)
  }
  ctx.putImageData(id, 0, 0)
}

/** 色温：soft-light 混合暖/冷罩色，幅度随滑值线性 */
function applyWarmth(ctx, size, w) {
  if (!w) return
  const a = Math.min(0.35, (Math.abs(w) / 50) * 0.3)
  ctx.save()
  ctx.globalCompositeOperation = 'soft-light'
  ctx.fillStyle = w > 0
    ? alphaColor(TEMPERATURE_WARM_RGB, a)
    : alphaColor(TEMPERATURE_COOL_RGB, a)
  ctx.fillRect(0, 0, size, size)
  ctx.restore()
}

const smoothstep = (edge0, edge1, x) => {
  const t = Math.min(1, Math.max(0, (x - edge0) / (edge1 - edge0)))
  return t * t * (3 - 2 * t)
}

/**
 * 白底净化：把「灰白 / 泛白背景」像素柔化推向纯白
 * 检测策略（保边，不伤主体）：
 * - 亮度掩膜：亮度 140→215 线性抬升（越亮越像背景）
 * - 饱和掩膜：饱和度 <0.14 全透，0.14→0.34 线性衰减（灰白背景饱和度极低）
 * - 两掩膜相乘 × 强度 → 向白色混合，主体（高饱和或暗部）天然免疫
 * 注：这是「背景清理」而非抠图——不改变构图与边缘，属于平台白底主图规范的合规工具；
 * AI 抠图（任意背景去除）需服务端分割模型，已在接口层预留（见 renderToBlob 注释）。
 */
function applyPurify(ctx, size, strength) {
  if (strength <= 0) return
  const id = ctx.getImageData(0, 0, size, size)
  const d = id.data
  const k = strength / 100
  for (let i = 0; i < d.length; i += 4) {
    const r = d[i]
    const g = d[i + 1]
    const b = d[i + 2]
    const max = Math.max(r, g, b)
    const min = Math.min(r, g, b)
    const lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
    if (lum < 140) continue // 暗部直接跳过（主体/阴影）
    const sat = max === 0 ? 0 : (max - min) / max
    if (sat > 0.34) continue // 高饱和直接跳过（商品主体）
    const m = smoothstep(140, 215, lum) * (1 - smoothstep(0.14, 0.34, sat)) * k
    if (m <= 0.002) continue
    d[i] = r + (255 - r) * m
    d[i + 1] = g + (255 - g) * m
    d[i + 2] = b + (255 - b) * m
  }
  ctx.putImageData(id, 0, 0)
}

/** 锐化：3×3 卷积（中心增强 + 四邻衰减），amount 0..1 */
function applySharpen(ctx, size, amount) {
  if (amount <= 0) return
  const a = amount * 0.8
  const src = ctx.getImageData(0, 0, size, size)
  const dst = ctx.createImageData(size, size)
  const s = src.data
  const d = dst.data
  const w4 = size * 4
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const i = (y * size + x) * 4
      const l = x > 0 ? i - 4 : i
      const r = x < size - 1 ? i + 4 : i
      const u = y > 0 ? i - w4 : i
      const dn = y < size - 1 ? i + w4 : i
      d[i] = clamp255(s[i] * (1 + 4 * a) - a * (s[l] + s[r] + s[u] + s[dn]))
      d[i + 1] = clamp255(s[i + 1] * (1 + 4 * a) - a * (s[l + 1] + s[r + 1] + s[u + 1] + s[dn + 1]))
      d[i + 2] = clamp255(s[i + 2] * (1 + 4 * a) - a * (s[l + 2] + s[r + 2] + s[u + 2] + s[dn + 2]))
      d[i + 3] = s[i + 3]
    }
  }
  ctx.putImageData(dst, 0, 0)
}

/** 底色填充（transparent 模式跳过，保留源图 alpha） */
function fillBackground(ctx, size, bg) {
  if (bg === 'transparent') return
  ctx.fillStyle = bg === 'gray' ? CANVAS_BG_GRAY : WHITE
  ctx.fillRect(0, 0, size, size)
}

/**
 * 本地智能抠图（flood-fill 背景移除）
 * 原理：从图像四边取背景种子色，用「颜色距离 + 亮度差」的容差做 8 邻域 flood-fill，
 *       把与背景连通的相似区域置为透明（alpha=0），保留主体。
 * 适用：纯色 / 近似纯色背景的商品图（白底、浅灰底、棚拍渐变底等）；
 *       复杂/杂乱背景不适用——那正是服务端分割模型（removeBg）的用武之地。
 * 结果写入 ctx 的 alpha 通道，需画布底色为 transparent 才能看到去底效果。
 */
export function applyRemoveBg(ctx, size, tolerance = 32) {
  const id = ctx.getImageData(0, 0, size, size)
  const d = id.data
  const w = size
  const h = size

  // 背景种子：四角 + 四边中点（若有主体顶到边则取众数近似色更稳，这里取平均值容差）
  const seeds = [
    [0, 0], [w - 1, 0], [0, h - 1], [w - 1, h - 1],
    [w >> 1, 0], [w >> 1, h - 1], [0, h >> 1], [w - 1, h >> 1]
  ]
  let sr = 0
  let sg = 0
  let sb = 0
  let cnt = 0
  for (const [x, y] of seeds) {
    const i = (y * w + x) * 4
    sr += d[i]
    sg += d[i + 1]
    sb += d[i + 2]
    cnt++
  }
  sr /= cnt
  sg /= cnt
  sb /= cnt

  const visited = new Uint8Array(w * h)
  const stack = []
  const tol = tolerance * tolerance * 3 // 三通道欧氏距离平方容差

  const matchBg = (i) => {
    const dr = d[i] - sr
    const dg = d[i + 1] - sg
    const db = d[i + 2] - sb
    return dr * dr + dg * dg + db * db < tol
  }

  const seed = (x, y) => {
    if (x < 0 || y < 0 || x >= w || y >= h) return
    const p = y * w + x
    if (visited[p]) return
    visited[p] = 1
    const i = p * 4
    if (matchBg(i)) stack.push(p)
  }

  // 从四边灌入
  for (let x = 0; x < w; x++) {
    seed(x, 0)
    seed(x, h - 1)
  }
  for (let y = 0; y < h; y++) {
    seed(0, y)
    seed(w - 1, y)
  }

  while (stack.length) {
    const p = stack.pop()
    const x = p % w
    const y = (p / w) | 0
    const i = p * 4
    d[i + 3] = 0 // 置透明
    if (x > 0) seed(x - 1, y)
    if (x < w - 1) seed(x + 1, y)
    if (y > 0) seed(x, y - 1)
    if (y < h - 1) seed(x, y + 1)
    if (x > 0 && y > 0) seed(x - 1, y - 1)
    if (x < w - 1 && y > 0) seed(x + 1, y - 1)
    if (x > 0 && y < h - 1) seed(x - 1, y + 1)
    if (x < w - 1 && y < h - 1) seed(x + 1, y + 1)
  }

  ctx.putImageData(id, 0, 0)
}

/**
 * 完整绘制一帧：底色 → 裁剪 → 基础调色 → 色温 → 白底净化 → 抠图 → 锐化
 * @param ctx canvas 2d 上下文
 * @param img 已加载的 HTMLImageElement
 * @param rect computeCropRect 结果（源坐标系）
 * @param outSize 输出边长（预览 340 / 导出 800）
 * @param adj 调整参数；传 null 表示只裁剪不调色（对比原图）
 */
export function drawScene(ctx, img, rect, outSize, adj) {
  ctx.save()
  ctx.clearRect(0, 0, outSize, outSize)
  fillBackground(ctx, outSize, adj?.bg || 'white')
  if (adj) {
    if (canvasFilterSupported(ctx)) ctx.filter = filterString(adj)
    ctx.imageSmoothingEnabled = true
    ctx.imageSmoothingQuality = 'high'
    ctx.drawImage(img, rect.sx, rect.sy, rect.side, rect.side, 0, 0, outSize, outSize)
    if (!canvasFilterSupported(ctx)) applyBasicJS(ctx, outSize, adj)
    ctx.filter = 'none'
    applyWarmth(ctx, outSize, adj.warmth)
    applyPurify(ctx, outSize, adj.purify)
    // 本地智能抠图：仅在 removeBg 开启时执行；服务端分割结果由外部直接写回 alpha
    if (adj.removeBg) applyRemoveBg(ctx, outSize, adj.removeBgTolerance ?? 32)
    applySharpen(ctx, outSize, (adj.sharpen || 0) / 100)
  } else {
    ctx.imageSmoothingEnabled = true
    ctx.imageSmoothingQuality = 'high'
    ctx.drawImage(img, rect.sx, rect.sy, rect.side, rect.side, 0, 0, outSize, outSize)
  }
  ctx.restore()
}

/**
 * 渲染并压缩为 Blob
 * @param format 'webp'（默认，体积小）| 'png'（无损，保留透明通道）
 * 预留：AI 抠图（任意背景去除）将由服务端分割模型提供，
 *       前端在此处按 adj.removeBg 标志调用后处理即可接入，管线不变。
 */
export function renderToBlob(img, crop, adj, outSize = OUT, quality = 0.85, format = 'webp') {
  const canvas = document.createElement('canvas')
  canvas.width = outSize
  canvas.height = outSize
  const ctx = canvas.getContext('2d')
  const rect = computeCropRect(img.naturalWidth, img.naturalHeight, crop)
  drawScene(ctx, img, rect, outSize, adj)
  const mime = format === 'png' ? 'image/png' : 'image/webp'
  return new Promise((resolve, reject) => {
    canvas.toBlob(
      (b) => (b ? resolve(b) : reject(new Error('图片渲染失败'))),
      mime,
      quality
    )
  })
}

/** 默认裁剪参数：居中 1:1 cover */
export const DEFAULT_CROP = { scale: 1, x: 0, y: 0 }

/** 文件大小人类可读 */
export function formatBytes(n) {
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(0) + ' KB'
  return (n / 1024 / 1024).toFixed(1) + ' MB'
}
