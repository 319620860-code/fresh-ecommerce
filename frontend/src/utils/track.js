import { recordBehavior, recordBehaviorBatch } from '@/api/behavior'
import { useUserStore } from '@/stores/user'

/**
 * 推荐位归因埋点：
 * - 曝光按「来源 + 商品」在会话内去重，避免滚动/重渲染把曝光数刷高
 * - 曝光批量上报：一屏 N 个商品合并成 1 次请求（服务端仍逐条落库）
 * - 点击不去重（用户真实点击行为），服务端另有 5 分钟同类型去重
 * - 全部旁路静默，失败不影响主流程
 * - 未登录直接跳过：埋点接口需要登录，未登录时发出去只会得到 401，
 *   白付一次跨境往返（实测首页会因此多发 8 次无用请求）
 */
const exposed = new Set()

/** 单次批量上报上限，与后端 BatchForm 的 @Size(max=50) 对齐 */
const BATCH_LIMIT = 50

function isLoggedIn() {
  try {
    return !!useUserStore().token
  } catch (e) {
    // pinia 尚未就绪（极端情况）时按未登录处理，宁可少记一次曝光
    return false
  }
}

export function trackExpose(products, source) {
  if (!Array.isArray(products) || !source) return
  if (!isLoggedIn()) return

  const ids = []
  for (const p of products) {
    const id = Number(p && (p.id || p.productId))
    if (!id) continue
    const key = `${source}:${id}`
    if (exposed.has(key)) continue
    exposed.add(key)
    ids.push(id)
  }
  if (!ids.length) return

  for (let i = 0; i < ids.length; i += BATCH_LIMIT) {
    recordBehaviorBatch({
      productIds: ids.slice(i, i + BATCH_LIMIT),
      type: 'EXPOSE',
      source
    })
  }
}

export function trackClick(product, source) {
  const id = Number(product && (product.id || product.productId))
  if (!id || !source) return
  if (!isLoggedIn()) return
  recordBehavior({ productId: id, type: 'CLICK', source })
}

/** 复购入口单独算一类来源，便于看板区分「推荐」与「补货提醒」 */
export const TRACK_SOURCE = {
  HOME_REC: 'rec:home',
  DETAIL_REC: 'rec:detail',
  CART_CROSS: 'rec:cart',
  REPURCHASE: 'rec:repurchase'
}
