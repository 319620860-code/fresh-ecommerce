// 高德地图渲染回归检查（2026-12-18 事故复盘后补）
//
// 事故：后端 CSP `script-src` 未放行 'unsafe-eval'，高德 JS API 2.0 的 WebGL 底图模块被拦，
// 控制台报 `N.Module.WebGLRender is not a constructor`，地图 canvas 退化为 0×0，订单页只剩灰底 + 标记。
// 当时无头测试把它当「第三方 SDK 噪音」过滤掉了；本检查专门盯死这一链路：
//   1) 响应头 CSP script-src 必须同时放行高德域名与 'unsafe-eval'（且不能放行 'unsafe-inline'）
//   2) /api/config/amap 配置可用（enabled + key + securityCode）
//   3) 在真实 CSP 下无头加载页面 → 插入高德 JS API 2.0 并建图 → canvas 尺寸 > 0、无 WebGLRender/unsafe-eval 报错
//
// 用法：node tests/amap_csp_check.cjs [BASE]（默认读环境 BASE / http://localhost:8081）
const { chromium } = require('playwright-core')

const BASE = (process.argv[2] || process.env.BASE || process.env.BASE_URL || 'http://localhost:8081').replace(/\/$/, '')
const EDGE = process.env.EDGE_PATH || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

let pass = 0
let fail = 0
function check(name, ok, detail = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'} | ${name}${detail ? ' | ' + String(detail).slice(0, 160) : ''}`)
}

function scriptSrcOf(csp) {
  return (String(csp || '').split(';').map((s) => s.trim()).find((s) => s.startsWith('script-src')) || '')
}

async function main() {
  // 1) CSP 响应头
  const home = await fetch(BASE + '/')
  const csp = home.headers.get('content-security-policy') || ''
  const scriptSrc = scriptSrcOf(csp)
  check('首页响应头带 CSP 且含 script-src', !!scriptSrc, scriptSrc)
  check('script-src 放行高德 SDK 域名（webapi.amap.com / *.amap.com）',
    /https:\/\/webapi\.amap\.com\b/.test(scriptSrc) && /https:\/\/\*\.amap\.com\b/.test(scriptSrc), scriptSrc)
  check("script-src 含 'unsafe-eval'（AMap 2.0 WebGL 渲染模块必需，缺了底图空白）",
    /'unsafe-eval'/.test(scriptSrc), scriptSrc)
  check("script-src 不放行 'unsafe-inline'", !/'unsafe-inline'/.test(scriptSrc), scriptSrc)

  // 2) 地图配置
  let cfg = {}
  try {
    cfg = ((await (await fetch(BASE + '/api/config/amap')).json()).data) || {}
  } catch (e) {
    cfg = {}
  }
  check('地图配置 enabled=true 且 key/securityCode 齐全',
    cfg.enabled === true && !!cfg.key && !!cfg.securityCode,
    `enabled=${cfg.enabled} key=${cfg.key ? 'set' : 'missing'} code=${cfg.securityCode ? 'set' : 'missing'}`)
  if (!(cfg.enabled === true && cfg.key)) {
    console.log(`\nPASS=${pass} FAIL=${fail}`)
    process.exitCode = 1
    return
  }

  // 3) 真实 CSP 下建图
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--no-sandbox'] })
  try {
    const page = await browser.newPage({ viewport: { width: 1100, height: 700 } })
    const badErrors = []
    page.on('pageerror', (e) => {
      const t = String((e && e.message) || e || '')
      if (/WebGLRender|unsafe-eval/i.test(t)) badErrors.push(t.slice(0, 160))
    })
    page.on('console', (m) => {
      if (m.type() !== 'error') return
      const t = m.text()
      // 高德控件点击触发的 javascript: 导航告警引用整段 script-src（里面自然含 'unsafe-eval' 字样），
      // 属控件固有噪声，不是「eval 被 CSP 拦截」；后者才是底图空白事故信号。
      if (/Running the JavaScript URL/i.test(t)) return
      if (/unsafe-eval/i.test(t) && /Content Security Policy/i.test(t)) badErrors.push('console: ' + t.slice(0, 160))
    })
    await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 40000 })
    await page.waitForTimeout(600)
    const res = await page.evaluate(async (c) => {
      const out = { loaded: false, created: false, cw: 0, ch: 0, err: '' }
      window._AMapSecurityConfig = { securityJsCode: c.securityCode }
      await new Promise((resolve) => {
        const s = document.createElement('script')
        s.src = 'https://webapi.amap.com/maps?v=2.0&key=' + encodeURIComponent(c.key)
        s.onload = () => { out.loaded = true; resolve() }
        s.onerror = () => { out.err = 'sdk script error'; resolve() }
        setTimeout(resolve, 8000)
        document.head.appendChild(s)
      })
      if (!window.AMap) { out.err = out.err || 'AMap global missing'; return out }
      const el = document.createElement('div')
      el.style.cssText = 'position:fixed;left:0;top:0;width:900px;height:500px;background:#eee;z-index:99999'
      document.body.appendChild(el)
      try {
        const map = new window.AMap.Map(el, { zoom: 13, viewMode: '2D', resizeEnable: true })
        out.created = true
        await new Promise((r) => setTimeout(r, 3500))
        const cv = el.querySelector('canvas')
        if (cv) { out.cw = cv.width; out.ch = cv.height }
        try { map.destroy() } catch (e) { /* ignore */ }
      } catch (e) {
        out.err = String((e && e.message) || e).slice(0, 160)
      }
      return out
    }, cfg)

    check('高德 JS API 2.0 在当前 CSP 下加载并建图', res.loaded && res.created, res.err || 'ok')
    check('地图 canvas 具有实际尺寸（非 0×0）', res.cw > 0 && res.ch > 0, `${res.cw}x${res.ch}`)
    check('无 WebGLRender / unsafe-eval 被 CSP 拦截的报错', badErrors.length === 0, badErrors[0] || '')
  } finally {
    await browser.close().catch(() => {})
  }

  console.log(`\nPASS=${pass} FAIL=${fail}`)
  process.exitCode = fail ? 1 : 0
}

main().catch((e) => {
  console.log('检查异常：', (e && e.message) || e)
  console.log(`\nPASS=${pass} FAIL=${fail + 1}`)
  process.exit(1)
})
