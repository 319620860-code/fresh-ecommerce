import request from './request'

/** 秒杀活动列表 */
export function seckillList() {
  return request.get('/seckills')
}

/** 节气秒杀专场：当前节气上下文 + 来源为 solar-term 的场次 */
export function solarTermSeckill() {
  return request.get('/seckills/solar-term')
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
