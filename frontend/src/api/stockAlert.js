import request from './request'

/** 库存预警分页（status: PENDING/HANDLED/IGNORED，可空） */
export function stockAlertPage(params) {
  return request.get('/stock-alerts', { params })
}

/** 处理库存预警 */
export function handleStockAlert(id) {
  return request.post(`/stock-alerts/${id}/handle`)
}

/** 补货建议（双约束均衡：防缺货 vs 防损耗，冲突时返回折扣清仓建议） */
export function restockAdvice(productId) {
  return request.get('/stock-alerts/restock-advice', { params: { productId } })
}
