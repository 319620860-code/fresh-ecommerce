/**
 * 站外投放渠道标记（可投放性）：`?src=` 落地页参数 → 会话内留存 → 随请求头带回建单。
 *
 * 为什么存会话而不是 localStorage：渠道归因的口径是「这一次浏览是被谁带来的」，
 * 跨会话长期留存会把三天前朋友圈带来的会话算到今天的全店流量里，读数会失真。
 *
 * 为什么前后端都要再洗一遍：这个值外部可写，最终落 `order.traffic_source` 并进商家后台表格，
 * 只在前端洗等于把存储型 XSS 的闸门交给调用方。镜像 `lib/traffic-source.js` 与
 * Java `TrafficSourceContext.sanitize` 用的是同一条白名单正则。
 */
const KEY = 'fresh_traffic_src'
const VALID = /^[A-Za-z0-9_-]{1,48}$/

/** 从 URL 收渠道码：命中则覆盖会话里的旧值（同一会话里最后一次点击归因） */
export function captureTrafficSource(search = window.location.search) {
  const raw = new URLSearchParams(search).get('src')
  if (raw == null) return trafficSourceValue()
  const v = String(raw).trim()
  if (!VALID.test(v)) {
    sessionStorage.removeItem(KEY)
    return null
  }
  sessionStorage.setItem(KEY, v)
  return v
}

export function trafficSourceValue() {
  const v = sessionStorage.getItem(KEY)
  return v && VALID.test(v) ? v : null
}

/** 供 api 层拼请求头；无渠道标记时返回空对象，不给每个请求加空头 */
export function trafficSourceHeaders() {
  const v = trafficSourceValue()
  return v ? { 'X-Traffic-Source': v } : {}
}
