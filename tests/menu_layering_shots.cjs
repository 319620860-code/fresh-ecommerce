/**
 * 菜单分层 + 页面溢出修复 最终验证截图
 * 桌面 1440x900 + 移动 390x844，覆盖：三端分层菜单（分组自动展开）+ 修复后代表页面
 * 运行：NODE_PATH=C:/Users/asus/.workbuddy/binaries/node/workspace/node_modules node tests/menu_layering_shots.cjs
 */
const { chromium } = require('playwright-core')
const fs = require('fs')

// 防止沙箱 HTTP 代理劫持 localhost
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) {
  delete process.env[k]
}

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/menu-layering'
fs.mkdirSync(OUT, { recursive: true })

const summary = { steps: [], consoleErrors: [] }

async function login(page, username, land) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', username)
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL(land, { timeout: 15000 })
  summary.steps.push(`login ${username} OK`)
}

async function shot(page, name, note) {
  await page.waitForTimeout(700)
  await page.screenshot({ path: `${OUT}/${name}.png` })
  summary.steps.push(`${name} <- ${note}`)
}

async function main() {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  })

  // ============ 桌面端 1440x900：商家端 ============
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  page.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => summary.consoleErrors.push(String(e)))

  await login(page, 'shop', '**/merchant/**')

  // 1. 商品管理：路由进入后「商品供应」分组应自动展开（activeGroup watcher -> menu.open）
  await page.goto(BASE + '/merchant/products', { waitUntil: 'networkidle' })
  await page.waitForTimeout(600)
  const goodsOpen = await page.locator('.el-menu .el-sub-menu.is-opened').count()
  summary.steps.push(`shop products: opened sub-menus = ${goodsOpen}`)
  await shot(page, '01-shop-products-group-open', '商家端-商品供应分组展开')

  // 2. 活动推荐（修复后 0 溢出）：营销运营分组展开 + 页面完整
  await page.goto(BASE + '/merchant/activity-recommend', { waitUntil: 'networkidle' })
  await page.waitForTimeout(900)
  await shot(page, '02-shop-activity-recommend', '商家端-活动推荐（溢出已归零）')

  // 3. 经营概览（页签化 + 0 溢出）
  await page.goto(BASE + '/merchant/dashboard', { waitUntil: 'networkidle' })
  await page.waitForTimeout(900)
  await shot(page, '03-shop-dashboard', '商家端-经营概览（三页签，0 溢出）')

  // 4. 营销模板（分页 + 0 溢出）
  await page.goto(BASE + '/merchant/marketing-templates', { waitUntil: 'networkidle' })
  await page.waitForTimeout(900)
  await shot(page, '04-shop-marketing-templates', '商家端-营销模板（右下角分页）')

  // 5. 库存流水（flex-fill + max-height=100%）
  await page.goto(BASE + '/merchant/stock-logs', { waitUntil: 'networkidle' })
  await page.waitForTimeout(700)
  await shot(page, '05-shop-stock-logs', '商家端-库存流水（表内滚动+分页常驻）')

  await page.close()

  // ============ 桌面端：管理端 ============
  const ap = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  ap.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push(m.text()) })
  ap.on('pageerror', (e) => summary.consoleErrors.push(String(e)))

  await login(ap, 'admin', '**/admin/**')

  // 6. 用户管理：「用户与商家」分组展开
  await ap.goto(BASE + '/admin/users', { waitUntil: 'networkidle' })
  await ap.waitForTimeout(600)
  const adminOpen = await ap.locator('.el-menu .el-sub-menu.is-opened').count()
  summary.steps.push(`admin users: opened sub-menus = ${adminOpen}`)
  await shot(ap, '06-admin-users-group-open', '管理端-用户与商家分组展开')

  // 7. 数据分析（页签化 + 0 溢出）
  await ap.goto(BASE + '/admin/analytics', { waitUntil: 'networkidle' })
  await ap.waitForTimeout(900)
  await shot(ap, '07-admin-analytics', '管理端-数据分析（两页签，0 溢出）')

  await ap.close()

  // ============ 桌面端：用户端商城 ============
  const up = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  up.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push(m.text()) })
  up.on('pageerror', (e) => summary.consoleErrors.push(String(e)))

  await login(up, 'user', '**/home')

  // 8. 商城首页：5 个一级菜单（秒杀/预售已合并为「限时促销」子菜单）
  await shot(up, '08-user-home-menu', '用户端-分层后菜单（限时促销含两个子项）')

  // 9. 展开「限时促销」子菜单
  await up.locator('.el-menu .el-sub-menu__title', { hasText: '限时促销' }).first().click()
  await up.waitForTimeout(400)
  await shot(up, '09-user-promotion-submenu', '用户端-限时促销子菜单展开')

  await up.close()

  // ============ 移动端 390x844：商家端折叠图标栏 + 浮层子菜单 ============
  const mp = await browser.newPage({ viewport: { width: 390, height: 844 } })
  mp.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push('[mobile] ' + m.text()) })
  mp.on('pageerror', (e) => summary.consoleErrors.push('[mobile] ' + String(e)))

  await login(mp, 'shop', '**/merchant/**')

  // 10. 移动端：侧栏折叠为图标栏（:collapse=isMobile）
  await mp.goto(BASE + '/merchant/products', { waitUntil: 'networkidle' })
  await mp.waitForTimeout(700)
  const asideWidth = await mp.locator('.console-aside').evaluate((el) => getComputedStyle(el).width)
  summary.steps.push(`mobile aside width = ${asideWidth}`)
  await shot(mp, '10-mobile-shop-collapsed', '移动端-图标栏（64px）')

  // 11. 点击分组图标 → 浮层子菜单
  await mp.locator('.console-aside .el-sub-menu__title').first().click()
  await mp.waitForTimeout(500)
  await shot(mp, '11-mobile-shop-submenu-popup', '移动端-分组浮层子菜单')

  await mp.close()
  await browser.close()

  console.log(JSON.stringify(summary, null, 2))
  if (summary.consoleErrors.length) {
    console.error(`CONSOLE ERRORS: ${summary.consoleErrors.length}`)
    process.exitCode = 1
  }
}

main().catch((e) => { console.error(e); process.exit(1) })
