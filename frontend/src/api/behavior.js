import request from './request'

/**
 * 上报一条行为。
 * silent：埋点是旁路，401/网络失败都不该弹提示；
 * 而 request.js 对非 silent 的 401 会清登录态并跳登录页——首页会被埋点自己踢飞。
 */
export function recordBehavior(payload) {
  return request.post('/behaviors', payload, { silent: true }).catch(() => {})
}

/**
 * 批量上报同一类型/来源的行为（主要用于一屏商品卡片的曝光）。
 *
 * 一屏 8 个商品如果逐条 POST，就是 8 次 HTTP 往返；在跨境链路上每次往返约 400ms，
 * 这些曝光请求会和首屏的真实数据请求抢带宽。合并为 1 次后往返数从 N 降到 1。
 * 服务端仍逐条落库并保留 5 分钟去重，口径不变。
 */
export function recordBehaviorBatch(payload) {
  return request.post('/behaviors/batch', payload, { silent: true }).catch(() => {})
}
