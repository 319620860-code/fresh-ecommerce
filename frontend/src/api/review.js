import request from './request'

/** 商品评价分页 + 汇总 */
export function productReviews(productId, params) {
  return request.get(`/reviews/product/${productId}`, { params })
}

/** 发表评价 */
export function createReview(data) {
  return request.post('/reviews', data)
}

/** 查询订单明细是否已评价 */
export function reviewByOrderItem(orderItemId) {
  return request.get(`/reviews/order-item/${orderItemId}`)
}
