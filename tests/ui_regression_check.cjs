// 交互回归：领券 / 加购 / 结算页操作，确认美化未破坏行为
const { chromium } = require('playwright-core')
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const BASE = 'http://localhost:8081'

;(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'user')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)

  // 1) 个人中心：领券
  await page.goto(BASE + '/profile', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const before = await page.locator('.ticket.mine').count()
  const claimBtn = page.locator('.ticket .tk-action button:not(.is-disabled)').first()
  const canClaim = await claimBtn.count()
  if (canClaim) {
    await claimBtn.click()
    await page.waitForTimeout(1600)
  }
  const after = await page.locator('.ticket.mine').count()
  console.log(`领券：可领按钮=${canClaim} 券包 ${before} -> ${after}`)

  // 2) 商品列表：进入详情加购
  await page.goto(BASE + '/products', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await page.locator('.product-card').first().click()
  await page.waitForTimeout(1200)
  const addBtn = page.locator('button:has-text("加入购物车")').first()
  if (await addBtn.count()) {
    await addBtn.click()
    await page.waitForTimeout(1200)
    console.log('加购：已点击')
  }

  // 3) 购物车：全选 + 结算
  await page.goto(BASE + '/cart', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const rows = await page.locator('.el-table__row').count()
  const fre = await page.locator('.free-freight').count()
  console.log(`购物车：行数=${rows} 免运费进度条=${fre}`)

  // 4) 详情页主图是否在容器内（尺寸回归）
  await page.goto(BASE + '/product/1', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  const box = await page.locator('.main-image').boundingBox()
  const img = await page.locator('.main-image img').first().boundingBox()
  const overflow = img && box ? img.width > box.width + 1 || img.height > box.height + 1 : null
  console.log(`主图：容器 ${box && Math.round(box.width)}x${box && Math.round(box.height)}，图片 ${img && Math.round(img.width)}x${img && Math.round(img.height)}，溢出=${overflow}`)

  // 5) 横向溢出检测（多处）
  for (const [name, url] of [['home', '/home'], ['products', '/products'], ['profile', '/profile'], ['promotion', '/promotion'], ['cart', '/cart']]) {
    await page.goto(BASE + url, { waitUntil: 'networkidle' })
    await page.waitForTimeout(800)
    const w = await page.evaluate(() => ({ sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth }))
    console.log(`溢出 ${name}: scrollWidth=${w.sw} clientWidth=${w.cw} ${w.sw > w.cw + 1 ? 'OVERFLOW' : 'ok'}`)
  }

  console.log('console errors:', errors.length)
  errors.slice(0, 8).forEach((e) => console.log('  ' + e))
  await browser.close()
})()
