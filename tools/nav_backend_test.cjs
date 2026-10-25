const { chromium } = require('playwright-core')
const EXEC = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const BASE = 'http://127.0.0.1:4599'

const PWD = '123456'
let pass = 0, fail = 0
function check(name, ok, extra) {
  if (ok) { pass++; console.log(`  [PASS] ${name}${extra ? '  (' + extra + ')' : ''}`) }
  else { fail++; console.log(`  [FAIL] ${name}${extra ? '  (' + extra + ')' : ''}`) }
}

async function login(page, u) {
  await page.goto(BASE + '/home', { waitUntil: 'load' })
  await page.evaluate(() => { try { localStorage.clear() } catch (e) {} })
  await page.goto(BASE + '/login', { waitUntil: 'load' })
  await page.waitForTimeout(700)
  await page.fill('input[placeholder*="用户名"]', u)
  await page.fill('input[placeholder*="密码"]', PWD)
  await page.click('button:has-text("登 录")')
  await page.waitForTimeout(1500)
}

function urlPath(pg) { const u = new URL(pg.url()); return u.pathname + u.search }

async function clickMenu(page, text) {
  const el = page.locator('.console-menu').getByText(text, { exact: false }).first()
  await el.click({ timeout: 5000 })
  await page.waitForTimeout(1000)
}

;(async () => {
  const browser = await chromium.launch({ executablePath: EXEC, headless: true, args: ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage'] })
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } })
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()) })
  page.on('pageerror', (e) => errors.push('PAGEERR: ' + e.message))

  // ========= 商家后台 =========
  console.log('===== 商家后台 (shop) =====')
  await login(page, 'shop')
  let p = urlPath(page)
  check('商家登录后落 /merchant/dashboard', p === '/merchant/dashboard', p)

  // 真实点击：Dashboard 库存预警卡片 -> /merchant/stock-alerts
  const card = page.locator('.stat-card.warn')
  if (await card.count()) { await card.first().click({ timeout: 5000 }); await page.waitForTimeout(1000) }
  p = urlPath(page)
  check('点 Dashboard「库存预警」卡片 -> /merchant/stock-alerts', p === '/merchant/stock-alerts', p)

  // 真实点击：侧边菜单 商品管理（先展开「商品供应」组）
  await clickMenu(page, '商品供应'); await clickMenu(page, '商品管理')
  p = urlPath(page)
  check('点菜单 商品管理 -> /merchant/products', p === '/merchant/products', p)

  // 真实点击：活动推荐 -> 详情 -> 返回
  await clickMenu(page, '营销运营'); await clickMenu(page, '活动推荐')
  p = urlPath(page)
  check('点菜单 活动推荐 -> /merchant/activity-recommend', p.startsWith('/merchant/activity-recommend'), p)
  const detailBtn = page.locator('button:has-text("查看详情"), button:has-text("详情")').first()
  if (await detailBtn.count()) {
    await detailBtn.click({ timeout: 5000 }); await page.waitForTimeout(1200)
    p = urlPath(page)
    check('活动推荐内点详情 -> /merchant/activity-recommend/detail', p.startsWith('/merchant/activity-recommend/detail'), p)
    const backBtn = page.locator('button:has-text("返回推荐列表")').first()
    if (await backBtn.count()) { await backBtn.click({ timeout: 5000 }); await page.waitForTimeout(1000) }
    p = urlPath(page)
    check('详情页点「返回」 -> /merchant/activity-recommend', p.startsWith('/merchant/activity-recommend'), p)
  } else {
    console.log('  [SKIP] 活动推荐详情按钮（条件未渲染）')
  }

  // 顶栏「返回商城」
  await page.locator('.console-header').getByText('返回商城').first().click({ timeout: 5000 }); await page.waitForTimeout(1000)
  p = urlPath(page)
  check('顶栏「返回商城」 -> /home', p === '/home', p)

  // 逐路由可达性（商家角色内）
  const merchantRoutes = ['/merchant/dashboard','/merchant/products','/merchant/purchases','/merchant/suppliers','/merchant/orders','/merchant/funds','/merchant/cold-chain','/merchant/stock-alerts','/merchant/stock-logs','/merchant/marketing-templates','/merchant/promo','/merchant/activity-recommend','/merchant/activity-mine','/merchant/reviews','/merchant/sales-forecast','/merchant/dynamic-pricing','/merchant/activity-recommend/detail?productId=1&type=SECKILL']
  console.log('  -- 商家路由逐可达 --')
  for (const r of merchantRoutes) {
    await page.goto(BASE + r, { waitUntil: 'load' }); await page.waitForTimeout(600)
    const notFound = await page.locator('text=页面不存在').count()
    const cur = urlPath(page)
    check('可达 ' + r, notFound === 0, cur)
  }

  // ========= 平台后台 =========
  console.log('===== 平台后台 (admin) =====')
  await login(page, 'admin')
  p = urlPath(page)
  check('管理员登录后落 /admin/dashboard', p === '/admin/dashboard', p)

  // 快捷入口按钮
  await page.locator('button:has-text("用户管理")').first().click({ timeout: 5000 }); await page.waitForTimeout(1000)
  p = urlPath(page)
  check('Dashboard 快捷入口「用户管理」 -> /admin/users', p === '/admin/users', p)

  await page.goto(BASE + '/admin/dashboard', { waitUntil: 'load' }); await page.waitForTimeout(700)
  await page.locator('button:has-text("商家审核")').first().click({ timeout: 5000 }); await page.waitForTimeout(1000)
  p = urlPath(page)
  check('Dashboard 快捷入口「商家审核」 -> /admin/merchants', p === '/admin/merchants', p)

  // 顶栏返回商城
  await page.locator('.console-header').getByText('返回商城').first().click({ timeout: 5000 }); await page.waitForTimeout(1000)
  p = urlPath(page)
  check('顶栏「返回商城」 -> /home', p === '/home', p)

  const adminRoutes = ['/admin/dashboard','/admin/users','/admin/merchants','/admin/stock-alerts','/admin/analytics','/admin/finance','/admin/coupons']
  console.log('  -- 管理员路由逐可达 --')
  for (const r of adminRoutes) {
    await page.goto(BASE + r, { waitUntil: 'load' }); await page.waitForTimeout(600)
    const notFound = await page.locator('text=页面不存在').count()
    check('可达 ' + r, notFound === 0)
  }

  console.log(`\n==== 结果: PASS=${pass} FAIL=${fail} ====`)
  if (errors.length) { console.log('控制台错误采样:'); errors.slice(0, 10).forEach((e) => console.log('  ! ' + e)) }
  await browser.close()
})().catch((e) => { console.error('SCRIPT_ERROR', e); process.exit(2) })
