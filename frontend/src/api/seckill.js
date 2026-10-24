import request from './request'

/** 秒杀活动列表 */
export function seckillList() {
  return request.get('/seckills')
}

/** 秒杀活动详情 */
export function seckillDetail(id) {
  return request.get(`/seckills/${id}`)
}

/** 抢购（返回创建的待支付订单）；addressId 可空，空则用默认地址 */
export function seckillKill(id, addressId) {
  const q = addressId ? `?addressId=${addressId}` : ''
  return request.post(`/seckills/${id}/kill${q}`)
}
