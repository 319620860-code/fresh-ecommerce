/**
 * P0 UI 验收：订单退款进度卡片 / 个人中心积分明细 / 支付方式弹窗。
 * 登录走 API（登录页有验证码），token 注入 localStorage 后走 UI。
 * 用法：node tests/p0_ui_verify.cjs [baseUrl]
 * 输出：docs/ui-audit/p0-v1/*.png + result.json
 */
const { chromium } = require('playwright-core')
const fs = require('fs')
const http = require('http')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3197'
const OUT = 'docs/ui-audit/p0-v1'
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
        headers: Object.assign({ 'Content-Type': 'application/json' },
          data ? { 'Content-Length': Buffer.byteLength(data) } : {},
          token ? { Authorization: 'Bearer ' + token } : {}) },
      (res) => {
        let buf = ''
        res.on('data', (c) => (buf += c))
        res.on('end', () => { try { resolve(JSON.parse(buf)) } catch (e) { reject(new Error('bad json: ' + buf.slice(0, 120))) } })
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
  const login = await req('POST', '/api/auth/login', { username: 'user', password: '123456' })
  const token = login?.data?.token
  const user = login?.data?.user
  step('API 登录', !!token)
  if (!token) throw new Error('login failed')

  const orders = await req('GET', '/api/orders?size=20', null, token)
  const recs = orders?.data?.records || orders?.data?.list || []
  const refunded = recs.find((o) => (o.refundStatus || 'NONE') !== 'NONE' && o.refundNo)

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
  page.on('console', (m) => { if (m.type() === 'error') result.consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => result.consoleErrors.push('PAGEERROR: ' + e.message))

  // 1) 订单退款进度
  if (refunded) {
    await page.goto(`${BASE}/order/${refunded.orderNo}`, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1200)
    const card = page.locator('text=退款进度')
    const has = (await card.count()) > 0
    step('订单页出现退款进度卡片', has, refunded.orderNo)
    if (has) {
      await card.first().scrollIntoViewIfNeeded()
      await page.waitForTimeout(300)
      await page.screenshot({ path: `${OUT}/01-refund-progress.png`, fullPage: true })
    }
  } else {
    step('订单页出现退款进度卡片', true, 'SKIP: 无带退款单的订单')
  }

  // 2) 个人中心：积分明细
  await page.goto(`${BASE}/profile`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const pointsBtn = page.locator('button:has-text("积分明细")')
  step('个人中心出现「积分明细」入口', (await pointsBtn.count()) > 0)
  if (await pointsBtn.count()) {
    await pointsBtn.first().click()
    await page.waitForTimeout(1000)
    const rows = page.locator('.points-row')
    const empty = page.locator('.points-empty')
    step('积分明细弹窗展示流水', (await rows.count()) > 0 || (await empty.count()) > 0,
      `rows=${await rows.count()}`)
    await page.screenshot({ path: `${OUT}/02-points-ledger.png` })
    await page.keyboard.press('Escape')
    await page.waitForTimeout(400)
  }

  // 3) 支付方式
  const payBtn = page.locator('button:has-text("支付方式")')
  step('个人中心出现「支付方式」入口', (await payBtn.count()) > 0)
  if (await payBtn.count()) {
    await payBtn.first().click()
    await page.waitForTimeout(1000)
    const rows = page.locator('.pay-row')
    step('支付方式弹窗展示渠道', (await rows.count()) >= 4, `rows=${await rows.count()}`)
    await page.screenshot({ path: `${OUT}/03-pay-settings.png` })
    await page.click('.el-dialog__footer button:has-text("保存")')
    await page.waitForTimeout(1000)
    const payDialog = page.locator('.el-dialog', { has: page.locator('.pay-row') })
    const dialogGone = !(await payDialog.isVisible())
    step('保存后弹窗关闭', dialogGone)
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
