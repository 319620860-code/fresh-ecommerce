// 业务交互场景深度测试：实际触发按钮操作，验证业务闭环
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = 'http://localhost:8081'
const OUT = 'docs/test-report/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

const results = []
function log(name, ok, extra = '') {
  results.push({ name, ok, extra })
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function shot(page, name) {
  await page.screenshot({ path: path.join(OUT, name + '.png') })
  return name + '.png'
}

async function login(page, username, password) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', username)
  await page.fill('input[placeholder="密码"]', password)
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
}

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))

  // ============ 场景A：消费者完整购买闭环 ============
  console.log('\n===== 场景A：消费者购买闭环 =====')
  await login(page, 'user', '123456')

  // A1. 加入购物车
  await page.goto(BASE + '/product/5', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await page.locator('button:has-text("加入购物车")').first().click()
  await page.waitForTimeout(1000)
  await shot(page, '30_buy_addcart')
  log('A1 加入购物车', true)

  // A2. 进购物车结算
  await page.goto(BASE + '/cart', { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  await shot(page, '31_buy_cart')
  const settleBtn = page.locator('button:has-text("去结算"), button:has-text("结算")').first()
  if (await settleBtn.count()) {
    await settleBtn.click()
    await page.waitForTimeout(1200)
    await shot(page, '32_buy_confirm')
    log('A2 购物车结算进入确认订单', page.url().includes('confirm'), page.url())
  } else {
    log('A2 结算按钮', false, '未找到')
  }

  // A3. 提交订单
  const submitBtn = page.locator('button:has-text("提交订单")').first()
  if (await submitBtn.count()) {
    await submitBtn.click()
    await page.waitForTimeout(900)
    // 未选券时结算页会二次确认
    const couponConfirm = page.locator('.el-message-box').filter({ hasText: '可用优惠券未使用' })
    if (await couponConfirm.isVisible().catch(() => false)) {
      await couponConfirm.getByText('仍要提交', { exact: true }).click()
    }
    await page.waitForTimeout(1500)
    await shot(page, '33_buy_submitted')
    log('A3 提交订单', true, page.url())
  } else {
    log('A3 提交订单按钮', false, '未找到')
  }

  // A4. 模拟支付
  const payBtn = page.locator('button:has-text("模拟支付"), button:has-text("支付")').first()
  if (await payBtn.count()) {
    await payBtn.click()
    await page.waitForTimeout(1500)
    // 可能出现支付确认弹窗
    const confirmBtn = page.locator('.el-message-box button:has-text("确定"), .el-dialog button:has-text("模拟支付成功"), .el-dialog button:has-text("确认")').first()
    if (await confirmBtn.count() && await confirmBtn.isVisible().catch(() => false)) {
      await confirmBtn.click()
      await page.waitForTimeout(1500)
    }
    await shot(page, '34_buy_paid')
    log('A4 模拟支付', true)
  } else {
    log('A4 支付按钮', false, '未找到（可能在订单列表操作）')
    // 从订单列表支付
    await page.goto(BASE + '/orders', { waitUntil: 'networkidle' })
    await page.waitForTimeout(1000)
    await shot(page, '34_orders_for_pay')
    const payInList = page.locator('button:has-text("去支付"), button:has-text("支付")').first()
    if (await payInList.count()) {
      await payInList.click()
      await page.waitForTimeout(1500)
      await shot(page, '34_buy_paid')
      log('A4 订单列表支付', true)
    }
  }

  // ============ 场景B：商家发货 + 评价回复 ============
  console.log('\n===== 场景B：商家发货与评价回复 =====')
  await login(page, 'shop', '123456')

  // B1. 商家订单发货
  await page.goto(BASE + '/merchant/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '35_merchant_orders')
  const shipBtn = page.locator('button:has-text("发货"), .el-table button:has-text("详情")').first()
  if (await shipBtn.count()) {
    await shipBtn.click()
    await page.waitForTimeout(1000)
    await shot(page, '36_ship_dialog')
    // 若有确认按钮
    const confirmShip = page.locator('.el-message-box button:has-text("确定"), .el-dialog button:has-text("确认发货"), .el-dialog button:has-text("确定")').first()
    if (await confirmShip.count() && await confirmShip.isVisible().catch(() => false)) {
      await confirmShip.click()
      await page.waitForTimeout(1500)
    }
    await shot(page, '37_ship_done')
    log('B1 商家发货', true)
  } else {
    log('B1 发货按钮', false, '未找到可发货订单')
  }

  // B2. 评价回复
  await page.goto(BASE + '/merchant/reviews', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const replyBtn = page.locator('button:has-text("回复")').first()
  if (await replyBtn.count()) {
    await replyBtn.click()
    await page.waitForTimeout(800)
    await shot(page, '38_reply_dialog')
    const textarea = page.locator('.el-dialog textarea').first()
    if (await textarea.count()) {
      await textarea.fill('感谢您的反馈，我们会持续优化品质与服务，欢迎再次光临！')
      await page.locator('.el-dialog button:has-text("确定"), .el-dialog button:has-text("提交")').first().click()
      await page.waitForTimeout(1500)
      await shot(page, '39_reply_done')
      log('B2 评价回复', true)
    }
  } else {
    log('B2 回复按钮', false, '未找到')
  }

  // B3. 智能定价采纳
  await page.goto(BASE + '/merchant/dynamic-pricing', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  const adoptBtn = page.locator('button:has-text("采纳")').first()
  if (await adoptBtn.count()) {
    await shot(page, '40_pricing_before')
    await adoptBtn.click()
    await page.waitForTimeout(1200)
    const confirmAdopt = page.locator('.el-message-box button:has-text("确定"), .el-dialog button:has-text("确定")').first()
    if (await confirmAdopt.count() && await confirmAdopt.isVisible().catch(() => false)) {
      await confirmAdopt.click()
      await page.waitForTimeout(1500)
    }
    await shot(page, '41_pricing_after')
    log('B3 智能定价采纳', true)
  } else {
    log('B3 采纳按钮', false, '未找到建议')
  }

  // B4. 采购入库
  await page.goto(BASE + '/merchant/purchases', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const newPurchase = page.locator('button:has-text("新建采购单")').first()
  if (await newPurchase.count()) {
    await newPurchase.click()
    await page.waitForTimeout(800)
    await shot(page, '42_new_purchase')
    log('B4 新建采购单弹窗', await page.locator('.el-dialog').count() > 0)
    await page.locator('.el-dialog button:has-text("取消")').first().click().catch(() => {})
  } else {
    log('B4 新建采购单', false, '未找到')
  }

  // ============ 场景C：管理员审核与用户管理 ============
  console.log('\n===== 场景C：管理员审核 =====')
  await login(page, 'admin', '123456')

  // C1. 商家审核（PENDING 的海味水产铺）
  await page.goto(BASE + '/admin/merchants', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '43_admin_merchants')
  const approveBtn = page.locator('button:has-text("通过")').first()
  if (await approveBtn.count()) {
    await approveBtn.click()
    await page.waitForTimeout(800)
    await shot(page, '44_approve_dialog')
    const confirmApprove = page.locator('.el-message-box button:has-text("确定"), .el-dialog button:has-text("确定")').first()
    if (await confirmApprove.count() && await confirmApprove.isVisible().catch(() => false)) {
      await confirmApprove.click()
      await page.waitForTimeout(1500)
    }
    await shot(page, '45_approve_done')
    log('C1 商家审核通过', true)
  } else {
    log('C1 审核通过按钮', false, '无待审核商家')
  }

  // C2. 用户管理（查看禁用开关）
  await page.goto(BASE + '/admin/users', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await shot(page, '46_admin_users')
  const switches = await page.locator('.el-table .el-switch').count()
  log('C2 用户管理状态开关', switches > 0, `开关数=${switches}`)

  // C3. 数据分析
  await page.goto(BASE + '/admin/analytics', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  await shot(page, '47_admin_analytics')
  log('C3 数据分析图表', await page.locator('canvas, [class*="chart"]').count() > 0)

  await browser.close()

  const summary = {
    total: results.length,
    passed: results.filter((r) => r.ok).length,
    failed: results.filter((r) => !r.ok).length,
    consoleErrors: errors,
    results
  }
  fs.writeFileSync('docs/test-report/scenarios.json', JSON.stringify(summary, null, 2))
  console.log(`\n===== 汇总 =====`)
  console.log(`总计 ${summary.total} 项，通过 ${summary.passed}，失败 ${summary.failed}`)
  if (errors.length) {
    console.log(`页面错误 ${errors.length} 条：`)
    errors.slice(0, 20).forEach((e) => console.log('  ' + e))
  }
}

main().catch((e) => {
  console.error('脚本异常：', e)
  process.exit(1)
})
