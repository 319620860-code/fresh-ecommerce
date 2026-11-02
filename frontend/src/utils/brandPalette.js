/**
 * 品牌色板 —— JS 侧单一颜色来源。
 *
 * Canvas / ECharts / Leaflet 等无法直接消费 CSS var() 的场景，统一从这里取色。
 * 所有取值与 styles/index.css 的设计令牌一一对应（含 WCAG AA 校验值），
 * 修改品牌色时：先改 tokens，再同步本文件，保持两端一致。
 *
 * 本文件是唯一允许出现颜色字面量的地方（见 .eslintrc.cjs 的 eslint-disable）。
 */

/* eslint-disable no-restricted-syntax */

/** 交互级品牌绿（对应 --brand-green / --el-color-primary，白字 5.05:1） */
export const BRAND_GREEN = '#0d8036'
/** 品牌识别绿（对应 --brand-green-identity，仅大面积装饰） */
export const BRAND_GREEN_IDENTITY = '#0f8a3c'
export const BRAND_GREEN_DEEP = '#065f38'
export const BRAND_GREEN_DARK = '#044a2b'
export const BRAND_GREEN_HOVER = '#0b6e2e'
/** 促销橙：装饰级 / 文字级（对应 --brand-accent / --brand-accent-text） */
export const BRAND_ACCENT = '#f59e0b'
export const BRAND_ACCENT_TEXT = '#b45309'
/** 价格红（对应 --brand-price，白底 5.46:1） */
export const BRAND_PRICE = '#c62f2f'

/** 文本层级（对应 --text-1..4） */
export const TEXT_1 = '#1f2a24'
export const TEXT_2 = '#2f3a33'
export const TEXT_3 = '#5f6b64'
export const TEXT_4 = '#5f6b64'

/** 新鲜度语义色（对应 --tint-*，底色+文字均过 AA） */
export const FRESH = { from: '#f0fdf4', to: '#dcfce7', text: '#14532d' }
export const COLD = { from: '#eff6ff', to: '#dbeafe', text: '#1e40af' }
export const FROZEN = { from: '#f8fafc', to: '#e2e8f0', text: '#475569' }

/** 状态语义色（对应 --el-color-* 基准值） */
export const STATUS = {
  success: '#0d8036',
  warning: '#b45309',
  danger: '#c62f2f',
  info: '#5f6b64'
}

/**
 * 特性 / 服务卡片图标底色（文字色均对底色 ≥4.5:1）。
 * 新增卡片配色时在此登记，禁止在页面里即兴取色。
 */
export const FEATURE_TINT = {
  green: { bg: '#dcfce7', text: '#14532d' },
  teal: { bg: '#ccfbf1', text: '#0f766e' },
  amber: { bg: '#fef3c7', text: '#b45309' },
  red: { bg: '#fee2e2', text: '#b91c1c' },
  purple: { bg: '#ede9fe', text: '#5b21b6' },
  orange: { bg: '#ffedd5', text: '#b45309' }
}

/** ECharts 分类色板（8 色，全站图表统一，避免各页各自取色） */
export const CHART_PALETTE = [
  '#0d8036',
  '#1e40af',
  '#b45309',
  '#c62f2f',
  '#0f766e',
  '#7c3aed',
  '#a16207',
  '#475569'
]
/** 图表语义色：历史实线 / 预测虚线 / 置信区间 */
export const CHART_HISTORY = '#0d8036'
export const CHART_FORECAST = '#b45309'

/**
 * 半透明语义色（ECharts areaStyle / Canvas 叠加层）。
 * 透明度同样属于设计令牌治理：rgba 只在此登记，页面侧用常量引用。
 */
export const ALPHA = {
  /** 超温/风险区域填充（对应 STATUS.danger 的 10%） */
  dangerArea: 'rgba(245,108,108,0.10)',
  /** 正常温区填充（品牌绿 8%） */
  successArea: 'rgba(15,138,60,0.08)',
  /** 预测置信区间填充（琥珀 14%） */
  warningArea: 'rgba(217,119,6,0.14)',
  /** 电子发票水印（信息蓝 6%） */
  stampInk: 'rgba(47,123,208,0.06)',
  /** 海报图片白描边 */
  posterStroke: 'rgba(255,255,255,0.85)',
  /** 海报底部信息条 */
  posterBar: 'rgba(255,255,255,0.16)'
}

/** 图片编辑器色温罩色（soft-light 叠加，透明度随滑值计算） */
export const TEMPERATURE_WARM_RGB = '255,164,64'
export const TEMPERATURE_COOL_RGB = '64,150,255'

/** 组装带透明度的颜色；调用方只传语义 RGB 三元组，避免散落 rgba 字面量 */
export function alphaColor(rgb, alpha) {
  return `rgba(${rgb},${alpha})`
}

/** 物流地图语义色：配送路线 / 收货地址标记（浅色瓦片上的图形元素，均 ≥3:1） */
export const MAP_ROUTE = '#0f766e'
export const MAP_PIN_ADDRESS = '#b45309'

/** 物流地图收货地址标记色（浅色瓦片上的图钉，与店=绿 / 骑手=琥珀 区分） */
export const MAP_PIN_RECEIVER = '#e5484d'

/**
 * 订单状态色点（商家工作台状态行）：待支付=琥珀 / 已支付=蓝 / 已发货=青 /
 * 已收货=紫 / 已完成=绿 / 已取消=中性灰。登记在色板里，页面不得即兴取色。
 */
