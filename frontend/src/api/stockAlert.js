import request from './request'

/** 库存预警分页（status: PENDING/HANDLED/IGNORED，可空）；config 可传 { silent: true } */
export function stockAlertPage(params, config = {}) {
  return request.get('/stock-alerts', { ...config, params })
}

/** 处置库存预警（action: RESTOCK/ADJUST_THRESHOLD/OFF_SHELF/EXPIRING_PROMO） */
export function handleStockAlert(id, payload) {
  return request.post(`/stock-alerts/${id}/handle`, payload || {})
}

/** 补货建议（双约束均衡：防缺货 vs 防损耗，冲突时返回折扣清仓建议） */
export function restockAdvice(productId) {
  return request.get('/stock-alerts/restock-advice', { params: { productId } })
}

/** 智能补货建议列表（以销定采联动）：仅返回建议补货的商品，附推荐供应商与采购单价 */
export function restockSuggestions() {
  return request.get('/stock-alerts/restock-suggestions')
}

/** 按补货建议一键生成采购单（数量缺省取建议量；供应商缺省自动推荐；单价缺省按最近采购价/成本价） */
export function restockPurchase(productId, quantity, supplierId, unitPrice) {
  return request.post('/stock-alerts/restock-purchase', { productId, quantity, supplierId, unitPrice })
}
