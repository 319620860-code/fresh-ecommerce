// 临时探针：用发布载荷里的 runtime.env 起隔离实例（真实支付宝/高德/SMTP/天气源）
// PROBE_TARGET=web-online 起的是待发布载荷本体，web-preview（默认）起的是源目录
const fs = require('fs')
const path = require('path')

const file = path.resolve(__dirname, '..', 'web-online', 'runtime.env')
const text = fs.readFileSync(file, 'utf8').replace(/\r/g, '')
let injected = 0
for (const line of text.split('\n')) {
  const m = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$/)
  if (!m) continue
  let v = m[2].trim()
  if (/^".*"$/.test(v)) v = v.slice(1, -1)
  if (process.env[m[1]] === undefined) {
    process.env[m[1]] = v
    injected++
  }
}
console.log('[probe] 注入配置项数（只报数量）:', injected)
process.env.PORT = String(Number(process.env.PROBE_PORT || 3121))
process.env.PERSIST = process.env.PROBE_PERSIST || '0'
// PROBE_TARGET=web-online 起的是发布载荷本体（不是源目录），用于发布前自检
require(path.resolve(__dirname, '..', process.env.PROBE_TARGET || 'web-preview', 'server.js'))
