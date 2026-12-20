/** 通用格式化工具：把后端返回的原始值转成小程序里直接可渲染的字符串 */

/**
 * 图片地址补全。
 * 后端返回的是站内相对路径（如 /products/egg.jpg），Web 端由同源直接解析；
 * 小程序没有「同源」概念，<image> 必须拿到绝对地址，否则会去小程序包内找文件而空白。
 */
const IMAGE_BASE = 'https://www.xianda.me'

function img(src) {
  if (!src) return ''
  const text = String(src)
  if (/^https?:\/\//.test(text)) return text
  if (text.indexOf('//') === 0) return 'https:' + text
  return IMAGE_BASE + (text.charAt(0) === '/' ? text : '/' + text)
}

/** 价格：后端是 BigDecimal，序列化为数字或字符串，统一保留两位小数 */
function money(value) {
  const n = Number(value)
  if (!isFinite(n)) return '0.00'
  return n.toFixed(2)
}

/**
 * 时间：后端统一返回 "yyyy-MM-dd HH:mm:ss"，iOS 与部分机型对带空格的格式解析不稳定，
 * 这里统一换成以 T 分隔再解析，解析失败则原样返回。
 */
function datetime(value) {
  if (!value) return ''
  const text = String(value).replace(' ', 'T')
  const d = new Date(text)
  if (isNaN(d.getTime())) return String(value)
  const p = (x) => (x < 10 ? '0' + x : '' + x)
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/** 新鲜度枚举 → 中文标签（后端返回的是枚举名，直接展示会是英文） */
const FRESHNESS_TEXT = {
  FRESH: '当日鲜',
  TODAY: '当日鲜',
  NEAR_EXPIRY: '临期特惠',
  FROZEN: '冷冻',
  CHILLED: '冷藏',
  NORMAL: '常温'
}

function freshnessText(level) {
  if (!level) return ''
  return FRESHNESS_TEXT[level] || level
}

/** 订单状态 → 中文与配色（后端一般已给 statusText，取不到时兜底） */
const STATUS_TEXT = {
  CREATED: '待支付',
  PAID: '待发货',
  SHIPPING: '配送中',
  DELIVERING: '配送中',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
  REFUNDING: '退款中',
  REFUNDED: '已退款'
}

function statusText(status, fallback) {
  if (fallback) return fallback
  return STATUS_TEXT[status] || status || '未知'
}

/** 是否处于「可支付」状态，用于订单列表是否显示支付按钮 */
function payable(status) {
  return status === 'CREATED'
}

module.exports = { img, money, datetime, freshnessText, statusText, payable, IMAGE_BASE }
