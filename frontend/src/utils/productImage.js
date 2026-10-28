// 商品主图渲染辅助：判断 mainImage 是真实图片引用（路径/URL）还是 emoji/文本
export function isImageRef(v) {
  return typeof v === 'string' && v.length > 0 &&
    (v.startsWith('/') || v.startsWith('http://') || v.startsWith('https://') || v.startsWith('data:'))
}

// 是否为 PDF 文档引用（按访问路径后缀，避免依赖 Content-Type）
export function isPdf(v) {
  return typeof v === 'string' && /\.pdf$/i.test(v)
}
