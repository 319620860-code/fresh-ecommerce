const { chromium } = require('playwright-core')
const fs = require('fs')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/activity-manage-v1'
fs.mkdirSync(OUT, { recursive: true })

// 禁用沙箱代理，直连本机后端
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'NO_PROXY', 'no_proxy']) {
  process.env[k] = ''
}
const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe'

const result = { steps: [], consoleErrors: [] }

async function shot(page, name) {
  await page.screenshot({ path: `${OUT}/${name}.png`, fullPage: true })
}

;(async () => {
  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  page.on('console', (m) => {
    if (m.type() === 'error') result.consoleErrors.push(m.text())
  })
  page.on('pageerror', (e) => result.consoleErrors.push('PAGEERROR: ' + e.message))

  // 1) 商家登录
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('.submit-btn')
  await page.waitForTimeout(1200)
  result.steps.push('merchant-login-ok')

  // 2) 进入活动管理页
  await page.goto(`${BASE}/merchant/activity-manage`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.rec-card', { timeout: 15000 })
  // 推荐接口内含销量预测模型训练，首调较慢，必须等推荐项真正渲染再计数
  await page.waitForSelector('#pane-seckill .rec-item', { timeout: 25000 })
  const seckillCount = await page.locator('#pane-seckill .rec-item').count()
  // 切到预售页签以渲染预售推荐，再计数
  await page.locator('.el-tabs__header .el-tabs__item:has-text("预售推荐")').click()
  await page.waitForSelector('#pane-presale .rec-item', { timeout: 15000 })
  const presaleCount = await page.locator('#pane-presale .rec-item').count()
  // 切回秒杀页签准备采纳
  await page.locator('.el-tabs__header .el-tabs__item:has-text("秒杀推荐")').click()
  await page.waitForTimeout(300)
  result.seckillRecommendations = seckillCount
  result.presaleRecommendations = presaleCount
  result.steps.push(`recommendations-rendered(seckill=${seckillCount},presale=${presaleCount})`)
  await shot(page, '01-recommendations')

  // 3) 推荐卡价格可编辑 + 理由展示
  if (seckillCount > 0) {
    const firstRec = page.locator('#pane-seckill .rec-item').first()
    const priceInput = firstRec.locator('.rec-form .rf-field').first().locator('input')
    const val = await priceInput.inputValue()
    result.firstSeckillSuggestedPrice = val
    result.priceInputEditable = val.length > 0
    const reasons = await firstRec.locator('.reason-tag').count()
    result.firstSeckillReasons = reasons
    result.steps.push(`seckill-card-editable(price=${val},reasons=${reasons})`)
  }

  // 4) 采纳第一个秒杀推荐 → 我的活动增加 + 前台同步
  let adoptedProduct = null
  if (seckillCount > 0) {
    adoptedProduct = (await page.locator('#pane-seckill .rec-item').first().locator('.rec-name').innerText()).trim()
    const before = await page.locator('.mine-card .el-table__row').count()
    await page.locator('#pane-seckill .rec-item').first().locator('button:has-text("采纳推荐")').click()
    await page.waitForSelector('.el-message--success', { timeout: 10000 })
    await page.waitForTimeout(800)
    const after = await page.locator('.mine-card .el-table__row').count()
    result.activityTableBefore = before
    result.activityTableAfter = after
    result.adoptIncreasedList = after >= before + 1
    result.steps.push(`adopt-seckill(before=${before},after=${after},product=${adoptedProduct})`)
    await shot(page, '02-after-adopt')
  }

  // 5) 公开促销页同步展示（核心：商家采纳后前台可见）
  if (adoptedProduct) {
    await page.goto(`${BASE}/promotion`, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1500)
    const visible = await page.locator(`text=${adoptedProduct}`).count()
    result.promotionPageShowsAdopted = visible > 0
    result.steps.push(`promotion-page-shows-adopted(${visible})`)
    await shot(page, '03-promotion-page')
  }

  // 6) 编辑第一个活动（改价保存）
  await page.goto(`${BASE}/merchant/activity-manage`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.mine-card .el-table__row', { timeout: 10000 })
  const rows = await page.locator('.mine-card .el-table__row').count()
  if (rows > 0) {
    await page.locator('.mine-card .el-table__row').first().locator('button:has-text("编辑")').click()
    await page.waitForSelector('.el-dialog', { timeout: 5000 })
    const priceInput = page.locator('.el-dialog .el-input-number input').first()
    const cur = await priceInput.inputValue()
    await priceInput.fill(String(Number(cur) + 1))
    await page.locator('.el-dialog button:has-text("保存")').click()
    await page.waitForSelector('.el-message--success', { timeout: 8000 })
    result.editSaved = true
    result.steps.push('edit-activity-saved')
  }

  result.consoleErrorCount = result.consoleErrors.length
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify(result, null, 2))
  console.log(JSON.stringify(result, null, 2))
  await browser.close()
})().catch((e) => {
  console.error('VERIFY_FAILED', e)
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify({ error: String(e), steps: result.steps, consoleErrors: result.consoleErrors }, null, 2))
  process.exit(1)
})
