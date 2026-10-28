import request from './request'

/** 发起平台介入（类型与退款金额由服务端按订单事实核算） */
export function platformTicketCreate(data) {
  return request.post('/platform-tickets', data)
}

/** 我的平台介入工单（可按订单号过滤） */
export function platformMyTickets(params) {
  return request.get('/platform-tickets', { params })
}
