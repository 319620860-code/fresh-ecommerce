import request from './request'

/**
 * 上报用户行为（VIEW/CLICK/CART/ORDER）。
 * 埋点为旁路能力：失败静默，绝不影响用户主流程。
 */
export function recordBehavior(payload) {
  return request.post('/behaviors', payload).catch(() => {})
}
