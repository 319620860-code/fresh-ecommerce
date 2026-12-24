/**
 * 构建后预渲染：产出 7 个栏目页 + 16 个商品页的静态 HTML。
 *
 * 流程：
 *  1. 起一个临时 mock API（复用 web-preview/server.js，PERSIST=0，状态写临时目录）；
 *  2. 起本地静态服务托管 dist，/api 反代到 mock，未知路径回退 index.html（深链刷新不 404）；
 *  3. 用本机 Chrome 无头模式逐路由抓取渲染后的 document，写回 dist/<route>/index.html；
 *  4. 通过 HTTP 重新拉取每个路由，确认 HTML 里已有 h1/正文，不是空壳。
 *
 * 失败策略：找不到 Chrome、mock 起不来、单页超时 → 打印警告并跳过，退出码 0，
 * 保证 `npm run build`（含 postbuild）在任何构建机都能过；已产出的路由会保留。
 *
 * 用法：node scripts/prerender.mjs
 */
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { createServer, request as httpRequest } from 'node:http'
import { tmpdir } from 'node:os'
import { dirname, extname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawn } from 'node:child_process'
import { CATEGORY_PAGES } from '../src/config/siteInfo.js'
import { PRODUCTS } from './lib/products.mjs'
import { createPage, evaluate, freePort, launchChrome, sleep, waitFor } from './lib/chrome.mjs'

/**
 * 构建期开关：PRERENDER=0/false/skip/off 时跳过无头渲染。
 * Docker 构建阶段不装 Chromium，用 `ENV PRERENDER=0` 跳过；本地与发布机保持完整预渲染。
 * 跳过时 dist 里只有 Vite 产出的 SPA 壳，后端 SpaMetaController#readIndex 会回落到根 index.html。
 */
const PRERENDER_OFF = ['0', 'false', 'skip', 'off'].includes(String(process.env.PRERENDER ?? '').toLowerCase())
if (PRERENDER_OFF) {
  console.log(`[prerender] PRERENDER=${process.env.PRERENDER}，跳过预渲染，沿用 Vite 构建产物`)
  process.exit(0)
}

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const DIST = resolve(ROOT, 'dist')
const SHELL = resolve(DIST, 'index.html')
const WEB_PREVIEW = resolve(ROOT, '../web-preview')

const ROUTES = [
  ...CATEGORY_PAGES.filter((page) => page.path !== '/').map((page) => page.path),
  ...PRODUCTS.map((product) => `/product/${product.id}`),
  '/'
]

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.avif': 'image/avif',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.txt': 'text/plain; charset=utf-8',
  '.xml': 'application/xml; charset=utf-8'
}

function sendFile(res, file) {
  const body = readFileSync(file)
  res.writeHead(200, {
    'Content-Type': MIME[extname(file).toLowerCase()] || 'application/octet-stream',
    'Content-Length': body.length,
    'Cache-Control': 'no-store'
  })
  res.end(body)
}

/** 静态服务：/api 反代 mock，其余走 dist 文件 + SPA 回退 */
function startStaticServer(apiPort, port) {
  const server = createServer((req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1')
    const pathname = decodeURIComponent(url.pathname)

    if (pathname.startsWith('/api') || pathname.startsWith('/uploads')) {
      const upstream = httpRequest(
        {
          host: '127.0.0.1',
          port: apiPort,
          path: req.url,
          method: req.method,
          headers: { ...req.headers, host: `127.0.0.1:${apiPort}` }
        },
        (up) => {
          res.writeHead(up.statusCode || 502, up.headers)
          up.pipe(res)
        }
      )
      upstream.on('error', () => {
        res.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' })
        res.end('mock api unavailable')
      })
      req.pipe(upstream)
      return
    }

    const safePath = pathname.replace(/\\/g, '/').replace(/\.{2,}/g, '')
    const direct = resolve(DIST, `.${safePath}`)
    if (direct.startsWith(DIST) && existsSync(direct) && !direct.endsWith('/')) {
      try {
        sendFile(res, direct)
        return
      } catch {
        /* 目录或读失败，继续走回退 */
      }
    }

    const indexCandidate = resolve(DIST, `.${safePath}`, 'index.html')
    if (indexCandidate.startsWith(DIST) && existsSync(indexCandidate)) {
      sendFile(res, indexCandidate)
      return
    }

    // 带扩展名的资源不存在就 404，别把 index.html 当 JS/CSS 返回
    if (extname(safePath)) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
      res.end('not found')
      return
    }

    sendFile(res, SHELL)
  })

  return new Promise((resolvePromise, reject) => {
    server.once('error', reject)
    server.listen(port, '127.0.0.1', () => resolvePromise(server))
  })
}

