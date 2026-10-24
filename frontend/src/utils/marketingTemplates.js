/**
 * 营销模板器 MVP —— 模板定义与 Canvas 渲染
 * 设计约定（对应诊断方案 T1-T4「模板 JSON 版式 + 商品字段绑定」的落地形态）：
 * - 每个模板 = 1 个渲染函数 + 主题色（POSTER_THEMES）+ 默认文案槽位
 * - 商品字段绑定：name / price / originalPrice / unit / originPlace / shopName / image
 * - 商家可改的槽位：badge（角标）、slogan（副标语）、cta（行动号召）
 * 输出 750×1000（3:4），适配社群 / 朋友圈 / 详情页顶部
 */
import { POSTER_THEMES, POSTER_THEMES_EXT, WHITE } from '@/utils/brandPalette'

export const POSTER_W = 750
export const POSTER_H = 1000

const FONT = '"PingFang SC", "Microsoft YaHei", "Helvetica Neue", Arial, sans-serif'

/** 全部主题（基础 4 套 + 节气/品类扩充 7 套） */
const ALL_THEMES = { ...POSTER_THEMES, ...POSTER_THEMES_EXT }

/** 模板分组（画廊分区标题，顺序即展示顺序） */
export const TEMPLATE_GROUPS = ['营销系列', '节气系列', '品类系列']

/** 模板清单（顺序即画廊顺序） */
export const TEMPLATES = [
  {
    key: 'seckill',
    group: '营销系列',
    name: '限时秒杀',
    desc: '红橙撞色 · 价格冲击 · 适合爆款引流',
    defaults: { badge: '限时秒杀', slogan: '手慢无 · 今日特价', cta: '立即抢购' }
  },
  {
    key: 'fresh',
    group: '营销系列',
    name: '新品上市',
    desc: '清新绿意 · 生机感 · 适合时令新品',
    defaults: { badge: '新品首发', slogan: '当季鲜采 · 产地直发', cta: '尝鲜价' }
  },
  {
    key: 'origin',
    group: '营销系列',
    name: '产地直采',
    desc: '大地暖调 · 溯源感 · 适合特色农产品',
    defaults: { badge: '产地直采', slogan: '从枝头到舌尖', cta: '产地价' }
  },
  {
    key: 'member',
    group: '营销系列',
    name: '会员专享',
    desc: '琥珀金感 · 尊属感 · 适合会员日活动',
    defaults: { badge: '会员专享', slogan: '会员日 · 宠粉福利', cta: '会员价' }
  },
  {
    key: 'spring',
    group: '节气系列',
    name: '春鲜上新',
    desc: '新绿生机 · 适合春季尝鲜营销',
    defaults: { badge: '春日鲜食', slogan: '一年之鲜在于春', cta: '抢鲜尝' }
  },
  {
    key: 'summer',
    group: '节气系列',
    name: '夏果清甜',
    desc: '麦金暖阳 · 适合夏季水果促销',
    defaults: { badge: '夏日甜果', slogan: '清凉一夏 · 果香四溢', cta: '清凉价' }
  },
  {
    key: 'autumn',
    group: '节气系列',
    name: '秋收丰物',
    desc: '陶土金调 · 适合秋季丰收囤货',
    defaults: { badge: '金秋丰收', slogan: '秋收好物 · 囤货正当时', cta: '丰收价' }
  },
  {
    key: 'winter',
    group: '节气系列',
    name: '冬补温养',
    desc: '枣红暖感 · 适合冬季进补营销',
    defaults: { badge: '冬季进补', slogan: '天冷食补 · 暖身暖心', cta: '温补价' }
  },
  {
    key: 'seafood',
    group: '品类系列',
    name: '鲜活海鲜',
    desc: '深海蓝调 · 适合鱼虾蟹贝水产',
    defaults: { badge: '鲜活直达', slogan: '凌晨到港 · 全程冷链', cta: '尝鲜价' }
  },
  {
    key: 'meat',
    group: '品类系列',
    name: '肉禽蛋奶',
    desc: '绛红厚味 · 适合肉禽蛋奶品类',
    defaults: { badge: '品质肉禽', slogan: '检疫合格 · 当日鲜切', cta: '放心购' }
  },
  {
    key: 'veggie',
    group: '品类系列',
    name: '田园蔬果',
    desc: '田园绿意 · 适合蔬菜水果品类',
    defaults: { badge: '田园直采', slogan: '清晨采摘 · 傍晚上桌', cta: '田园价' }
  }
]

/* ---------- 画布工具 ---------- */

function roundRectPath(ctx, x, y, w, h, r) {
  ctx.beginPath()
  ctx.moveTo(x + r, y)
  ctx.arcTo(x + w, y, x + w, y + h, r)
  ctx.arcTo(x + w, y + h, x, y + h, r)
  ctx.arcTo(x, y + h, x, y, r)
  ctx.arcTo(x, y, x + w, y, r)
  ctx.closePath()
}

