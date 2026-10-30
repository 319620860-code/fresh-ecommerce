/** 商品对比选择（localStorage，最多 4 件）：跨页面共享，刷新不丢 */
const KEY = 'fresh_compare_ids'
const MAX = 4

export function getCompareIds() {
  try {
    const raw = localStorage.getItem(KEY)
    const arr = raw ? JSON.parse(raw) : []
    return Array.isArray(arr) ? arr.map(Number).filter((x) => x > 0).slice(0, MAX) : []
  } catch (e) {
    return []
  }
}

function save(ids) {
  try {
    localStorage.setItem(KEY, JSON.stringify(ids.slice(0, MAX)))
  } catch (e) {
    // localStorage 不可用时静默（对比仅是增强功能）
  }
}

/** 返回 { added, ids }；满 4 件时 added=false 且 ids 不变 */
export function addCompare(id) {
  const ids = getCompareIds()
  if (ids.includes(id)) return { added: false, duplicate: true, ids }
  if (ids.length >= MAX) return { added: false, full: true, ids }
  ids.push(id)
  save(ids)
  return { added: true, ids }
}

export function removeCompare(id) {
  const ids = getCompareIds().filter((x) => x !== id)
  save(ids)
  return ids
}

export function clearCompare() {
  save([])
  return []
}

export function hasCompare(id) {
  return getCompareIds().includes(id)
}
