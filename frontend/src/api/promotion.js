import request from './request'

/**
 * 优惠试算（会员价 + 优惠券 + 积分抵扣），与下单使用同一引擎。
 * @param {Object} payload { lines: [{productId, quantity}], couponId, usePoints }
 */
export function promotionCalculate(payload) {
  return request.post('/promotions/calculate', payload)
}