/** 文字按宽度换行（最多 maxLines 行，超出省略号） */
function wrapText(ctx, text, maxWidth, maxLines) {
  const lines = []
  let cur = ''
  for (const ch of String(text || '')) {
    if (ch === '\n') {
      lines.push(cur)
      cur = ''
      continue
    }
    const test = cur + ch
    if (ctx.measureText(test).width > maxWidth && cur) {
      lines.push(cur)
      cur = ch
      if (lines.length === maxLines) break
    } else {
      cur = test
    }
  }
  if (lines.length < maxLines && cur) lines.push(cur)
  if (lines.length === maxLines) {
    // 末行溢出时截断加省略号
    let last = lines[maxLines - 1]
    while (last && ctx.measureText(last + '…').width > maxWidth) last = last.slice(0, -1)
    lines[maxLines - 1] = (last || '') + '…'
  }
  return lines
}

/** 商品图 cover 绘制（无图时绘制占位图形） */
function drawProductImage(ctx, img, x, y, w, h, radius, theme) {
  roundRectPath(ctx, x, y, w, h, radius)
  ctx.save()
  ctx.clip()
  if (img && img.naturalWidth) {
    const s = Math.max(w / img.naturalWidth, h / img.naturalHeight)
    const dw = img.naturalWidth * s
    const dh = img.naturalHeight * s
    ctx.drawImage(img, x + (w - dw) / 2, y + (h - dh) / 2, dw, dh)
  } else {
    // 无图占位：主题浅底 + 简单蔬果图形（叶子 + 圆形果实）
    ctx.fillStyle = theme.accent
    ctx.fillRect(x, y, w, h)
    ctx.globalAlpha = 0.55
    ctx.fillStyle = theme.from
    const cx = x + w / 2
    const cy = y + h / 2
    ctx.beginPath()
    ctx.ellipse(cx, cy + 10, w * 0.2, w * 0.16, 0, 0, Math.PI * 2)
    ctx.fill()
    ctx.beginPath()
    ctx.ellipse(cx + 26, cy - 34, w * 0.1, w * 0.05, -0.5, 0, Math.PI * 2)
    ctx.fill()
    ctx.globalAlpha = 1
  }
  ctx.restore()
  // 图片白描边，提升精致度
  roundRectPath(ctx, x, y, w, h, radius)
  ctx.strokeStyle = 'rgba(255,255,255,0.85)'
  ctx.lineWidth = 6
  ctx.stroke()
}

