import request from './request'

/** 智能定价建议列表 */
export function pricingSuggestions() {
  return request.get('/merchant/pricing/suggestions')
}

/** 采纳定价建议（写入/更新动态折扣） */
export function applyPricing(productId, rate) {
  return request.post('/merchant/pricing/apply', null, { params: { productId, rate } })
}

/** 撤销动态折扣 */
export function revertPricing(productId) {
  return request.post('/merchant/pricing/revert', null, { params: { productId } })
}
