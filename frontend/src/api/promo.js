import request from './request'

/** 品牌馆商家列表（公开）：过审店铺 + 是否已配置宣传页 */
export function publicPromoShops() {
  return request.get('/public/promo-shops')
}
