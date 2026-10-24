import request from './request'

/** 某商品最近温度记录（全程温控追溯，倒序） */
export function coldChainTemperature(productId) {
  return request.get('/cold-chain/temperature', { params: { productId } })
}

/** 温区选项（商品表单下拉用） */
export function coldChainZones() {
  return request.get('/cold-chain/zones')
}

/** 演示：为某冷链商品注入一次超温记录，使下次发货被拦截 */
export function coldChainSimulateBreach(productId) {
  return request.post('/cold-chain/simulate-breach', null, { params: { productId } })
}
