import request from './request'

/** 菜谱推荐：按订单食材（orderNo）或单件商品（productId）匹配，limit 默认 3 */
export function recipeRecommend(params) {
  return request.get('/recipes/recommend', { params })
}
