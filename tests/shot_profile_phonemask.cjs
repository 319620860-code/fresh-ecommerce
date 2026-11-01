// 针对性截图：验证个人中心「手机绑定」与「修改密码」两处手机号均脱敏
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = 'http://localhost:8081'
const OUT = 'docs/ui-audit/phone-mask'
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

  await page.goto(BASE + '/profile', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1600)
  await page.screenshot({ path: path.join(OUT, 'profile_full.png'), fullPage: true })

  // 提取两处文本用于断言
  const bindText = await page.locator('.bind-phone').innerText().catch(() => '(无)')
  const changeText = await page.locator('.change-phone').innerText().catch(() => '(无)')
  console.log('BIND   :', bindText)
  console.log('CHANGE :', changeText)
  console.log('ERRORS :', errors.length ? errors.join(' | ') : 'none')

  await browser.close()
}
main().catch((e) => { console.error(e); process.exit(1) })
