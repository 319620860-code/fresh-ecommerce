import request from './request'

/** 我的地址列表 */
export function addressList() {
  return request.get('/addresses')
}

/** 新增地址 */
export function addressAdd(data) {
  return request.post('/addresses', data)
}

/** 修改地址 */
export function addressUpdate(id, data) {
  return request.put(`/addresses/${id}`, data)
}

/** 删除地址 */
export function addressRemove(id) {
  return request.delete(`/addresses/${id}`)
}

/** 设为默认地址 */
export function addressSetDefault(id) {
  return request.put(`/addresses/${id}/default`)
}

/** 配送区域列表（运费/起送价） */
export function deliveryZoneList() {
  return request.get('/delivery-zones')
}

/** 冷链覆盖判定（系统按省+城市+区县算，供地址表单只读展示） */
export function coldChainCheck(city, district, province) {
  return request.get('/addresses/cold-chain', {
    params: { city, district, ...(province ? { province } : {}) }
  })
}
