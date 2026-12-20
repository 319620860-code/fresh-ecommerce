/**
 * 生产只读接口巡检：确认隧道协议切换后各条链路仍正常。
 *
 * 只打 GET / 匿名或只读接口，不写库、不造数，可随时复跑。
 * 运行：node tests/perf/readonly_sweep.js [baseUrl]
 */
const https = require('https')
const http = require('http')
const zlib = require('zlib')

const BASE = process.argv[2] || 'https://www.xianda.me'

const CASES = [
  { path: '/', expect: 'html', note: 'SPA 入口' },
  { path: '/screen', expect: 'html', note: '数据大屏（SPA 回退）' },
  { path: '/api/products?page=1&size=10', expect: 'json', note: '商品分页' },
  { path: '/api/categories', expect: 'json', note: '分类树' },
  { path: '/api/products/recommend?limit=4', expect: 'json', note: '首页推荐' },
  { path: '/api/seckills', expect: 'json', note: '秒杀列表' },
  { path: '/api/products/hot?limit=4', expect: 'json', note: '热销榜' },
  { path: '/api/delivery-zones', expect: 'json', note: '配送区' },
  { path: '/api/payments/alipay/return', expect: 'html', note: '支付宝回跳页（缺参分支）' },
  { path: '/actuator/health', expect: 'blocked', note: '运维端点应被隧道拦掉' },
  { path: '/actuator/prometheus', expect: 'blocked', note: '指标端点应被隧道拦掉' }
]

function fetchOnce(url, redirects = 0) {
  return new Promise((resolve) => {
    const lib = url.startsWith('https') ? https : http
    const t0 = Date.now()
    // 带压缩头并自行解压：真实浏览器一定会协商压缩，
    // 不带头测出来的首页大小是 70KB 未压缩值，会把「传输耗时」误算成「服务慢」
    const req = lib.get(url, { timeout: 25000, headers: { 'Accept-Encoding': 'gzip, br' } }, (res) => {
      if ((res.statusCode === 301 || res.statusCode === 302) && res.headers.location && redirects < 2) {
        res.resume()
        const next = new URL(res.headers.location, url).toString()
        resolve(fetchOnce(next, redirects + 1))
        return
      }
      const chunks = []
      res.on('data', (c) => chunks.push(c))
      res.on('end', () => {
        let buf = Buffer.concat(chunks)
        const enc = String(res.headers['content-encoding'] || '').toLowerCase()
        try {
          if (enc === 'gzip') buf = zlib.gunzipSync(buf)
          else if (enc === 'br') buf = zlib.brotliDecompressSync(buf)
          else if (enc === 'deflate') buf = zlib.inflateSync(buf)
        } catch (e) {
          // 解压失败保留原始字节，交由断言判定
        }
        const body = buf.toString('utf8')
        resolve({ status: res.statusCode, ms: Date.now() - t0, body, headers: res.headers, bytes: buf.length })
      })
    })
    req.on('error', (e) => resolve({ status: 0, ms: Date.now() - t0, body: '', error: e.message }))
    req.on('timeout', () => req.destroy(new Error('timeout')))
  })
}

async function main() {
  let pass = 0
  let fail = 0
  const rows = []

  for (const c of CASES) {
    const r = await fetchOnce(BASE + c.path)
    let okFlag = false
    let detail = ''

    if (c.expect === 'blocked') {
      // 运维端点必须不可达：404 / 403 都算通过，200 才是事故
      okFlag = r.status === 404 || r.status === 403
      detail = `status=${r.status}`
    } else if (c.expect === 'html') {
      okFlag = r.status === 200 && /<html/i.test(r.body)
      detail = `status=${r.status} html=${/<html/i.test(r.body)}`
    } else {
      let code = null
      try {
        code = JSON.parse(r.body).code
      } catch (e) {
        // 非 JSON
      }
      okFlag = r.status === 200 && code === 200
      detail = `status=${r.status} code=${code}`
    }

    if (okFlag) pass += 1
    else fail += 1
    rows.push({ ok: okFlag, ms: r.ms, path: c.path, note: c.note, detail, err: r.error })
    console.log(`  [${okFlag ? 'PASS' : 'FAIL'}] ${String(r.ms + 'ms').padEnd(7)} ${String(r.bytes || 0) + 'B'} ${c.path.padEnd(40)} ${detail}${r.error ? ' ' + r.error : ''}`)
  }

  const times = rows.map((r) => r.ms).sort((a, b) => a - b)
  const p50 = times[Math.floor(times.length * 0.5)] || 0
  const max = times[times.length - 1] || 0

  console.log(`\n结果：${pass} 通过 / ${fail} 失败 ｜ 延迟 P50 ${p50}ms / max ${max}ms`)
  process.exit(fail ? 1 : 0)
}

main()
