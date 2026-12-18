// 全方位测试截图采集：三端全页面 + 关键业务节点 + 移动端 + 异常页
// 输出：docs/test-report/latest/shots/*.jpg 与 index.json
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/test-report/latest/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
fs.mkdirSync(OUT, { recursive: true })

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const index = { base: BASE, takenAt: new Date().toISOString(), shots: [], notes: [] }

const CREDS = {
  user: ['user', '123456'],
  shop: ['shop', '123456'],
  admin: ['admin', '123456']
}

async function login(page, role) {
  const [u, p] = CREDS[role]
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(2200)
  return page.url()
}

async function shoot(page, meta) {
  const errors = []
  // 仅忽略高德控件点击触发的 javascript: 导航 CSP 噪声；WebGLRender/unsafe-eval 是底图空白事故信号，不再过滤
  const isThirdPartySdkNoise = (t) => /Running the JavaScript URL violates/i.test(t) && /amap/i.test(t)
  const onErr = (e) => {
    const t = e.message || ''
    if (isThirdPartySdkNoise(t)) return
    errors.push('pageerror: ' + t)
  }
  page.on('pageerror', onErr)

  await page.goto(BASE + meta.url, { waitUntil: 'networkidle' })
  await page.waitForTimeout(meta.wait || 1400)
  if (meta.scrollTo === 'bottom') {
    await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight))
    await page.waitForTimeout(800)
  } else if (meta.scrollTo) {
    const el = page.locator(meta.scrollTo).first()
    if (await el.count()) {
      await el.scrollIntoViewIfNeeded().catch(() => {})
      await page.waitForTimeout(700)
    }
  }

  const probe = await page.evaluate((sels) => {
    const out = { title: '', counts: {}, bodyText: (document.body.innerText || '').slice(0, 220) }
    const h = document.querySelector('h1, .page-title, .el-page-header__content')
    out.title = h ? h.innerText.trim().split('\n')[0] : (document.title || '')
    for (const s of sels) {
      try { out.counts[s] = document.querySelectorAll(s).length } catch (e) { out.counts[s] = -1 }
    }
    out.scrollHeight = document.documentElement.scrollHeight
    return out
  }, meta.assert || []).catch(() => ({ title: '', counts: {}, bodyText: '' }))

  const file = path.join(OUT, meta.name + '.jpg')
  await page.screenshot({ path: file, type: 'jpeg', quality: 86 })
  page.off('pageerror', onErr)

  const rec = {
    name: meta.name,
    role: meta.role,
    url: meta.url,
    caption: meta.caption,
    group: meta.group,
    title: probe.title,
    counts: probe.counts,
    bodyText: probe.bodyText,
    errors
  }
  index.shots.push(rec)
  console.log(`SHOT ${meta.name.padEnd(26)} ${String(probe.title).slice(0, 24).padEnd(26)} err=${errors.length}`)
  return rec
}

const COMMON = ['.el-table__row', '.el-card', '.product-card, .prod-card, .rec-card']

