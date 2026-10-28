import service from './request'

/**
 * 上传售后凭证图片（D1，需登录）。
 * @param {File|Blob} file 凭证图片或 PDF（JPG/PNG/WebP/PDF，≤5MB）
 * @returns {Promise<string>} 访问路径，如 /evidence/e_ab12cd34ef56.jpg
 */
export async function uploadEvidence(file) {
  const form = new FormData()
  form.append('file', file)
  const res = await service.post('/aftersale/evidence', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000
  })
  return res.data
}

/**
 * 提交售后工单（D1）。
 * @param {Object} payload { orderNo, orderItemId, quantity, type, reason, evidenceUrls }
 */
export function aftersaleApply(payload) {
  return service.post('/aftersale/apply', payload)
}

/** 我的售后工单列表 */
export function aftersaleMy() {
  return service.get('/aftersale/my')
}
