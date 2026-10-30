/**
 * P2 UI 验收：个人中心签到 / 电子会员卡弹窗 / 扫码购页。
 * 用法：node tests/p2_member_scan_ui_verify.cjs [baseUrl]
 * 输出：docs/ui-audit/p2-member-v1/*.png + result.json
 */
const { chromium } = require('playwright-core')
const fs = require('fs')
const http = require('http')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3197'
const OUT = 'docs/ui-audit/p2-member-v1'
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
        res.on('end', () => { try { resolve(JSON.parse(buf)) } catch (e) { reject(new Error('bad json')) } })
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

  // 1) 个人中心：签到 + 会员卡
  await page.goto(`${BASE}/profile`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const checkinBtn = page.locator('.mc-actions button').first()
  const checkinText = (await checkinBtn.count()) ? await checkinBtn.innerText() : ''
  step('会员卡区出现签到按钮', (await checkinBtn.count()) > 0, checkinText)
  if (checkinText.includes('每日签到')) {
    await checkinBtn.click()
    await page.waitForTimeout(1000)
    const toast = await page.locator('.el-message').allTextContents()
    step('签到成功提示', toast.some((t) => t.includes('签到成功')), toast.join('|'))
  } else {
    step('签到成功提示', checkinText.includes('已签到'), 'SKIP: 今日已签到')
  }

  const cardBtn = page.locator('.mc-actions button:has-text("会员卡")')
  step('出现会员卡入口', (await cardBtn.count()) > 0)
  if (await cardBtn.count()) {
    await cardBtn.first().click()
    await page.waitForTimeout(1000)
    const no = await page.locator('.mcard-no').innerText()
    step('会员号渲染（11 位 69 开头）', /^69\d{9}$/.test(no.trim()), no)
    const bars = await page.locator('.mcard-bar').count()
    step('条码条纹渲染', bars >= 10, `bars=${bars}`)
    await page.waitForTimeout(300)
    await page.screenshot({ path: `${OUT}/01-member-card.png` })
    await page.keyboard.press('Escape')
    await page.waitForTimeout(400)
  }

  // 2) 扫码购页
  await page.goto(`${BASE}/scan`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(600)
  await page.click('button:has-text("示例条码")')
  await page.waitForTimeout(300)
  await page.click('button:has-text("查询")')
  await page.waitForTimeout(1200)
  const name = page.locator('.result-name')
  step('扫码结果展示商品', (await name.count()) > 0, (await name.count()) ? await name.innerText() : 'none')
  await page.screenshot({ path: `${OUT}/02-scan-result.png` })
  await page.click('button:has-text("加入购物车")')
  await page.waitForTimeout(900)
  const toast2 = await page.locator('.el-message').allTextContents()
  step('扫码加购成功', toast2.some((t) => t.includes('已加入购物车')), toast2.join('|'))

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
