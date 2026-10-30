/**
 * 菜谱推荐 UI 验收：订单页「菜谱灵感」卡片、缺料一键加购、AI 对话框「今晚吃什么」联动。
 * 用法：node tests/p1_recipes_ui_verify.cjs [baseUrl]
 * 输出：docs/ui-audit/p1-recipes-v1/*.png + result.json
 */
const { chromium } = require('playwright-core')
const fs = require('fs')
const http = require('http')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3197'
const OUT = 'docs/ui-audit/p1-recipes-v1'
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
  const orders = await req('GET', '/api/orders?size=20', null, token)
  const recs = orders?.data?.records || orders?.data?.list || []
  const target = recs.find((o) => (o.items || []).length > 0)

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

  // 1) 订单页菜谱卡片
  step('取到带商品的订单', !!target, target ? target.orderNo : 'none')
  if (target) {
    await page.goto(`${BASE}/order/${target.orderNo}`, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1500)
    const card = page.locator('text=菜谱灵感')
    const hasCard = (await card.count()) > 0
    step('订单页出现「菜谱灵感」卡片', hasCard)
    if (hasCard) {
      const recipes = await page.locator('.recipe-card').count()
      step('菜谱卡片渲染', recipes > 0, `recipes=${recipes}`)
      const buyable = page.locator('.chip.missing.buyable').first()
      const hasBuyable = (await buyable.count()) > 0
      step('缺料可加购标签存在', hasBuyable)
      if (hasBuyable) {
        await buyable.scrollIntoViewIfNeeded()
        await buyable.click()
        await page.waitForTimeout(1000)
        const toast = await page.locator('.el-message').allTextContents()
        step('点击缺料触发加购提示', toast.some((t) => t.includes('已加购')), toast.join('|'))
      }
      await card.first().scrollIntoViewIfNeeded()
      await page.waitForTimeout(300)
      await page.screenshot({ path: `${OUT}/01-order-recipes.png`, fullPage: true })
    }
  }

  // 2) 商品页 AI「今晚吃什么」
  await page.goto(`${BASE}/product/7`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  await page.locator('button:has-text("问问 AI")').first().click()
  await page.waitForSelector('.ai-chat', { timeout: 5000 })
  const chip = page.locator('.ai-suggestions .el-tag:has-text("今晚吃什么")')
  const hasChip = (await chip.count()) > 0
  step('AI 建议含「今晚吃什么」', hasChip)
  if (hasChip) {
    await chip.first().click()
    await page.waitForTimeout(1500)
    const bubbles = await page.locator('.ai-msg.ai .ai-bubble').allTextContents()
    step('AI 返回菜谱推荐', bubbles.some((t) => t.includes('推荐')), bubbles.slice(-1)[0]?.slice(0, 60))
    await page.screenshot({ path: `${OUT}/02-ai-recipe.png` })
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
