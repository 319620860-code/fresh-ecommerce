const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = path.resolve(__dirname, '../docs/ui-audit/activity-split')
fs.mkdirSync(OUT, { recursive: true })
process.env.NO_PROXY = 'localhost,127.0.0.1'
process.env.no_proxy = 'localhost,127.0.0.1'
const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe'

async function waitCount(page, sel, timeout = 30000) {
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
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => consoleErrors.push('PAGEERROR: ' + e.message))

  // 登录
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('.submit-btn')
  await page.waitForTimeout(1500)

  // ===== 1. 侧边栏：限高 + 子菜单层级 =====
  await page.goto(`${BASE}/merchant/activity-recommend`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.rec-list', { timeout: 15000 })

  const sidebar = await page.evaluate(() => {
    const aside = document.querySelector('.console-aside')
    const menu = document.querySelector('.console-menu')
    const sub = document.querySelector('.el-sub-menu')
    const subItems = [...document.querySelectorAll('.el-sub-menu .el-menu-item')].map((li) => ({
      txt: li.textContent.trim(),
      pad: getComputedStyle(li).paddingLeft,
      fontSize: getComputedStyle(li).fontSize
    }))
    const mainItem = document.querySelector('.console-menu > .el-menu-item')
    return {
      asideH: Math.round(aside.getBoundingClientRect().height),
      menuScrollable: menu.scrollHeight > menu.clientHeight,
      subExpanded: !!sub && sub.getBoundingClientRect().height > 50,
      subItems,
      mainItemPad: mainItem ? getComputedStyle(mainItem).paddingLeft : null,
      viewportH: window.innerHeight,
      bodyScrollH: document.body.scrollHeight
    }
  })
  await page.locator('.console-aside').screenshot({ path: `${OUT}/04-sidebar.png` })

  // ===== 2. 推荐页紧凑列表 =====
  const seckillRows = await waitCount(page, '#pane-seckill .rec-row.is-seckill')
  await page.click('.el-tabs__item:has-text("预售")')
  await page.waitForTimeout(700)
  const presaleRows = await waitCount(page, '#pane-presale .rec-row.is-presale')
  const kpiCount = await page.locator('.engine-row .kpi').count()
  await page.click('.el-tabs__item:has-text("秒杀")')
  await page.waitForTimeout(600)
  await page.screenshot({ path: `${OUT}/01-recommend-list.png`, fullPage: true })
  await page.locator('#pane-seckill .rec-row.is-seckill').first().screenshot({ path: `${OUT}/02-rec-row.png` })

  // ===== 3. 详情页：点击「查看详情」跳转，内容对应所选卡片 =====
  const firstName = await page.locator('#pane-seckill .rec-row.is-seckill .nm').first().textContent()
  await page.locator('#pane-seckill .rec-row.is-seckill button:has-text("查看详情")').first().click()
  await page.waitForURL('**/activity-recommend/detail**', { timeout: 10000 })
  await page.waitForSelector('.detail-card', { timeout: 15000 })
  const detailName = await page.locator('.detail-name').textContent()
  const metricCount = await page.locator('.metrics-grid .metric').count()
  const formFields = await page.locator('.detail-form .el-input-number, .detail-form .el-date-editor').count()
  const hasAdoptBtn = await page.locator('.detail-actions button:has-text("采纳并上架")').count()
  await page.screenshot({ path: `${OUT}/03-recommend-detail.png`, fullPage: true })

  // 返回列表
  await page.locator('.detail-head button').first().click()
  await page.waitForURL('**/activity-recommend', { timeout: 10000 })

  // ===== 4. 我的活动：分页 =====
  await page.goto(`${BASE}/merchant/activity-mine`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.mine-table', { timeout: 15000 })
  await page.waitForTimeout(500)
  const pagerVisible = await page.locator('.pager .el-pagination').count()
  const pagerTotalText = await page.locator('.pager .el-pagination__total').textContent().catch(() => '')
  const firstPageFirstRow = await page.locator('.mine-table .el-table__row').first().textContent()
  // 切到第 2 页
  await page.locator('.pager .el-pager .number').nth(1).click()
  await page.waitForTimeout(500)
  const page2FirstRow = await page.locator('.mine-table .el-table__row').first().textContent()
  const page2Active = await page.locator('.pager .el-pager .number.is-active').textContent().catch(() => '')
  await page.screenshot({ path: `${OUT}/05-mine-page2.png`, fullPage: true })

  const result = {
    sidebar,
    seckillRows, presaleRows, kpiCount,
    detail: { firstName: (firstName || '').trim(), detailName: (detailName || '').trim(), match: (firstName || '').trim() === (detailName || '').trim(), metricCount, formFields, hasAdoptBtn },
    pagination: { pagerVisible, pagerTotalText, firstPageFirstRow: (firstPageFirstRow || '').slice(0, 20), page2FirstRow: (page2FirstRow || '').slice(0, 20), page2Active: (page2Active || '').trim(), switched: (firstPageFirstRow || '') !== (page2FirstRow || '') },
    consoleErrors
  }
  console.log(JSON.stringify(result, null, 2))
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify(result, null, 2))
  await browser.close()
})().catch((e) => {
  console.error('FATAL', e)
  process.exit(1)
})
