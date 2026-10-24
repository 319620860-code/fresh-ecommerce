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
