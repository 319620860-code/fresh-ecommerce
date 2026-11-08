import { nextTick } from 'vue'

/**
 * 把结果区滚入视口并短暂高亮，让「点了查询」有明确落点。
 * target 支持 ref / 组件实例 / DOM 元素。
 */
export async function scrollToResult(target, { block = 'start' } = {}) {
  await nextTick()
  const raw = target && target.value !== undefined ? target.value : target
  const el = raw && raw.$el ? raw.$el : raw
  if (!el || typeof el.scrollIntoView !== 'function') return
  el.scrollIntoView({ behavior: 'smooth', block })
  if (!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '-1')
  try { el.focus({ preventScroll: true }) } catch (e) { /* 非可聚焦元素忽略 */ }
  const prev = el.style.boxShadow
  el.style.transition = 'box-shadow .25s'
  el.style.boxShadow = '0 0 0 3px rgba(64, 158, 255, .35)'
  window.setTimeout(() => { el.style.boxShadow = prev || '' }, 1100)
}
