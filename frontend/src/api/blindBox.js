import request from './request'

/** 在售盲盒列表（公开，不含内含商品明细） */
export function blindBoxList() {
  return request.get('/blind-boxes')
}

/** 盲盒详情（公开） */
export function blindBoxDetail(id) {
  return request.get(`/blind-boxes/${id}`)
}

/** 购买盲盒（登录）：扣盲盒库存并按商品原价占比生成订单 */
export function blindBoxBuy(id, addressId) {
  return request.post(`/blind-boxes/${id}/order`, { addressId })
}

/** 商家：我的盲盒（含内容明细） */
export function merchantBlindBoxes() {
  return request.get('/merchant/blind-boxes')
}

/** 商家：创建盲盒 */
export function merchantBlindBoxCreate(data) {
  return request.post('/merchant/blind-boxes', data)
}

/** 商家：上下架 */
export function merchantBlindBoxStatus(id, status) {
  return request.put(`/merchant/blind-boxes/${id}/status`, null, { params: { status } })
}
