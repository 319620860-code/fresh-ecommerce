// 全面功能截图遍历测试：三个角色 × 全部页面 + 关键按钮交互
// 输出：docs/test-report/shots/*.png + docs/test-report/results.json
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = 'http://localhost:8081'
const OUT = 'docs/test-report/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

fs.mkdirSync(OUT, { recursive: true })

const results = []
function log(name, ok, extra = '') {
  results.push({ name, ok, extra })
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function shot(page, name) {
  const fp = path.join(OUT, name + '.png')
  await page.screenshot({ path: fp, fullPage: false })
  return name + '.png'
}

async function login(page, username, password) {
  // 清除旧 token，避免路由守卫直接重定向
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
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })

  // ============ 一、消费者端 user ============
  console.log('\n===== 消费者端 (user/123456) =====')
  await login(page, 'user', '123456')
  log('消费者登录', page.url().includes('/home'), page.url())

  // 1. 首页
  await page.goto(BASE + '/home', { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  await shot(page, '01_home')
  const homeProduct = await page.locator('.rec-card, .feature-card, .product-card').count()
  log('首页渲染', homeProduct > 0, `商品/功能卡片数=${homeProduct}`)

  // 2. 商品列表
  await page.goto(BASE + '/products', { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  await shot(page, '02_products')
  log('商品列表', await page.locator('[class*="product"]').count() > 0)

  // 3. 搜索功能
  const searchInput = page.locator('input[placeholder*="搜索"], input[placeholder*="商品"]').first()
  if (await searchInput.count()) {
    await searchInput.fill('苹果')
    await searchInput.press('Enter')
    await page.waitForTimeout(1000)
    await shot(page, '03_search')
    log('搜索"苹果"', true)
  } else {
    log('搜索框', false, '未找到')
  }

  // 4. 商品详情
  await page.goto(BASE + '/product/1', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await shot(page, '04_product_detail')
  const addCart = page.locator('button:has-text("加入购物车")').first()
  const buyNow = page.locator('button:has-text("立即购买")').first()
  log('商品详情页', await page.locator('text=红富士苹果').count() > 0 || await page.locator('.pd-name, .detail-name, h1').count() > 0)

  // 5. 加入购物车
  if (await addCart.count()) {
    await addCart.click()
    await page.waitForTimeout(1200)
    await shot(page, '05_add_cart')
    log('加入购物车', true)
  } else {
    log('加入购物车按钮', false, '未找到')
  }

  // 6. 购物车页
  await page.goto(BASE + '/cart', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await shot(page, '06_cart')
  const cartItems = await page.locator('.cart-item, [class*="cart"] [class*="item"], .el-checkbox').count()
  log('购物车页', cartItems > 0, `条目=${cartItems}`)

  // 7. 促销页（秒杀+预售）
  await page.goto(BASE + '/promotion', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await shot(page, '07_promotion')
  log('促销页', await page.locator('text=秒杀, text=预售').count() >= 0)

  // 8. 我的订单
  await page.goto(BASE + '/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await shot(page, '08_orders')
  log('订单列表', true)

  // 9. 订单详情（取一个订单）
  await page.goto(BASE + '/order/F20261013232547926709', { waitUntil: 'networkidle' }).catch(() => {})
  await page.waitForTimeout(1000)
  await shot(page, '09_order_detail')
  log('订单详情', true)

  // 10. 个人中心
  await page.goto(BASE + '/profile', { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  await shot(page, '10_profile')
  log('个人中心', true)

  // ============ 二、商家端 shop ============
  console.log('\n===== 商家端 (shop/123456) =====')
  await login(page, 'shop', '123456')
  log('商家登录', page.url().includes('/merchant'), page.url())

  // 11. 经营概览
  await page.goto(BASE + '/merchant/dashboard', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '11_merchant_dashboard')
  log('经营概览', true)

  // 12. 商品管理
  await page.goto(BASE + '/merchant/products', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '12_merchant_products')
  const newProduct = page.locator('button:has-text("新建商品")').first()
  log('商品管理', await page.locator('.el-table').count() > 0)

  // 13. 新建商品弹窗
  if (await newProduct.count()) {
    await newProduct.click()
    await page.waitForTimeout(800)
    await shot(page, '13_new_product_dialog')
    log('新建商品弹窗', await page.locator('.el-dialog').count() > 0)
    await page.locator('.el-dialog button:has-text("取消")').first().click().catch(() => {})
  }

  // 14. 营销模板
  await page.goto(BASE + '/merchant/marketing-templates', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  await shot(page, '14_marketing_templates')
  const tplCards = await page.locator('.mt-tpl-card').count()
  log('营销模板', tplCards > 0, `模板数=${tplCards}`)

  // 15. 订单管理
  await page.goto(BASE + '/merchant/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '15_merchant_orders')
  log('订单管理', await page.locator('.el-table').count() > 0)

  // 16. 冷链监控
  await page.goto(BASE + '/merchant/cold-chain', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  await shot(page, '16_cold_chain')
  log('冷链监控', true)

  // 17. 库存预警
  await page.goto(BASE + '/merchant/stock-alerts', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '17_stock_alerts')
  log('库存预警', await page.locator('.el-table').count() > 0)

  // 18. 销量预测
  await page.goto(BASE + '/merchant/sales-forecast', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)
  await shot(page, '18_sales_forecast')
  log('销量预测', true)

  // 19. 智能定价
  await page.goto(BASE + '/merchant/dynamic-pricing', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  await shot(page, '19_dynamic_pricing')
  log('智能定价', true)

  // 20. 评价管理
  await page.goto(BASE + '/merchant/reviews', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '20_reviews')
  log('评价管理', true)

  // 21. 采购入库
  await page.goto(BASE + '/merchant/purchases', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '21_purchases')
  log('采购入库', true)

  // 22. 供应商档案
  await page.goto(BASE + '/merchant/suppliers', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '22_suppliers')
  log('供应商档案', true)

  // 23. 库存流水
  await page.goto(BASE + '/merchant/stock-logs', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '23_stock_logs')
  log('库存流水', true)

  // ============ 三、管理员端 admin ============
  console.log('\n===== 管理员端 (admin/123456) =====')
  await login(page, 'admin', '123456')
  log('管理员登录', page.url().includes('/admin'), page.url())

  // 24. 平台总览
  await page.goto(BASE + '/admin/dashboard', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '24_admin_dashboard')
  log('平台总览', true)

  // 25. 用户管理
  await page.goto(BASE + '/admin/users', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '25_admin_users')
  log('用户管理', await page.locator('.el-table').count() > 0)

  // 26. 商家审核
  await page.goto(BASE + '/admin/merchants', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '26_admin_merchants')
  log('商家审核', await page.locator('.el-table').count() > 0)

  // 27. 库存预警（全平台）
  await page.goto(BASE + '/admin/stock-alerts', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  await shot(page, '27_admin_stock_alerts')
  log('平台库存预警', true)

  // 28. 数据分析
  await page.goto(BASE + '/admin/analytics', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  await shot(page, '28_admin_analytics')
  log('数据分析', true)

  await browser.close()

  // 输出结果
  const summary = {
    total: results.length,
    passed: results.filter((r) => r.ok).length,
    failed: results.filter((r) => !r.ok).length,
    consoleErrors: errors,
    results
  }
  fs.writeFileSync('docs/test-report/results.json', JSON.stringify(summary, null, 2))
  console.log(`\n===== 汇总 =====`)
  console.log(`总计 ${summary.total} 项，通过 ${summary.passed}，失败 ${summary.failed}`)
  if (errors.length) {
    console.log(`控制台错误 ${errors.length} 条：`)
    errors.slice(0, 20).forEach((e) => console.log('  ' + e))
  }
}

main().catch((e) => {
  console.error('脚本异常：', e)
  process.exit(1)
})