/** 装饰：大半径半透明圆 + 叶形水印 */
function drawDecoration(ctx, theme) {
  ctx.save()
  ctx.globalAlpha = 0.12
  ctx.fillStyle = theme.accent
  ctx.beginPath()
  ctx.arc(POSTER_W * 0.86, POSTER_H * 0.1, 190, 0, Math.PI * 2)
  ctx.fill()
  ctx.beginPath()
  ctx.arc(POSTER_W * 0.08, POSTER_H * 0.52, 130, 0, Math.PI * 2)
  ctx.fill()
  // 叶形水印
  ctx.translate(POSTER_W * 0.5, POSTER_H * 0.5)
  ctx.rotate(-0.35)
  ctx.beginPath()
  ctx.ellipse(0, 0, 300, 120, 0, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()
}

/** 角标徽章（圆角胶囊 + 文字） */
function drawBadge(ctx, text, x, y, theme) {
  ctx.font = 'bold 34px ' + FONT
  const w = ctx.measureText(text).width + 56
  const h = 64
  roundRectPath(ctx, x, y, w, h, h / 2)
  ctx.fillStyle = theme.badge
  ctx.fill()
  ctx.fillStyle = theme.badgeText
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.fillText(text, x + w / 2, y + h / 2 + 2)
  return w
}

/** 价格块：¥ 小符号 + 大号现价 + 划线原价 + 单位 */
function drawPrice(ctx, product, cx, y, theme) {
  const price = Number(product.price) || 0
  const priceText = price % 1 === 0 ? String(price) : price.toFixed(2)
  ctx.textAlign = 'left'
  ctx.textBaseline = 'alphabetic'
  ctx.font = 'bold 40px ' + FONT
  ctx.fillStyle = theme.text
  ctx.fillText('¥', cx, y + 34)
  const symW = ctx.measureText('¥').width + 8
  ctx.font = '800 104px ' + FONT
  ctx.fillText(priceText, cx + symW, y + 22)
  const priceW = ctx.measureText(priceText).width
  ctx.font = '32px ' + FONT
  ctx.fillText('/' + (product.unit || '份'), cx + symW + priceW + 14, y + 26)
  if (product.originalPrice && Number(product.originalPrice) > price) {
    ctx.font = '30px ' + FONT
    ctx.globalAlpha = 0.75
    const ox = cx + symW + priceW + 14 + ctx.measureText('/' + (product.unit || '份')).width + 20
    ctx.fillText('¥' + product.originalPrice, ox, y + 26)
    const ow = ctx.measureText('¥' + product.originalPrice).width
    ctx.strokeStyle = theme.text
    ctx.lineWidth = 2
    ctx.beginPath()
    ctx.moveTo(ox, y + 16)
    ctx.lineTo(ox + ow, y + 16)
    ctx.stroke()
    ctx.globalAlpha = 1
  }
}

/** 底部信息条：店铺名 + CTA 按钮 */
function drawFooter(ctx, product, options, theme) {
  const barY = POSTER_H - 132
  ctx.fillStyle = 'rgba(255,255,255,0.16)'
  roundRectPath(ctx, 0, barY, POSTER_W, 132, 0)
  ctx.fill()
  ctx.textAlign = 'left'
  ctx.textBaseline = 'middle'
  ctx.font = '36px ' + FONT
  ctx.fillStyle = theme.text
  ctx.fillText(product.shopName || '本店好物', 56, barY + 66)
  // CTA 胶囊
  const cta = options.cta || '立即抢购'
  ctx.font = 'bold 34px ' + FONT
  const cw = ctx.measureText(cta).width + 64
  const cx = POSTER_W - 56 - cw
  roundRectPath(ctx, cx, barY + 22, cw, 88, 44)
  ctx.fillStyle = theme.badge
  ctx.fill()
  ctx.fillStyle = theme.badgeText
  ctx.textAlign = 'center'
  ctx.fillText(cta, cx + cw / 2, barY + 70)
}

/**
 * 通用版式渲染（四个模板共用骨架，主题色与文案槽位区分）
 * 布局：顶部角标 → 主标题区 → 商品图大圆角卡 → 价格块 → 底部条
 */
function renderCommon(ctx, themeKey, product, img, options) {
  const theme = ALL_THEMES[themeKey] || ALL_THEMES.seckill
  // 背景
  const g = ctx.createLinearGradient(0, 0, POSTER_W * 0.6, POSTER_H)
  g.addColorStop(0, theme.from)
  g.addColorStop(1, theme.to)
  ctx.fillStyle = g
  ctx.fillRect(0, 0, POSTER_W, POSTER_H)
  drawDecoration(ctx, theme)

  const pad = 56
  // 角标
  const badge = options.badge || TEMPLATES.find((t) => t.key === themeKey)?.defaults.badge
  drawBadge(ctx, badge, pad, 64, theme)

  // 副标语
  ctx.font = '34px ' + FONT
  ctx.fillStyle = theme.text
  ctx.globalAlpha = 0.92
  ctx.textAlign = 'left'
  ctx.textBaseline = 'alphabetic'
  ctx.fillText(options.slogan || '', pad, 176)
  ctx.globalAlpha = 1

  // 商品图卡
  drawProductImage(ctx, img, pad, 216, POSTER_W - pad * 2, 380, 28, theme)

  // 商品名（两行内）
  ctx.font = 'bold 52px ' + FONT
  ctx.fillStyle = theme.text
  const nameLines = wrapText(ctx, product.name || '商品名称', POSTER_W - pad * 2, 2)
  let ny = 660
  nameLines.forEach((ln) => {
    ctx.fillText(ln, pad, ny)
    ny += 66
  })

  // 价格
  drawPrice(ctx, product, pad, ny + 26, theme)

  // 底部条
  drawFooter(ctx, product, options, theme)
}

/**
 * 渲染入口
 * @param ctx canvas 2d 上下文（尺寸应为 POSTER_W × POSTER_H）
 * @param templateKey 模板 key
 * @param product 商品字段 { name, price, originalPrice, unit, originPlace, shopName }
 * @param img 商品图 HTMLImageElement（可为 null）
 * @param options 文案槽位 { badge, slogan, cta, qr }
 *   options.qr：可选二维码配置 { img }（HTMLImageElement，已渲染的二维码图）
 */
export function renderPoster(ctx, templateKey, product, img, options = {}) {
  ctx.clearRect(0, 0, POSTER_W, POSTER_H)
  renderCommon(ctx, templateKey, product, img, options)
  drawQr(ctx, options.qr)
}

/**
 * 底部二维码叠加（带参追踪）
 * 位置：底部信息条左侧，白底圆角卡 + 二维码 + 「扫码」小字；
 * 供商家放带参跳转链接（落地页 / 小程序 / 活动页），扫码转化可追踪
 */
function drawQr(ctx, qr) {
  if (!qr || !qr.img || !qr.img.naturalWidth) return
  const size = 92
  const pad = 10
  const x = 40
  const y = POSTER_H - 132 - size - pad
  // 白底卡
  roundRectPath(ctx, x, y, size + pad * 2, size + pad * 2, 12)
  ctx.fillStyle = WHITE
  ctx.fill()
  ctx.drawImage(qr.img, x + pad, y + pad, size, size)
}

/** 画布 → PNG Blob */
export function posterToBlob(canvas) {
  return new Promise((resolve, reject) => {
    canvas.toBlob(
      (b) => (b ? resolve(b) : reject(new Error('海报渲染失败'))),
      'image/png'
    )
  })
}
