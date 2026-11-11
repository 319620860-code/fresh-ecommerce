// 商品主图渲染辅助：判断 mainImage 是真实图片引用（路径/URL）还是 emoji/文本
export function isImageRef(v) {
  return typeof v === 'string' && v.length > 0 &&
    (v.startsWith('/') || v.startsWith('http://') || v.startsWith('https://') || v.startsWith('data:'))
}

// 是否为 PDF 文档引用（按访问路径后缀，避免依赖 Content-Type）
export function isPdf(v) {
  return typeof v === 'string' && /\.pdf$/i.test(v)
}

// 构建期注入的图片版本号（vite.config.js 的 define）；直接跑源码时不存在，退化为空串
const IMAGE_VERSION = typeof __IMAGE_VERSION__ !== 'undefined' ? __IMAGE_VERSION__ : ''

/**
 * 商品图统一取址入口：本地 /products/** 追加 ?v=<构建版本>。
 *
 * 背景：/products/** 带 Cache-Control: max-age=86400 且文件名无内容指纹，
 * 换图后 Cloudflare 边缘最长 24 小时继续吐旧图。让 URL 随构建变化即可强制边缘回源。
 * 外部地址 / data: / blob: / 已带 v= 的地址原样返回，视觉与请求内容不变，只多一个查询串。
 */
export function withImageVersion(url) {
  if (!IMAGE_VERSION || typeof url !== 'string' || !url.startsWith('/products/')) return url
  if (/[?&]v=/.test(url)) return url
  return `${url}${url.includes('?') ? '&' : '?'}v=${IMAGE_VERSION}`
}

// 占位图同样走版本号（它也在 /products/ 下，同受边缘缓存影响）
export const PRODUCT_PLACEHOLDER = withImageVersion('/products/placeholder.svg')
