import request from './request'

/** 品牌馆商家列表（公开）：过审店铺 + 是否已配置宣传页 */
export function publicPromoShops() {
  // silent：宣传页配置目前只在演示后端提供，Spring Boot 后端无此路由会返回 401；
  // 标记可选后调用方自行降级（品牌馆空态 / 店名兜底），不会把访客踢到登录页
  return request.get('/public/promo-shops', { silent: true })
}
