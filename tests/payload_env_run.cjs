// 临时探针：用发布载荷里的 runtime.env 起镜像（真实支付宝/高德/SMTP/天气源）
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
require(path.resolve(__dirname, '..', 'web-preview', 'server.js'))
