import service from './request'

/**
 * 上传商品图片（需商家 / 管理员登录）。
 * @param {File|Blob} file 图片文件（JPG/PNG/WebP，≤5MB，前端已压缩）
 * @returns {Promise<string>} 可直接入库 main_image 的访问路径，如 /products/p_ab12cd34ef56.webp
 */
export async function uploadImage(file) {
  const form = new FormData()
  form.append('file', file)
  const res = await service.post('/upload/image', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000
  })
  return res.data
}

/**
 * AI 去背景：上传 PNG 返回透明底 PNG 访问路径（商家 / 管理员）。
 * @param {File|Blob} file 仅 PNG（前端已把主图统一转成 PNG）
 * @returns {Promise<string>} 如 /products/rb_ab12cd34ef56.png
 */
export async function removeImageBackground(file) {
  const form = new FormData()
  form.append('file', file)
  const res = await service.post('/upload/remove-bg', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 60000
  })
  return res.data
}

/**
 * 一键修图：抠主体 → 换背景/场景 → 修光色 → 多比例多尺寸（同步返回，无轮询）。
 *
 * 刻意不传 productId：后端带 productId 时会立刻改写商品表图片字段，
 * 这里只把结果回填表单，点「保存」才落库，原图与「还原」才有意义。
 * provider 由后端配置决定（默认本地 rembg），前端不指定模型。
 *
 * @param {File|Blob} file 待修的原图
 * @param {{background?: string, color?: string, category?: string}} options
 *        background: SCENE(默认) | WHITE | COLOR | TEMPLATE；category: 品类/场景提示
 * @returns {Promise<object>} ImgResult：mainImage / images / variants / elapsedMs / warnings / message
 */
export async function enhanceProductImage(file, options = {}) {
  const form = new FormData()
  form.append('file', file)
  const { background = 'SCENE', color, category } = options
  if (background) form.append('background', background)
  if (color) form.append('color', color)
  if (category) form.append('category', category)
  const res = await service.post('/products/image/enhance', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
    // 失败文案由调用处统一提示，避免请求层再弹一条重复的错误
    silent: true
  })
  return res.data
}

/**
 * 上传质检报告（图片或 PDF）。后端 /api/upload/report 原样存储，不裁剪不转码。
 * @param {File|Blob} file JPG/PNG/WebP/PDF，≤5MB
 * @returns {Promise<string>} 可直接入库 qualityReportUrl 的访问路径
 */
export async function uploadReport(file) {
  const form = new FormData()
  form.append('file', file)
  const res = await service.post('/upload/report', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000
  })
  return res.data
}
