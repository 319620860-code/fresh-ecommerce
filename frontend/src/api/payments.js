import request from './request'

/** 创建支付单（返回模拟二维码 codeUrl）；config 可选，用于重试时关闭统一 toast */
export function paymentCreate(orderId, channel, config) {
  return request.post('/payments/create', { orderId, channel }, config)
}

/** 创建组支付单（跨店合单：out_trade_no = 组号，一笔支付覆盖整组）；config 同上 */
export function paymentCreateGroup(groupNo, channel, config) {
  return request.post('/payments/group/create', { groupNo, channel }, config)
}

/** 模拟支付成功确认 */
export function paymentConfirm(payNo) {
  return request.post(`/payments/${payNo}/confirm`)
}

/** 查询支付单状态 */
export function paymentGet(payNo) {
  return request.get(`/payments/${payNo}`)
}

/** 支付方式列表 + 当前偏好 */
export function paymentChannels() {
  return request.get('/payments/channels')
}

/** 更新支付方式偏好（只能选已开通渠道） */
export function paymentPreferenceSet(data) {
  return request.post('/payments/preference', data)
}
