/**
 * 新功能 UI 验收：订单保鲜建议卡片 + 商品页 AI 问答弹窗。
 * 登录走 API（登录页有图形验证码），把 token/user 注入 localStorage 后再走 UI。
 * 用法：node tests/ai_storage_ui_verify.cjs [baseUrl]
 * 输出：docs/ui-audit/ai-storage-v1/*.png + result.json
 */
const { chromium } = require('playwright-core')
const fs = require('fs')
const http = require('http')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3197'
const OUT = 'docs/ui-audit/ai-storage-v1'
fs.mkdirSync(OUT, { recursive: true })

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'NO_PROXY', 'no_proxy']) {
  process.env[k] = ''
}
const CHROME = process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'

function req(method, path, body, token) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null
    const u = new URL(BASE + path)
    const r = http.request(
      { hostname: u.hostname, port: u.port, path: u.pathname + u.search, method,
        headers: Object.assign({ 'Content-Type': 'application/json' }, data ? { 'Content-Length': Buffer.byteLength(data) } : {}, token ? { Authorization: 'Bearer ' + token } : {}) },
      (res) => {
        let buf = ''
        res.on('data', (c) => (buf += c))
        res.on('end', () => { try { resolve(JSON.parse(buf)) } catch (e) { reject(new Error('bad json: ' + buf.slice(0, 200))) } })
      }
    )
    r.on('error', reject)
    if (data) r.write(data)
    r.end()
  })
}

const result = { steps: [], consoleErrors: [] }
const step = (name, ok, detail) => {
  result.steps.push({ name, ok, detail })
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' — ' + detail : ''}`)
}

;(async () => {
  // 1) API 登录
  const login = await req('POST', '/api/auth/login', { username: 'user', password: '123456' })
  const token = login?.data?.token
  const user = login?.data?.user
  step('API 登录', !!token, token ? 'ok' : JSON.stringify(login).slice(0, 120))
  if (!token) throw new Error('login failed')

  const orders = await req('GET', '/api/orders?size=10', null, token)
  const recs = orders?.data?.records || orders?.data?.list || []
  const target =
    recs.find((o) => ['PAID', 'SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status)) || recs[0]
  step('取到可展示的订单', !!target, target ? `${target.orderNo} ${target.status}` : 'none')

  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  await ctx.addInitScript(
    ([t, u]) => {
      localStorage.setItem('fresh_token', t)
      localStorage.setItem('fresh_user', JSON.stringify(u))
    },
    [token, user]
  )
  const page = await ctx.newPage()
  page.on('console', (m) => {
    if (m.type() === 'error') result.consoleErrors.push(m.text())
  })
  page.on('pageerror', (e) => result.consoleErrors.push('PAGEERROR: ' + e.message))

  // 2) 商品页 AI 问答
  await page.goto(`${BASE}/product/3`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  const aiBtn = page.locator('button:has-text("问问 AI")')
  step('商品页出现「问问 AI」按钮', (await aiBtn.count()) > 0)
  await aiBtn.first().click()
  await page.waitForSelector('.ai-chat', { timeout: 5000 })
  await page.screenshot({ path: `${OUT}/01-ai-dialog-open.png` })
  await page.fill('.ai-ask-row input', '这个怎么保存？')
  await page.click('.ai-ask-row button:has-text("发送")')
  await page.waitForTimeout(1500)
  const bubbles = await page.locator('.ai-msg.ai .ai-bubble').allTextContents()
  const answered = bubbles.some((t) => t.includes('保质期'))
  step('AI 返回保鲜答案', answered, bubbles.slice(-1)[0]?.slice(0, 60))
  await page.screenshot({ path: `${OUT}/02-ai-dialog-answer.png` })

  // 3) 订单详情保鲜卡片
  if (target) {
    await page.goto(`${BASE}/order/${target.orderNo}`, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1200)
    const storageCard = page.locator('text=保鲜与食用建议')
    const hasCard = (await storageCard.count()) > 0
    step('订单页出现保鲜与食用建议', hasCard, target.orderNo)
    if (hasCard) {
      await storageCard.first().scrollIntoViewIfNeeded()
      await page.waitForTimeout(400)
      await page.screenshot({ path: `${OUT}/03-order-storage-advice.png`, fullPage: true })
    }
  }

  step('无前端控制台错误', result.consoleErrors.length === 0, result.consoleErrors.slice(0, 3).join(' | '))
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify(result, null, 2))
  await browser.close()
  const failed = result.steps.filter((s) => !s.ok).length
  console.log(`\nSUMMARY: ${result.steps.length - failed}/${result.steps.length} PASS, consoleErrors=${result.consoleErrors.length}`)
  process.exit(failed ? 1 : 0)
})().catch((e) => {
  console.error('FATAL', e)
  process.exit(2)
})
