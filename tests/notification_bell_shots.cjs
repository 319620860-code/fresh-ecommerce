/**
 * 全局铃铛 + 站内通知 截图采集
 * 桌面 1440x900 + 移动 390x844，覆盖：铃铛未读徽标 → 弹层列表 → 点击跳转 → 已读后徽标消失
 * 运行：NODE_PATH=C:/Users/asus/.workbuddy/binaries/node/workspace/node_modules node tests/notification_bell_shots.cjs
 */
const { chromium } = require('playwright-core')
const fs = require('fs')

// 防止沙箱 HTTP 代理劫持 localhost
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) {
  delete process.env[k]
}

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/notification-bell'
fs.mkdirSync(OUT, { recursive: true })

const summary = { steps: [], consoleErrors: [] }

async function login(page, username) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', username)
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL('**/home', { timeout: 15000 })
  summary.steps.push(`login ${username} OK`)
}

async function main() {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  })

  // ============ 桌面端 1440x900 ============
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  page.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => summary.consoleErrors.push(String(e)))

  await login(page, 'user')

  // 1. 等铃铛与未读徽标渲染（onMounted 即轮询一次 unread-count）
  await page.waitForSelector('.bell-btn', { timeout: 10000 })
  await page.waitForSelector('.bell-btn .el-badge__content', { timeout: 10000 })
  await page.waitForTimeout(600)
  const badgeText = await page.locator('.bell-btn .el-badge__content').innerText()
  summary.steps.push(`desktop bell badge = "${badgeText}"`)
  await page.screenshot({ path: `${OUT}/01-desktop-home-bell.png` })

  // 2. 点开铃铛弹层
  await page.click('.bell-btn')
  await page.waitForSelector('.noti-item', { timeout: 10000 })
  await page.waitForTimeout(500)
  const notiCount = await page.locator('.noti-item').count()
  summary.steps.push(`popover items = ${notiCount}`)
  await page.screenshot({ path: `${OUT}/02-desktop-popover.png` })

  // 3. 点击未读项 → 标记已读 + 跳转 link 指向的页面（/orders，见 seed 修复）
  await page.locator('.noti-item.is-unread').first().click()
  await page.waitForURL('**/orders', { timeout: 10000 })
  await page.waitForTimeout(800)
  summary.steps.push('click unread item -> jump to /user/orders OK')
  await page.screenshot({ path: `${OUT}/03-desktop-click-jump-orders.png` })

  // 4. 回首页：未读清零，徽标应消失
  await page.goto(BASE + '/home', { waitUntil: 'networkidle' })
  await page.waitForSelector('.bell-btn', { timeout: 10000 })
  await page.waitForTimeout(1200) // 等一次 refreshCount 回落
  const badgeGone = await page.locator('.bell-btn .el-badge__content').count()
  summary.steps.push(`badge hidden after read = ${badgeGone === 0}`)
  await page.screenshot({ path: `${OUT}/04-desktop-bell-cleared.png` })
  await page.close()

  // ============ 移动端 390x844 ============
  const mp = await browser.newPage({ viewport: { width: 390, height: 844 } })
  mp.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push('[mobile] ' + m.text()) })
  mp.on('pageerror', (e) => summary.consoleErrors.push('[mobile] ' + String(e)))

  await login(mp, 'user')
  await mp.waitForSelector('.bell-btn', { timeout: 10000 })
  await mp.waitForTimeout(800)
  await mp.screenshot({ path: `${OUT}/05-mobile-home-bell.png` })

  await mp.click('.bell-btn')
  await mp.waitForSelector('.noti-item', { timeout: 10000 })
  await mp.waitForTimeout(500)
  await mp.screenshot({ path: `${OUT}/06-mobile-popover.png` })

  await browser.close()
}

main().then(() => {
  console.log(JSON.stringify(summary, null, 2))
}).catch((e) => {
  console.log(JSON.stringify({ ...summary, fatal: String(e) }, null, 2))
  process.exit(2)
})
