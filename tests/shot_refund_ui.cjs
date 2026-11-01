// 退款功能 UI 走查：用户端订单详情（已退款/审核中）+ 商家端退款审核弹窗
// 运行：NODE_PATH=C:/Users/asus/.workbuddy/binaries/node/workspace/node_modules node tests/shot_refund_ui.cjs
const { chromium } = require('playwright-core')
const path = require('path')

const OUT = path.join(__dirname, '..', 'docs', 'ui-audit', 'refund-ui')

;(async () => {
  const b = await chromium.launch({
    executablePath: 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    headless: true
  })
  const errors = []

  async function login(page, username, password) {
    await page.goto('http://localhost:8081/login', { waitUntil: 'networkidle' })
    await page.evaluate(() => localStorage.clear())
    await page.goto('http://localhost:8081/login', { waitUntil: 'networkidle' })
    await page.fill('input[placeholder^="用户名"]', username)
    await page.fill('input[placeholder="密码"]', password)
    await page.click('button.submit-btn')
    await page.waitForTimeout(1800)
  }

  // ---------- 用户端：两个演示订单的详情 ----------
  const up = await b.newPage()
  up.on('pageerror', (e) => errors.push('[user] ' + e.message))
  up.on('console', (m) => { if (m.type() === 'error') errors.push('[user] ' + m.text()) })
  await login(up, 'user', '123456')

  await up.goto('http://localhost:8081/order/FDEMO0004RFAP', { waitUntil: 'networkidle' })
  await up.waitForTimeout(1600)
  await up.screenshot({ path: path.join(OUT, 'user_order_detail_applied.png'), fullPage: true })
  const t1 = await up.evaluate(() => document.body.innerText)
  console.log('USER 详情·审核中含退款条:', t1.includes('退款审核中') && t1.includes('等待商家审核'))
  console.log('USER 详情·审核中无申请按钮（APPLIED 时）:', !(t1.includes('申请退款')))

  await up.goto('http://localhost:8081/order/FDEMO0003REFD', { waitUntil: 'networkidle' })
  await up.waitForTimeout(1600)
  await up.screenshot({ path: path.join(OUT, 'user_order_detail_refunded.png'), fullPage: true })
  const t2 = await up.evaluate(() => document.body.innerText)
  console.log('USER 详情·已退款含退款单号:', t2.includes('已退款') && t2.includes('RDEMO0001'))

  // ---------- 商家端：翻页找退款审核 ----------
  const mp = await b.newPage()
  mp.on('pageerror', (e) => errors.push('[merchant] ' + e.message))
  mp.on('console', (m) => { if (m.type() === 'error') errors.push('[merchant] ' + m.text()) })
  await login(mp, 'shop', '123456')
  await mp.goto('http://localhost:8081/merchant/orders', { waitUntil: 'networkidle' })
  await mp.waitForTimeout(1800)

  let found = false
  for (let i = 0; i < 8 && !found; i++) {
    const btn = mp.locator('button:has-text("退款审核")')
    if (await btn.count()) {
      found = true
      await mp.screenshot({ path: path.join(OUT, 'merchant_orders.png'), fullPage: true })
      const mt = await mp.evaluate(() => document.body.innerText)
      console.log('MERCHANT 列表含「退款审核中」标签:', mt.includes('退款审核中'))
      await btn.first().click()
      await mp.waitForTimeout(900)
      await mp.screenshot({ path: path.join(OUT, 'merchant_refund_dialog.png') })
      const dt = await mp.evaluate(() => document.body.innerText)
      console.log('MERCHANT 弹窗含「同意退款/驳回申请」:', dt.includes('同意退款') && dt.includes('驳回申请'))
      break
    }
    const next = mp.locator('.el-pagination button.btn-next')
    if (await next.count() && await next.first().isEnabled()) {
      await next.first().click()
      await mp.waitForTimeout(1200)
    } else {
      break
    }
  }
  if (!found) console.log('MERCHANT 未找到退款审核按钮（可能演示订单不在本店列表）')

  console.log('ERRORS:', errors.length ? errors.join(' | ') : 'none')
  await b.close()
})().catch((e) => { console.error(e); process.exit(1) })
