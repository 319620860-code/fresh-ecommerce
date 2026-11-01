// 验证：地址/订单/账号手机号展示均脱敏
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = 'http://localhost:8081'
const OUT = 'docs/ui-audit/addr-mask'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
fs.mkdirSync(OUT, { recursive: true })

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

  // 个人中心：账号手机号 + 地址手机号
  await page.goto(BASE + '/profile', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1600)
  await page.screenshot({ path: path.join(OUT, 'profile.png'), fullPage: true })
  const bindText = await page.locator('.bind-phone').innerText().catch(() => '(无)')
  const changeText = await page.locator('.change-phone').innerText().catch(() => '(无)')
  const addrText = await page.locator('.addr-phone').first().innerText().catch(() => '(无地址)')
  console.log('BIND   :', bindText)
  console.log('CHANGE :', changeText)
  console.log('ADDR   :', addrText)

  // 订单详情：收件人电话
  const token = await page.evaluate(() => localStorage.getItem('fresh_token'))
  const orders = await page.evaluate(async (t) => {
    const r = await fetch('/api/orders?page=1&size=5', { headers: { Authorization: 'Bearer ' + t } })
    return r.json()
  }, token)
  const list = orders.data?.list || orders.data || []
  console.log('orders found:', list.length)
  if (list.length) {
    const oid = list[0].id
    await page.goto(BASE + '/order/' + oid, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1600)
    await page.screenshot({ path: path.join(OUT, 'order_detail.png'), fullPage: true })
    const recv = await page.locator('.info-item:has-text("收货人")').innerText().catch(() => '(无)')
    console.log('ORDER RECEIVER:', recv)
  }

  console.log('ERRORS :', errors.length ? errors.join(' | ') : 'none')
  await browser.close()
}
main().catch((e) => { console.error(e); process.exit(1) })
