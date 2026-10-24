import request from './request'

/** 创建支付单（返回模拟二维码 codeUrl） */
export function paymentCreate(orderId) {
  return request.post('/payments/create', { orderId })
}

/** 模拟支付成功确认 */
export function paymentConfirm(payNo) {
  return request.post(`/payments/${payNo}/confirm`)
}

/** 查询支付单状态 */
export function paymentGet(payNo) {
  return request.get(`/payments/${payNo}`)
}