async function startMock(apiPort) {
  const stateDir = mkdtempSync(join(tmpdir(), 'xd-prerender-state-'))
  const sourceState = resolve(ROOT, '../app-data/state.json')
  if (existsSync(sourceState)) cpSync(sourceState, join(stateDir, 'state.json'))

  const env = { ...process.env, BIND_PORT: String(apiPort), STATE_DIR: stateDir, PERSIST: '0' }
  delete env.PORT

  const proc = spawn(process.execPath, ['server.js'], {
    cwd: WEB_PREVIEW,
    env,
    stdio: 'ignore',
    windowsHide: true
  })

  const deadline = Date.now() + 20000
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`http://127.0.0.1:${apiPort}/api/products?limit=1`)
      if (res.ok) return { proc, stateDir }
    } catch {
      /* 还没起来 */
    }
    await sleep(250)
  }
  try {
    proc.kill()
  } catch {
    /* ignore */
  }
  throw new Error('mock API 启动超时')
}

function readyExpression(route) {
  if (route.startsWith('/product/')) {
    return `document.readyState === 'complete'
      && !!document.querySelector('h1')
      && document.querySelector('#app')?.innerText.includes('¥')`
  }
  if (route === '/') {
    return `document.readyState === 'complete' && !!document.querySelector('h1')`
  }
  return `document.readyState === 'complete'
    && (document.querySelector('#app')?.innerText.trim().length || 0) > 120`
}

async function main() {
  if (!existsSync(SHELL)) {
    console.warn('[prerender] dist/index.html 不存在，跳过（先执行 vite build）')
    return
  }

  const chrome = await launchChrome()
  if (!chrome) {
    console.warn('[prerender] 未找到本机 Chrome，跳过预渲染（不影响构建）')
    return
  }

  const apiPort = await freePort()
  const port = await freePort()
  let mock
  let server
  let page
  try {
    mock = await startMock(apiPort)
    server = await startStaticServer(apiPort, port)
    page = await createPage(chrome.port)

    const origin = `http://127.0.0.1:${port}`
    const done = []
    for (const route of ROUTES) {
      const url = `${origin}${route}`
      await page.send('Page.navigate', { url })
      const ready = await waitFor(page, readyExpression(route), { timeoutMs: 25000 })
      // 留一点时间给异步接口与 onMounted 里的 JSON-LD 注入
      await sleep(ready ? 700 : 300)
      const html = await evaluate(page, 'document.documentElement.outerHTML')
      if (!html || !html.includes('id="app"')) {
        console.warn(`[prerender] ${route} 抓取失败，跳过`)
        continue
      }
      // 根路由（/ 会重定向到 /home）的预渲染产物必须写到 /home/index.html。
      // 不能覆盖 dist/index.html —— 它是所有「未预渲染路由」的 SPA 回退壳：
      // 一旦塞入首页内容，/products、/product/:id 等页面会先渲染首页再整页替换成目标页，
      // 实测产生 CLS 0.2220（列表页）/ 0.8810（详情页），远超声学阈值 0.25。
      const target =
        route === '/' ? resolve(DIST, './home', 'index.html') : resolve(DIST, `.${route}`, 'index.html')
      mkdirSync(dirname(target), { recursive: true })
      writeFileSync(target, `<!DOCTYPE html>\n${html}`, 'utf8')
      const hasH1 = /<h1[\s>]/i.test(html)
      console.log(
        `[prerender] ${route} ${ready ? 'ok' : 'timeout'} ${hasH1 ? 'h1:yes' : 'h1:no'} ${(html.length / 1024).toFixed(1)}KB`
      )
      done.push(route)
    }

    // 通过 HTTP 复检：深链能拿到预渲染正文，不是空壳
    let passed = 0
    for (const route of ROUTES) {
      const res = await fetch(`${origin}${route}`)
      const html = await res.text()
      if (res.ok && /<div id="app"[^>]*>\s*<[^>]+>/.test(html) && /<h1[\s>]/i.test(html)) passed += 1
    }
    console.log(`[prerender] 完成 ${done.length}/${ROUTES.length} 路由，深链复检通过 ${passed}/${ROUTES.length}`)
  } finally {
    try {
      page?.close()
    } catch {
      /* ignore */
    }
    try {
      server?.close()
    } catch {
      /* ignore */
    }
    try {
      mock?.proc.kill()
    } catch {
      /* ignore */
    }
    if (mock?.stateDir) {
      try {
        rmSync(mock.stateDir, { recursive: true, force: true })
      } catch {
        /* ignore */
      }
    }
    chrome.close()
  }
}

main().catch((err) => {
  console.warn(`[prerender] 预渲染失败（保留 SPA 降级，不阻断构建）：${err.message}`)
})
