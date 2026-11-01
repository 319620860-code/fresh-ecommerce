// 商家订单定位与模拟配送验收：
// 1) 通知铃铛重复点击同一订单，仍要重新滚动定位（首次进入已定位，再次点击不能“没反应”）
// 2) 已发货演示单点「模拟配送」必须推进节点，不能报「订单不存在」
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3131'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'merchant-order-locate-shots')
fs.mkdirSync(OUT, { recursive: true })
const ORDER_NO = 'FDEMO0001SHIP'

let pass = 0
let fail = 0
function log(name, ok, extra = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function inViewport(page, selector) {
  return page.evaluate((sel) => {
    const el = document.querySelector(sel)
    if (!el) return false
    const r = el.getBoundingClientRect()
    return r.top >= 0 && r.bottom <= window.innerHeight && r.height > 0
  }, selector)
}

async function scrollAway(page) {
  await page.evaluate(() => {
    const el = document.querySelector('.console-main')
    if (el) el.scrollTop = el.scrollHeight
    else window.scrollTo(0, document.body.scrollHeight)
  })
  await page.waitForTimeout(400)
}

async function clickBellOrder(page) {
  await page.locator('.bell-btn').click()
  await page.waitForTimeout(500)
  const item = page.locator('.noti-item', { hasText: ORDER_NO }).first()
  await item.waitFor({ state: 'visible', timeout: 5000 })
  await item.click()
  await page.waitForTimeout(1300)
}

async function apiLogin(username) {
  const res = await fetch(BASE + '/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: '123456' })
  })
  const body = await res.json()
  return body.data?.token
}

async function apiSimulate(token) {
  const res = await fetch(BASE + `/api/orders/${ORDER_NO}/simulate-delivery`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` }
  })
  return res.json()
}

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 420 } })
  const page = await ctx.newPage()
  const errors = []
  let locateChecks = 0
  page.on('request', (r) => {
    if (/\/api\/merchant\/orders\?/.test(r.url()) && /orderNo=/.test(r.url())) locateChecks++
  })
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    if (/Failed to load resource/i.test(t)) return
    errors.push('console: ' + t)
  })

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.reload({ waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  log('商家登录成功', page.url().includes('/merchant'), page.url().replace(BASE, ''))

  // 从「全部订单」进入，模拟用户第一次通过铃铛跳转
  await page.goto(BASE + '/merchant/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(900)
  await clickBellOrder(page)
  const banner = page.locator('.el-alert', { hasText: `已定位订单 ${ORDER_NO}` })
  log('首次点通知：出现定位提示', await banner.isVisible().catch(() => false))
  log('首次点通知：目标行高亮', (await page.locator('tr.order-locate').count()) === 1)
  log('首次点通知：目标行在视口内', await inViewport(page, 'tr.order-locate'))
  await page.screenshot({ path: path.join(OUT, '01-first-locate.png') })

  // 滚走后再点同一条通知：必须重新定位
  await scrollAway(page)
  log('滚动后目标行已离开视口（前置条件）', !(await inViewport(page, 'tr.order-locate')))
  const checksBefore = locateChecks
  await clickBellOrder(page)
  log('再次点同一通知：重新执行定位查询', locateChecks > checksBefore, `${checksBefore} → ${locateChecks}`)
  log('再次点同一通知：目标行重新进入视口', await inViewport(page, 'tr.order-locate'))
  log('再次点同一通知：定位提示仍在', await banner.isVisible().catch(() => false))
  await page.screenshot({ path: path.join(OUT, '02-relocate.png') })

  // 已发货单的「推进配送（演示）」（历史上这个按钮叫「模拟配送」，文案随履约阶段化改造改过名）
  const simBtn = page.locator('tr.order-locate button', { hasText: '推进配送' }).first()
  log('已发货单展示「推进配送（演示）」', await simBtn.isVisible().catch(() => false))
  await simBtn.click()
  await page.waitForTimeout(1400)
  const toasts = await page.locator('.el-message').allInnerTexts()
  const joined = toasts.join(' | ')
  log('推进配送未报「订单不存在」', !/订单不存在/.test(joined), joined.replace(/\s+/g, ' ').slice(0, 80))
  log('推进配送成功推进节点', /已推进一个配送节点/.test(joined), joined.replace(/\s+/g, ' ').slice(0, 80))
  await page.screenshot({ path: path.join(OUT, '03-simulate.png') })

  log('无前端运行时报错', errors.length === 0, errors.slice(0, 2).join(' | '))

  // 权限边界：与后端 simulateNext 对齐（仅本店商家/平台管理员可推进）
  const shop2 = await apiLogin('shop2')
  const shop2Res = await apiSimulate(shop2)
  log('其他商家推进被拒', shop2Res.code !== 200 && /无权操作该订单/.test(shop2Res.message), shop2Res.message)
  const user = await apiLogin('user')
  const userRes = await apiSimulate(user)
  log('普通用户推进被拒', userRes.code !== 200 && /仅商家或平台管理员/.test(userRes.message), userRes.message)
  const admin = await apiLogin('admin')
  const adminRes = await apiSimulate(admin)
  log('平台管理员可推进', adminRes.code === 200, adminRes.message)

  await browser.close()
  console.log(`\n${pass} passed, ${fail} failed`)
  process.exit(fail ? 1 : 0)
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
