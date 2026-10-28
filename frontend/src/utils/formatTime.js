/**
 * 时间展示格式化（零依赖）。
 *
 * 后端有两种口径，都要能吃：
 *   1. Spring Boot 的 LocalDateTime 字符串，如 `2026-10-25T10:00:00`
 *   2. web-preview 演示后端的毫秒时间戳，如 `1792840632431`（含历史持久化数据）
 * 直接绑到表格里会把第 2 种渲染成一串裸数字，所以统一走这里。
 */
export function formatTime(value, fallback = '-') {
  if (value == null || value === '') return fallback
  if (typeof value === 'number' || /^\d{10,13}$/.test(String(value))) {
    const n = Number(value)
    const d = new Date(n < 1e12 ? n * 1000 : n)
    if (Number.isNaN(d.getTime())) return fallback
    const p = (x) => String(x).padStart(2, '0')
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
  }
  return String(value).replace('T', ' ').slice(0, 16)
}
