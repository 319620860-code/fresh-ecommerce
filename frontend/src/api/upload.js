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
