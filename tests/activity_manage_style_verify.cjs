const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = path.resolve(__dirname, '../docs/ui-audit/activity-manage-style')
fs.mkdirSync(OUT, { recursive: true })
process.env.NO_PROXY = 'localhost,127.0.0.1'
process.env.no_proxy = 'localhost,127.0.0.1'

const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe'

async function waitRecCount(page, sel, timeout = 30000) {
  const start = Date.now()
  while (Date.now() - start < timeout) {
    const n = await page.locator(sel).count()
    if (n > 0) return n
    await page.waitForTimeout(500)
  }
  return 0
}

;(async () => {
  const consoleErrors = []
  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => consoleErrors.push('PAGEERROR: ' + e.message))

  // 登录商家
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '938522')
  await page.click('.submit-btn')
  await page.waitForTimeout(1500)

  // 进入活动管理页
  await page.goto(`${BASE}/merchant/activity-manage`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.rec-grid', { timeout: 15000 })

  // 等待推荐接口（含预测模型训练）渲染
  const seckillCount = await waitRecCount(page, '#pane-seckill .rec-item.is-seckill')
  // 切到预售 tab 再数
  await page.click('.el-tabs__item:has-text("预售")')
  await page.waitForTimeout(800)
  const presaleCount = await waitRecCount(page, '#pane-presale .rec-item.is-presale')

  // KPI 卡 / 类型色条 / 价格行 校验
  const kpiCount = await page.locator('.engine-row .kpi').count()
  const ribbonCount = await page.locator('.type-ribbon').count()
  const priceLineCount = await page.locator('.price-line').count()
  const mineRows = await page.locator('.mine-table .el-table__row').count()

  // 截图：秒杀 tab（先切回）
  await page.click('.el-tabs__item:has-text("秒杀")')
  await page.waitForTimeout(600)
  await page.screenshot({ path: `${OUT}/01-activity-full.png`, fullPage: true })
  await page.locator('#pane-seckill .rec-item.is-seckill').first().screenshot({ path: `${OUT}/02-rec-card.png` })
  await page.locator('.engine-row').screenshot({ path: `${OUT}/03-engine-kpi.png` })

  // 采纳首条秒杀
  const before = mineRows
  await page.locator('#pane-seckill .rec-item.is-seckill .el-button:has-text("采纳推荐")').first().click()
  await page.waitForTimeout(800)
  await page.click('.el-message-box__btns .el-button--primary').catch(() => {})
  await page.waitForTimeout(1500)
  const after = await page.locator('.mine-table .el-table__row').count()

  const result = {
    seckillCount, presaleCount, kpiCount, ribbonCount, priceLineCount,
    mineRowsBefore: before, mineRowsAfter: after,
    consoleErrors
  }
  console.log(JSON.stringify(result, null, 2))
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify(result, null, 2))
  await browser.close()
})().catch((e) => {
  console.error('FATAL', e)
  process.exit(1)
})
