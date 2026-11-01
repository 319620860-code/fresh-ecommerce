import request from './request'

/**
 * 上报用户行为（VIEW/CLICK/CART/ORDER）。
 * 埋点为旁路能力：失败静默，绝不影响用户主流程。
 */
export function recordBehavior(payload) {
  // silent 必带：访客没有登录态，真后端会对这个 POST 回 401，
  // 而 request.js 对非 silent 的 401 会清登录态并跳登录页——首页会被埋点自己踢飞。
  return request.post('/behaviors', payload, { silent: true }).catch(() => {})
}
