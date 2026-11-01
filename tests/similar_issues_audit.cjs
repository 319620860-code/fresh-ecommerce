const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = path.resolve(__dirname, '../docs/ui-audit/similar-issues')
fs.mkdirSync(OUT, { recursive: true })
process.env.NO_PROXY = 'localhost,127.0.0.1'
process.env.no_proxy = 'localhost,127.0.0.1'
const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe'

async function login(page, username) {
  // 清掉上一个账号的会话，否则已登录状态下 /login 会被路由守卫重定向到 /home
  await page.evaluate(() => { try { localStorage.clear() } catch (e) {} })
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  try {
    await page.waitForSelector('input[placeholder^="用户名"]', { timeout: 30000 })
  } catch (e) {
    const dump = await page.evaluate(() => ({
      url: location.href,
      inputs: [...document.querySelectorAll('input')].map((i) => i.placeholder || i.type).slice(0, 8),
      appLen: document.getElementById('app')?.innerHTML?.length || 0,
      bodyText: document.body.innerText.slice(0, 150)
    })).catch(() => null)
    console.error('LOGIN-DUMP', JSON.stringify(dump))
    throw e
  }
  await page.fill('input[placeholder^="用户名"]', username)
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('.submit-btn')
  await page.waitForTimeout(2000)
}

;(async () => {
  const consoleErrors = []
  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => consoleErrors.push('PAGEERROR: ' + e.message))

  // ===== 1. 管理端布局：限高 + 侧栏不被撑长 =====
  await login(page, 'admin')
  await page.goto(`${BASE}/admin/users`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.console-main', { timeout: 15000 })
  await page.waitForTimeout(600)

  const adminLayout = await page.evaluate(() => {
    const aside = document.querySelector('.console-aside')
    const main = document.querySelector('.console-main')
    const menu = document.querySelector('.console-menu')
    const menuItems = document.querySelectorAll('.console-menu > .el-menu-item').length
    return {
      asideH: Math.round(aside.getBoundingClientRect().height),
      bodyScrollH: document.body.scrollHeight,
      viewportH: window.innerHeight,
      mainScrollable: main.scrollHeight > main.clientHeight,
      menuItems,
      menuScrollable: menu.scrollHeight > menu.clientHeight
    }
  })
  await page.locator('.console-aside').screenshot({ path: `${OUT}/01-admin-sidebar.png` })
  await page.screenshot({ path: `${OUT}/02-admin-users.png` })

  // ===== 2. 商家端供应商档案：分页 =====
  await login(page, 'shop')
  await page.goto(`${BASE}/merchant/suppliers`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.merchant-suppliers .el-table', { timeout: 15000 })
  await page.waitForTimeout(600)

  const pagerVisible = await page.locator('.merchant-suppliers .pager .el-pagination').count()
  const totalText = pagerVisible ? (await page.locator('.merchant-suppliers .pager .el-pagination__total').textContent()) : ''
  const visibleRows = await page.locator('.merchant-suppliers .el-table__row').count()
  await page.screenshot({ path: `${OUT}/03-suppliers.png`, fullPage: true })

  // 制造更多供应商数据验证分页切换（若当前不足一页则跳过切页）
  let switched = 'skipped(rows<=pageSize)'
  if (pagerVisible) {
    const pager = page.locator('.merchant-suppliers .pager .el-pager .number')
    const n = await pager.count()
    if (n >= 2) {
      const firstBefore = await page.locator('.merchant-suppliers .el-table__row').first().textContent()
      await pager.nth(1).click()
      await page.waitForTimeout(400)
      const firstAfter = await page.locator('.merchant-suppliers .el-table__row').first().textContent()
      switched = (firstBefore || '') !== (firstAfter || '') ? 'ok(data changed)' : 'FAIL(same data)'
      await page.screenshot({ path: `${OUT}/04-suppliers-page2.png`, fullPage: true })
    }
  }

  const result = { adminLayout, suppliers: { pagerVisible, totalText, visibleRows, switched }, consoleErrors }
  console.log(JSON.stringify(result, null, 2))
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify(result, null, 2))
  await browser.close()
})().catch((e) => { console.error('FATAL', e); process.exit(1) })