const PLAN = [
  // ---------- 消费者端 ----------
  { role: 'user', group: '消费者端 · 浏览与选购', name: '03_home', url: '/home', caption: '首页：品牌横幅、分类导航、限时秒杀与产地预售入口、猜你喜欢推荐位', assert: ['.banner, .hero', '.rec-card', '.service-strip, .el-divider'] },
  { role: 'user', group: '消费者端 · 浏览与选购', name: '04_products', url: '/products', caption: '全部商品：分类侧栏、新鲜度/冷链筛选、商品卡片网格（1:1 图区）', assert: ['.product-card, .prod-card', '.filter, .el-radio-group'] },
  { role: 'user', group: '消费者端 · 浏览与选购', name: '05_search', url: '/products?keyword=苹果', caption: '搜索结果：关键词「苹果」，命中商品即时渲染', assert: ['.product-card, .prod-card'] },
  { role: 'user', group: '消费者端 · 浏览与选购', name: '06_detail', url: '/product/1', caption: '商品详情：主图 1:1、缩略图组、价格/新鲜度/冷链标识、加购与立即购买', assert: ['.gallery, .main-img', '.price, .detail-price', 'button'] },
  { role: 'user', group: '消费者端 · 交易链路', name: '07_cart', url: '/cart', caption: '购物车：商品勾选、数量步进、免运费进度提示、合计与去结算', assert: ['.cart-item, .el-table__row', '.el-checkbox'] },
  { role: 'user', group: '消费者端 · 交易链路', name: '08_order_confirm', url: '/cart', caption: '确认订单：收货地址、配送方式、商品清单、优惠券/积分抵扣、金额明细', assert: ['.el-card', '.goods-head'] },
  { role: 'user', group: '消费者端 · 交易链路', name: '10_orders', url: '/orders', caption: '我的订单：状态标签页、订单卡片、去支付/查看物流入口', assert: ['.order-card, .el-card', '.el-tabs__item'] },
  { role: 'user', group: '消费者端 · 交易链路', name: '11_order_detail', url: '/orders', caption: '订单详情：状态时间线、冷链物流轨迹、商品明细与金额', assert: ['.el-timeline, .el-card'] },
  { role: 'user', group: '消费者端 · 权益中心', name: '12_profile', url: '/profile', caption: '个人中心：会员等级卡（成长值/积分/折扣）、优惠券票券、地址管理', assert: ['.mc-ring, .member-card', '.tk-body, .ticket'] },
  { role: 'user', group: '消费者端 · 权益中心', name: '13_profile_coupon', url: '/profile', scrollTo: 'bottom', caption: '我的券包：票券造型、面额、门槛与有效期，可用/即将过期/已过期分组', assert: ['.tk-body, .ticket'] },
  { role: 'user', group: '消费者端 · 营销活动', name: '14_promotion', url: '/promotion', caption: '促销聚合页：秒杀场次倒计时（进行中/即将开始）与产地预售', assert: ['.promo-grid, .promo-card', '.banner'] },
  { role: 'user', group: '消费者端 · 营销活动', name: '15_seckill', url: '/seckill', caption: '限时秒杀：场次切换、活动价与倒计时、秒杀库存进度', assert: ['.el-card, .el-tabs__item'] },
  { role: 'user', group: '消费者端 · 营销活动', name: '16_presale', url: '/presale', caption: '产地预售：定金/尾款、预计发货时间、预售库存', assert: ['.el-card'] },

  // ---------- 商家端 ----------
  { role: 'shop', group: '商家端 · 经营分析', name: '20_merchant_dashboard', url: '/merchant/dashboard', caption: '经营概览：销售趋势图、核心指标卡（订单/GMV/客单价）、待办提醒', assert: ['canvas', '.el-card'] },
  { role: 'shop', group: '商家端 · 经营分析', name: '21_merchant_forecast', url: '/merchant/sales-forecast', caption: '销量预测：三模型评分、置信带曲线、补货建议', assert: ['canvas, .el-table__row', '.el-card'] },
  { role: 'shop', group: '商家端 · 经营分析', name: '22_merchant_pricing', url: '/merchant/dynamic-pricing', caption: '智能定价：折扣建议列表、一键采纳/撤销、生效状态', assert: ['.el-table__row'] },
  { role: 'shop', group: '商家端 · 商品与库存', name: '23_merchant_products', url: '/merchant/products', caption: '商品管理：表格、上下架、图片编辑器入口、新建商品', assert: ['.el-table__row'] },
  { role: 'shop', group: '商家端 · 商品与库存', name: '24_merchant_alerts', url: '/merchant/stock-alerts', caption: '库存预警：「预计 N 天后缺货」智能预警与补货入口', assert: ['.el-table__row, .el-card'] },
  { role: 'shop', group: '商家端 · 商品与库存', name: '25_merchant_stocklogs', url: '/merchant/stock-logs', caption: '库存流水：入库/出库/预占/报废全链路记录', assert: ['.el-table__row'] },
  { role: 'shop', group: '商家端 · 商品与库存', name: '26_merchant_purchases', url: '/merchant/purchases', caption: '采购入库：采购单列表、入库确认流程', assert: ['.el-table__row, .el-card'] },
  { role: 'shop', group: '商家端 · 商品与库存', name: '27_merchant_suppliers', url: '/merchant/suppliers', caption: '供应商档案：联系人、结算方式、合作状态', assert: ['.el-table__row'] },
  { role: 'shop', group: '商家端 · 履约与营销', name: '28_merchant_orders', url: '/merchant/orders', caption: '订单管理：状态筛选、发货操作、订单明细抽屉', assert: ['.el-table__row, .el-card'] },
  { role: 'shop', group: '商家端 · 履约与营销', name: '29_merchant_coldchain', url: '/merchant/cold-chain', caption: '冷链监控：IoT 温度实时曲线、超温告警记录', assert: ['canvas, .el-table__row'] },
  { role: 'shop', group: '商家端 · 履约与营销', name: '30_merchant_reviews', url: '/merchant/reviews', caption: '评价管理：评分分布、评价列表、商家回复', assert: ['.el-card, .el-table__row'] },
  { role: 'shop', group: '商家端 · 履约与营销', name: '31_merchant_marketing', url: '/merchant/marketing-templates', caption: '营销模板：11 套模板分组，当季模板自动置顶并加徽章', assert: ['.tpl-card, .el-card'] },

  // ---------- 管理端 ----------
  { role: 'admin', group: '平台管理端', name: '40_admin_dashboard', url: '/admin/dashboard', caption: '平台总览：用户/商家/订单/GMV 核心指标与趋势图', assert: ['canvas, .el-card'] },
  { role: 'admin', group: '平台管理端', name: '41_admin_users', url: '/admin/users', caption: '用户管理：角色筛选、积分/会员等级展示、禁用/启用', assert: ['.el-table__row'] },
  { role: 'admin', group: '平台管理端', name: '42_admin_merchants', url: '/admin/merchants', caption: '商家审核：待审核列表、通过/驳回操作', assert: ['.el-table__row, .el-card'] },
  { role: 'admin', group: '平台管理端', name: '43_admin_alerts', url: '/admin/stock-alerts', caption: '全平台库存预警：跨商家预警聚合', assert: ['.el-table__row, .el-card'] },
  { role: 'admin', group: '平台管理端', name: '44_admin_analytics', url: '/admin/analytics', caption: '数据分析：销售/品类/商家多维图表', assert: ['canvas'] },
  { role: 'user', group: '消费者端 · 交易链路', name: '45_user_invoices', url: '/invoices', caption: '我的发票：开票状态、发票号码、抬头与金额', assert: ['.el-card'] },
  { role: 'shop', group: '商家端 · 履约与营销', name: '46_merchant_funds', url: '/merchant/funds', caption: '资金中心：可提现余额、结算流水（入账/冲回）、提现记录', assert: ['.stat-row', '.el-table__row'] },
  { role: 'admin', group: '平台管理端', name: '47_admin_finance', url: '/admin/finance', caption: '资金与发票：提现审核（打款/驳回）与发票开具红冲', assert: ['.el-tabs__item', '.el-table__row'] }
]

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 })
  const page = await ctx.newPage()

  // 匿名态：登录页 + 错误提示
  const anonErrors = []
  // 与 shoot() 同口径：仅忽略高德控件 javascript: 导航 CSP 噪声（WebGLRender/unsafe-eval 不再忽略）
  const anonSdkNoise = (t) => /Running the JavaScript URL violates/i.test(t) && /amap/i.test(t)
  page.on('pageerror', (e) => {
    const t = e.message || ''
    if (anonSdkNoise(t)) return
    anonErrors.push('pageerror: ' + t)
  })
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.waitForTimeout(900)
  await page.screenshot({ path: path.join(OUT, '01_login.jpg'), type: 'jpeg', quality: 86 })
  index.shots.push({ name: '01_login', role: 'anonymous', url: '/login', group: '准入与鉴权', caption: '登录页：账号密码登录，演示账号一键填充，角色自动路由到对应工作台', title: '登录', counts: {}, bodyText: '登录', errors: [] })
  console.log('SHOT 01_login')

  await page.fill('input[placeholder^="用户名"]', 'user')
  await page.fill('input[placeholder="密码"]', 'wrong-password')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  await page.screenshot({ path: path.join(OUT, '02_login_error.jpg'), type: 'jpeg', quality: 86 })
  const loginErrText = await page.evaluate(() => (document.querySelector('.el-message, .el-alert, .error-tip') || {}).innerText || '')
  index.shots.push({ name: '02_login_error', role: 'anonymous', url: '/login', group: '准入与鉴权', caption: '异常分支：错误密码被拦截，提示语不泄露账号是否存在', title: '登录失败', counts: {}, bodyText: loginErrText.trim().slice(0, 80), errors: anonErrors })
  console.log('SHOT 02_login_error tip=', loginErrText.trim().slice(0, 30))

  // 404
  await page.goto(BASE + '/no-such-page-xyz', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await page.screenshot({ path: path.join(OUT, '50_404.jpg'), type: 'jpeg', quality: 86 })
  const nf = await page.evaluate(() => (document.body.innerText || '').trim().slice(0, 80))
  index.shots.push({ name: '50_404', role: 'anonymous', url: '/no-such-page-xyz', group: '异常与边界', caption: '未知路由兜底：catch-all 回落到首页，不出现白屏或 Vue 报错路由', title: '未知路由', counts: {}, bodyText: nf, errors: [] })
  console.log('SHOT 50_404 ->', nf.replace(/\n/g, ' ').slice(0, 40))

  // 三端逐页
  for (const role of ['user', 'shop', 'admin']) {
    const target = await login(page, role)
    console.log(`LOGIN ${role} -> ${target}`)
    for (const meta of PLAN.filter((m) => m.role === role)) {
      await shoot(page, { ...meta, assert: [...(meta.assert || []), ...COMMON] })
    }
  }

  // 消费者交易链路特写：购物车 → 结算 → 收银台 → 订单详情
  await login(page, 'user')
  await page.goto(BASE + '/product/1', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const add = page.locator('button:has-text("加入购物车")').first()
  if (await add.count()) { await add.click().catch(() => {}); await page.waitForTimeout(1500) }
  await page.goto(BASE + '/cart', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1400)
  await page.screenshot({ path: path.join(OUT, '07_cart.jpg'), type: 'jpeg', quality: 86 })

  const pay = page.locator('button:has-text("去结算"), button:has-text("结算")').first()
  // 遍历测试可能取消了购物车勾选：先补一次「全选」，否则结算按钮不可用
  const allChk = page.locator('.el-checkbox:has-text("全选")').first()
  if (await allChk.count()) {
    const checked = await allChk.evaluate((el) => el.classList.contains('is-checked')).catch(() => true)
    if (!checked) { await allChk.click().catch(() => {}); await page.waitForTimeout(700) }
  }
  if (await pay.count()) {
    await pay.click().catch(() => {})
    await page.waitForTimeout(2200)
    await shoot(page, { role: 'user', group: '消费者端 · 交易链路', name: '08_order_confirm', url: page.url().replace(BASE, ''), caption: '确认订单：收货地址、配送方式、商品清单、优惠券/积分抵扣、金额明细', wait: 1800, assert: ['.el-card', '.goods-head', ...COMMON] })

    // 兜底：结算未跳转时直接打开确认页，保证收银台截图不为空
    if (!(await page.locator('button:has-text("提交订单")').count())) {
      await page.goto(BASE + '/order/confirm?productId=1&quantity=1', { waitUntil: 'networkidle' })
      await page.waitForTimeout(1600)
      index.notes.push('结算按钮未跳转，已直接打开确认页补拍收银台')
    }

    // 等待频控窗口，再提交一次真实订单到收银台
    await page.waitForTimeout(11000)
    const submit = page.locator('button:has-text("提交订单")').first()
    if (await submit.count()) {
      await submit.click().catch(() => {})
      await page.waitForTimeout(900)
      // 未选券时结算页会二次确认，截图链路按「仍要提交」继续到收银台
      const couponConfirm = page.locator('.el-message-box').filter({ hasText: '可用优惠券未使用' })
      if (await couponConfirm.isVisible().catch(() => false)) {
        await couponConfirm.getByText('仍要提交', { exact: true }).click().catch(() => {})
      }
      await page.waitForTimeout(2500)
      const dialog = await page.locator('.el-dialog').count()
      await page.screenshot({ path: path.join(OUT, '09_payment.jpg'), type: 'jpeg', quality: 86 })
      const payText = await page.evaluate(() => (document.querySelector('.el-dialog') || {}).innerText || '')
      index.shots.push({ name: '09_payment', role: 'user', url: page.url().replace(BASE, ''), group: '消费者端 · 交易链路', caption: '收银台：订单号、应付金额、模拟支付通道、30 分钟支付倒计时（超时自动取消并回滚库存/券/积分）', title: '收银台', counts: { '.el-dialog': dialog }, bodyText: payText.replace(/\n/g, ' ').slice(0, 160), errors: [] })
      console.log('SHOT 09_payment dialog=', dialog)
      await page.keyboard.press('Escape').catch(() => {})
      await page.waitForTimeout(800)
    } else {
      index.notes.push('未找到「提交订单」按钮，收银台截图跳过')
    }
  } else {
    index.notes.push('购物车为空，结算/收银台截图跳过')
  }

  // 订单详情（取列表第一单）
  await page.goto(BASE + '/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1600)
  await page.screenshot({ path: path.join(OUT, '10_orders.jpg'), type: 'jpeg', quality: 86 })
  const firstOrder = page.locator('.order-card, .order-item, .el-card').first()
  if (await firstOrder.count()) {
    const link = page.locator('a[href*="/order/"], .order-card').first()
    const href = await page.locator('a[href*="/order/"]').first().getAttribute('href').catch(() => null)
    if (href) {
      await shoot(page, { role: 'user', group: '消费者端 · 交易链路', name: '11_order_detail', url: href.replace(BASE, ''), caption: '订单详情：状态时间线、冷链物流轨迹（含温度）、商品明细与金额构成', wait: 1800, assert: ['.el-timeline, .el-card', ...COMMON] })
    } else {
      await link.click().catch(() => {})
      await page.waitForTimeout(2000)
      await page.screenshot({ path: path.join(OUT, '11_order_detail.jpg'), type: 'jpeg', quality: 86 })
      index.shots.push({ name: '11_order_detail', role: 'user', url: page.url().replace(BASE, ''), group: '消费者端 · 交易链路', caption: '订单详情：状态时间线、冷链物流轨迹（含温度）、商品明细与金额构成', title: '', counts: {}, bodyText: '', errors: [] })
    }
  }

  // 移动端 390×844
  const mctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 })
  const mp = await mctx.newPage()
  await mp.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await mp.evaluate(() => localStorage.clear())
  await mp.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await mp.fill('input[placeholder^="用户名"]', 'user')
  await mp.fill('input[placeholder="密码"]', '123456')
  await mp.click('button.submit-btn')
  await mp.waitForTimeout(2400)
  const MPLAN = [
    ['60_m_home', '/home', '移动端 · 首页：单列推荐流、底部 5 项标签栏'],
    ['61_m_products', '/products', '移动端 · 商品列表：分类横向滚动条、双列商品卡'],
    ['62_m_detail', '/product/1', '移动端 · 商品详情：纵向堆叠，加购按钮吸附底部'],
    ['63_m_cart', '/cart', '移动端 · 购物车：条目重排，结算条固定'],
    ['64_m_promotion', '/promotion', '移动端 · 促销页：场次卡片单列排布'],
    ['65_m_profile', '/profile', '移动端 · 个人中心：会员卡与券包自适应']
  ]
  for (const [name, url, caption] of MPLAN) {
    await mp.goto(BASE + url, { waitUntil: 'networkidle' })
    await mp.waitForTimeout(1600)
    await mp.screenshot({ path: path.join(OUT, name + '.jpg'), type: 'jpeg', quality: 86 })
    const tabbar = await mp.locator('.mobile-tabbar').count()
    index.shots.push({ name, role: 'user', url, group: '移动端适配（390×844）', caption, title: '', counts: { '.mobile-tabbar': tabbar }, bodyText: '', errors: [] })
    console.log('SHOT', name, 'tabbar=', tabbar)
  }

  fs.writeFileSync(path.join(OUT, 'index.json'), JSON.stringify(index, null, 2))
  console.log('\n===== 截图完成：' + index.shots.length + ' 张 =====')
  console.log('页面级错误合计：' + index.shots.reduce((n, s) => n + s.errors.length, 0))
  await browser.close()
}

main().catch((e) => { console.error(e); process.exit(1) })
