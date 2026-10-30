import request from './request'

/** 兑换卡密（会员激活码） */
export function cardKeyRedeem(code) {
  return request.post('/card-keys/redeem', { code })
}

/** 我的兑换记录 */
export function cardKeyRecords() {
  return request.get('/card-keys/records')
}

/** 平台端：卡密批次分页（keyword 匹配批次号/名称） */
export function adminCardKeyBatches(params) {
  return request.get('/admin/card-keys/batches', { params })
}

/** 平台端：新建批次并批量生成卡密 */
export function adminCardKeyBatchCreate(form) {
  return request.post('/admin/card-keys/batches', form)
}

/** 平台端：停用批次并作废批内未兑换码 */
export function adminCardKeyBatchRevoke(id) {
  return request.post(`/admin/card-keys/batches/${id}/revoke`)
}

/** 平台端：单码分页（batchId / status：UNUSED、USED、REVOKED、EXPIRED） */
export function adminCardKeyCodes(params) {
  return request.get('/admin/card-keys/codes', { params })
}

/** 平台端：作废单码 */
export function adminCardKeyCodeRevoke(id) {
  return request.post(`/admin/card-keys/codes/${id}/revoke`)
}
