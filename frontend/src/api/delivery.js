import request from './request'

/** 骑手端：用订单级上报令牌换取本单配送信息（免登录，令牌即凭证） */
export function deliveryReportInfo(orderNo, token) {
  return request.get(`/delivery/${encodeURIComponent(orderNo)}/report-info`, { params: { token } })
}

/** 骑手端上报配送节点：event=NODE 推进一格，event=DELIVERED 直接结单 */
export function deliveryReportPush(orderNo, data) {
  return request.post(`/delivery/${encodeURIComponent(orderNo)}/report`, data)
}

/** 商家/平台：取某单的骑手上报链接（令牌按订单派生，可重复获取） */
export function merchantOrderReportLink(orderNo) {
  return request.get(`/merchant/orders/${encodeURIComponent(orderNo)}/report-link`)
}
