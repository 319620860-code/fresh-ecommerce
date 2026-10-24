import request from './request'

/** 预售活动列表 */
export function presaleList() {
  return request.get('/presales')
}

/** 预售活动详情 */
export function presaleDetail(id) {
  return request.get(`/presales/${id}`)
}

/** 预约/抢购（返回创建的待支付订单）；addressId 可空，空则用默认地址 */
export function presaleReserve(id, addressId) {
  const q = addressId ? `?addressId=${addressId}` : ''
  return request.post(`/presales/${id}/reserve${q}`)
}
