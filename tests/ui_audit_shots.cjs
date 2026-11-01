// 视觉审查截图：用户端新增/改造页面（桌面 + 移动）
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = 'http://localhost:8081'
const OUT = 'docs/ui-audit/final'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
fs.mkdirSync(OUT, { recursive: true })

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 })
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
  await page.waitForTimeout(2000)
  console.log('login ->', page.url())

  const pages = [
    ['home', '/home', 1600],
    ['products', '/products', 1600],
    ['detail', '/product/1', 1600],
    ['cart', '/cart', 1400],
    ['promotion', '/promotion', 1600],
    ['profile', '/profile', 1600],
    ['orders', '/orders', 1400]
  ]
  for (const [name, url, wait] of pages) {
    await page.goto(BASE + url, { waitUntil: 'networkidle' })
    await page.waitForTimeout(wait)
    await page.screenshot({ path: path.join(OUT, name + '.png') })
    await page.screenshot({ path: path.join(OUT, name + '_full.png'), fullPage: true })
    console.log('shot', name)
  }

  // 结算页：先加购一件商品
  await page.goto(BASE + '/product/1', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const addCart = page.locator('button:has-text("加入购物车")').first()
  if (await addCart.count()) { await addCart.click(); await page.waitForTimeout(1200) }
  await page.goto(BASE + '/cart', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const checkout = page.locator('button:has-text("去结算"), button:has-text("结算")').first()
  if (await checkout.count()) {
    await checkout.click()
    await page.waitForTimeout(2000)
    await page.screenshot({ path: path.join(OUT, 'order_confirm.png') })
    await page.screenshot({ path: path.join(OUT, 'order_confirm_full.png'), fullPage: true })
    console.log('shot order_confirm ->', page.url())
  } else console.log('未找到结算按钮')

  // 移动端
  const mctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 })
  const mp = await mctx.newPage()
  await mp.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await mp.evaluate(() => localStorage.clear())
  await mp.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await mp.fill('input[placeholder^="用户名"]', 'user')
  await mp.fill('input[placeholder="密码"]', '123456')
  await mp.click('button.submit-btn')
  await mp.waitForTimeout(2000)
  for (const [name, url, wait] of [['m_home', '/home', 1500], ['m_products', '/products', 1500], ['m_detail', '/product/1', 1500], ['m_cart', '/cart', 1200], ['m_promotion', '/promotion', 1500], ['m_profile', '/profile', 1500]]) {
    await mp.goto(BASE + url, { waitUntil: 'networkidle' })
    await mp.waitForTimeout(wait)
    await mp.screenshot({ path: path.join(OUT, name + '.png') })
    console.log('shot', name)
  }

  await browser.close()
  fs.writeFileSync(path.join(OUT, 'errors.json'), JSON.stringify(errors, null, 2))
  console.log('errors:', errors.length)
  errors.slice(0, 10).forEach((e) => console.log('  ', e))
}
main().catch((e) => { console.error(e); process.exit(1) })
