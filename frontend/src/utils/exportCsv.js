/**
 * 前端 CSV 导出工具（零依赖，Excel 可直接打开）。
 *
 * 关键点：内容开头写入 UTF-8 BOM（\ufeff），否则 Excel 打开中文会乱码。
 * 用法：
 *   exportCsv('本店订单', [{ prop: 'orderNo', label: '订单号' }], rows)
 *   exportCsv('库存预警', [{ prop: (r) => r.statusText, label: '状态' }], rows)
 */

/** 转义单元格：双引号翻倍并整体包裹，避免逗号 / 换行破坏列结构 */
function escapeCell(value) {
  if (value === null || value === undefined) return '""'
  return `"${String(value).replace(/"/g, '""')}"`
}

/** 取单元格原始值：prop 支持字符串字段名或取值函数 */
function resolve(row, col) {
  const raw = typeof col.prop === 'function' ? col.prop(row) : row[col.prop]
  return col.format ? col.format(raw, row) : raw
}

function timestamp() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}`
}

/**
 * 导出 CSV 并触发浏览器下载。
 *
 * @param {string} filename 文件名（不含扩展名与时间戳）
 * @param {Array<{prop: string|Function, label: string, format?: Function}>} columns 列定义
 * @param {Array<Object>} rows 数据行
 * @returns {number} 导出的行数
 */
export function exportCsv(filename, columns, rows) {
  if (!rows || rows.length === 0) {
    throw new Error('没有可导出的数据')
  }
  const header = columns.map((c) => escapeCell(c.label)).join(',')
  const body = rows.map((row) => columns.map((c) => escapeCell(resolve(row, c))).join(',')).join('\r\n')
  const csv = '\ufeff' + header + '\r\n' + body

  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${filename}_${timestamp()}.csv`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
  return rows.length
}
