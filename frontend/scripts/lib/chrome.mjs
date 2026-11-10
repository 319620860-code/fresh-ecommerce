/**
 * 本机 Chrome + CDP 的极简封装（零第三方依赖，Node >= 22 自带 WebSocket/fetch）。
 *
 * 用途：
 *  - 预渲染：无头 Chrome 打开本地静态服务，抓取渲染后的 DOM；
 *  - 图片转码：Chrome canvas.toDataURL('image/webp') 输出 WebP。
 *
 * 找不到 Chrome 时返回 null，由调用方决定降级策略（构建不因此失败）。
 */
import { spawn } from 'node:child_process'
import { existsSync, mkdtempSync, rmSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'

const CHROME_CANDIDATES = [
  process.env.CHROME_PATH,
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
].filter(Boolean)

export function findChrome() {
  return CHROME_CANDIDATES.find((p) => existsSync(p)) || null
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

export function freePort() {
  return new Promise((resolve, reject) => {
    const srv = createServer()
    srv.once('error', reject)
    srv.listen(0, '127.0.0.1', () => {
      const { port } = srv.address()
      srv.close(() => resolve(port))
    })
  })
}

/**
 * 启动无头 Chrome。返回 { port, close } 或 null（机器上没有 Chrome）。
 */
export async function launchChrome({ timeoutMs = 20000 } = {}) {
  const exe = findChrome()
  if (!exe) return null
  const port = await freePort()
  const profile = mkdtempSync(join(tmpdir(), 'xd-chrome-'))
  const proc = spawn(
    exe,
    [
      `--remote-debugging-port=${port}`,
      '--remote-allow-origins=*',
      `--user-data-dir=${profile}`,
      '--headless=new',
      '--no-sandbox',
      '--disable-dev-shm-usage',
      '--disable-gpu',
      '--disable-extensions',
      '--disable-background-networking',
      '--no-first-run',
      '--no-default-browser-check',
      '--mute-audio',
      '--hide-scrollbars',
      'about:blank'
    ],
    { stdio: 'ignore', windowsHide: true }
  )

  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`http://127.0.0.1:${port}/json/version`)
      if (res.ok) {
        return {
          port,
          profile,
          close() {
            try {
              proc.kill()
            } catch {
              /* 已退出 */
            }
            try {
              rmSync(profile, { recursive: true, force: true })
            } catch {
              /* Windows 下 Chrome 可能短暂占用 profile，交给系统临时目录清理 */
            }
          }
        }
      }
    } catch {
      /* 还没起来 */
    }
    await sleep(200)
  }
  try {
    proc.kill()
  } catch {
    /* ignore */
  }
  throw new Error('Chrome 启动超时（CDP 端口未就绪）')
}

/** 新建一个页面并连上它的 CDP WebSocket */
export async function createPage(port) {
  const res = await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: 'PUT' })
  if (!res.ok) throw new Error(`创建 Chrome 页面失败: HTTP ${res.status}`)
  const target = await res.json()
  if (!target.webSocketDebuggerUrl) throw new Error('Chrome 未返回页面调试地址')

  const ws = new WebSocket(target.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    ws.onopen = resolve
    ws.onerror = () => reject(new Error('连接 Chrome 页面调试端口失败'))
  })

  let seq = 0
  const pending = new Map()
  ws.onmessage = (event) => {
    let msg
    try {
      msg = JSON.parse(event.data)
    } catch {
      return
    }
    if (!msg.id || !pending.has(msg.id)) return
    const { resolve, reject } = pending.get(msg.id)
    pending.delete(msg.id)
    if (msg.error) reject(new Error(msg.error.message || 'CDP 调用失败'))
    else resolve(msg.result)
  }

  function send(method, params = {}) {
    return new Promise((resolve, reject) => {
      const id = ++seq
      pending.set(id, { resolve, reject })
      ws.send(JSON.stringify({ id, method, params }))
    })
  }

  await send('Page.enable')
  await send('Runtime.enable')
  return {
    send,
    close() {
      try {
        ws.close()
      } catch {
        /* ignore */
      }
    }
  }
}

/** 在页面里求值；异常时抛错，方便脚本早失败 */
export async function evaluate(page, expression, { awaitPromise = false } = {}) {
  const result = await page.send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise,
    userGesture: true
  })
  if (result.exceptionDetails) {
    const detail = result.exceptionDetails.exception?.description || result.exceptionDetails.text
    throw new Error(`页面求值失败: ${detail}`)
  }
  return result.result?.value
}

/** 轮询直到表达式返回真值 */
export async function waitFor(page, expression, { timeoutMs = 15000, intervalMs = 200 } = {}) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      if (await evaluate(page, expression)) return true
    } catch {
      /* 页面导航中，重试 */
    }
    await sleep(intervalMs)
  }
  return false
}

export { sleep }
