import request from './request'

/** 我的购物车 */
export function cartList() {
  return request.get('/cart')
}

/** 加入购物车 */
export function cartAdd(data) {
  return request.post('/cart', data)
}

/** 修改数量 / 勾选 */
export function cartUpdate(id, data) {
  return request.put(`/cart/${id}`, data)
}

/** 删除条目 */
export function cartRemove(id) {
  return request.delete(`/cart/${id}`)
}
