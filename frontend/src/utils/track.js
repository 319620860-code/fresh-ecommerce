import { recordBehavior } from '@/api/behavior'

/**
 * 推荐位归因埋点：
 * - 曝光按「来源 + 商品」在会话内去重，避免滚动/重渲染把曝光数刷高
 * - 点击不去重（用户真实点击行为），服务端另有 5 分钟同类型去重
 * - 全部旁路静默，失败不影响主流程
 */
const exposed = new Set()

export function trackExpose(products, source) {
  if (!Array.isArray(products) || !source) return
  for (const p of products) {
    const id = Number(p && (p.id || p.productId))
    if (!id) continue
    const key = `${source}:${id}`
    if (exposed.has(key)) continue
    exposed.add(key)
    recordBehavior({ productId: id, type: 'EXPOSE', source })
  }
}

export function trackClick(product, source) {
  const id = Number(product && (product.id || product.productId))
  if (!id || !source) return
  recordBehavior({ productId: id, type: 'CLICK', source })
}

/** 复购入口单独算一类来源，便于看板区分「推荐」与「补货提醒」 */
export const TRACK_SOURCE = {
  HOME_REC: 'rec:home',
  DETAIL_REC: 'rec:detail',
  CART_CROSS: 'rec:cart',
  REPURCHASE: 'rec:repurchase'
}