export const STATUS_DOT = {
  CREATED: STATUS.warning,
  PAID: COLD.text,
  SHIPPED: MAP_ROUTE,
  DELIVERED: FEATURE_TINT.purple.text,
  COMPLETED: STATUS.success,
  CANCELLED: STATUS.info
}

/** 支付二维码配色（深色码点 / 浅色背景，保证扫码识别率） */
export const QR_DARK = '#1f2329'
export const QR_LIGHT = '#ffffff'

/** 图表框架色（tooltip / 坐标轴 / 图例，与 --border-* / --text-* 令牌同值） */
export const WHITE = '#ffffff'
export const BORDER_1 = '#e6ece8'
export const BORDER_2 = '#eef1ee'
export const CHART_INACTIVE = '#b9c0bb'

/** 星级分布进度条色阶（5 星 → 1 星，质量由高到低） */
export const GREEN_MID = '#16a34a'
export const RED_800 = '#9e2b2b'
export const STAR_RAMP = [STATUS.success, GREEN_MID, STATUS.warning, STATUS.danger, RED_800]

/** 活动楼层横滑卡片进度条语义色（对应 Element warning/danger 基准值，el-progress :color 用） */
export const PROGRESS = {
  warning: '#e6a23c',
  danger: '#f56c6c'
}

/** 图片编辑器「生鲜预设」按钮色标（与预设语义对应） */
export const PRESET_SWATCH = {
  origin: '#8a938e', // 原图·灰
  vivid: '#16a34a', // 鲜亮·绿
  warm: '#f59e0b', // 暖阳·橙
  cool: '#0d9488', // 清爽·青
  rich: '#c62f2f' // 厚味·红
}

/** 深色文本（画布文字用，对应 --text-1） */
export const TEXT_INK = '#1f2a24'

/**
 * 营销海报主题（模板器 MVP）
 * 每套主题：from/to 背景渐变、accent 装饰色、text 主文字色、badge 徽章底色、badgeText 徽章文字色
 * 文字色均与对应渐变起点通过 WCAG AA（白字 ≥4.5:1）
 */
export const POSTER_THEMES = {
  seckill: {
    from: '#c62f2f',
    to: '#ea580c',
    accent: '#fecaca',
    text: '#ffffff',
    badge: '#fbbf24',
    badgeText: '#7c2d12'
  },
  fresh: {
    from: '#0d8036',
    to: '#16a34a',
    accent: '#dcfce7',
    text: '#ffffff',
    badge: '#fde68a',
    badgeText: '#713f12'
  },
  origin: {
    from: '#065f38',
    to: '#a16207',
    accent: '#fef7e8',
    text: '#ffffff',
    badge: '#fbbf24',
    badgeText: '#7c2d12'
  },
  member: {
    from: '#b45309',
    to: '#f59e0b',
    accent: '#fef7e8',
    text: '#ffffff',
    badge: '#ffffff',
    badgeText: '#b45309'
  }
}

/**
 * 营销海报主题 · 扩充（节气系列 + 品类系列）
 * 约束同 POSTER_THEMES：白字 on from ≥4.5:1、badgeText on badge ≥4.5:1（已实测）
 */
export const POSTER_THEMES_EXT = {
  /* —— 节气系列 —— */
  spring: {
    from: '#15803d', // 春·新绿
    to: '#22c55e',
    accent: '#dcfce7',
    text: '#ffffff',
    badge: '#fde68a',
    badgeText: '#3f6212'
  },
  summer: {
    from: '#a16207', // 夏·麦金
    to: '#f59e0b',
    accent: '#fef7e8',
    text: '#ffffff',
    badge: '#fde68a',
    badgeText: '#713f12'
  },
  autumn: {
    from: '#b45309', // 秋·陶土
    to: '#f59e0b',
    accent: '#fef7e8',
    text: '#ffffff',
    badge: '#fbbf24',
    badgeText: '#7c2d12'
  },
  winter: {
    from: '#9f1239', // 冬·枣红
    to: '#f43f5e',
    accent: '#ffe4e6',
    text: '#ffffff',
    badge: '#fbbf24',
    badgeText: '#7c2d12'
  },
  /* —— 品类系列 —— */
  seafood: {
    from: '#1e40af', // 水产·深海蓝
    to: '#3b82f6',
    accent: '#dbeafe',
    text: '#ffffff',
    badge: '#fde68a',
    badgeText: '#1e3a8a'
  },
  meat: {
    from: '#991b1b', // 肉禽·绛红
    to: '#dc2626',
    accent: '#fee2e2',
    text: '#ffffff',
    badge: '#fbbf24',
    badgeText: '#7c2d12'
  },
  veggie: {
    from: '#166534', // 蔬果·田园绿
    to: '#4ade80',
    accent: '#dcfce7',
    text: '#ffffff',
    badge: '#fde68a',
    badgeText: '#14532d'
  }
}

/** 编辑器画布浅灰底色（白底净化的对照组/中性展示底） */
export const CANVAS_BG_GRAY = '#f4f4f4'

/** 电子发票画布语义色（正式票据场景，中性蓝灰系，区别于品牌绿语言） */
export const INVOICE = {
  bg: '#ffffff', // 票面底
  primary: '#2f7bd0', // 发票主蓝（标题/表头/表体强调）
  tint: '#eef4fb', // 浅蓝底（表头/备注区）
  border: '#9dbfe4', // 蓝色描边
  danger: '#c0392b', // 价税合计红
  text: '#333333', // 票面正文
  textMuted: '#555555', // 次要说明
  textFaint: '#999999' // 辅助/弱化
}
