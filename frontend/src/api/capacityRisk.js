import request from './request'

/** 运力风险清单：已承诺半小时达、但当前无可派运力的在途订单；config 可传 { silent: true } */
export function adminCapacityRisks(params, config = {}) {
  return request.get('/admin/delivery-capacity/risks', { ...config, params })
}

/** 手动复核运力风险标记（不传 merchantId 则全量复核） */
export function refreshCapacityRisks(merchantId) {
  return request.post('/admin/delivery-capacity/refresh', null, { params: { merchantId } })
}

/** 某商家的骑手候选（含离线/满载，selectable 标记是否可派） */
export function capacityRiders(merchantId) {
  return request.get('/admin/delivery-capacity/riders', { params: { merchantId } })
}

/** 补派骑手；force=true 表示已与用户协商、允许给超时单补派（承诺时间仍不改写） */
export function assignCapacityRider(orderNo, riderId, force = false) {
  return request.post(`/admin/delivery-capacity/risks/${orderNo}/assign-rider`, { riderId, force })
}

/** 联系商家（投递站内通知） */
export function contactCapacityMerchant(orderNo, note) {
  return request.post(`/admin/delivery-capacity/risks/${orderNo}/contact-merchant`, { note })
}

/** 标记已处理（移出风险列表） */
export function handleCapacityRisk(orderNo, remark) {
  return request.post(`/admin/delivery-capacity/risks/${orderNo}/handle`, { remark })
}
