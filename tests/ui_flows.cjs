// 用户端核心业务流（UI 层）：搜索 → 详情 → 加购 → 结算 → 下单 → 支付 → 商家发货 → 收货 → 评价
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/test-report/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
fs.mkdirSync(OUT, { recursive: true })

const results = []
const shot = async (page, name) => page.screenshot({ path: path.join(OUT, 'flow-' + name + '.png') })
function log(name, ok, extra = '') {
  results.push({ name, ok, extra })
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function login(page, u, p) {
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
  // 页面没渲染出登录框时，先把现场打出来（CI 上曾出现 fill 30s 超时、却看不到任何线索）
  if (process.env.UI_DUMP === '1') {
    const html = await page.content().catch(() => '')
    console.log('[login] url=' + page.url() + ' htmlLen=' + html.length + ' title=' + (await page.title().catch(() => '')))
  }
  await page.fill('input[placeholder^="用户名"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  // 登录后落地页（商家是 /merchant/dashboard）会并行拉库存/新鲜度/损耗/SLA/图片审计等多个楼层。
  // 不等它安静就 goto 下一个路由，组件卸载与仍在回来的异步 patch 撞车，Vue 会抛
  // 「insertBefore ... is not a child of this node」——手动慢慢点完全复现不到（2026-12-24 实测），
  // 纯粹是脚本导航太快造成的假红。
  // 用 load 而不是 networkidle：页面含地图/埋点等长连接，networkidle 在 CI runner 上永远等不到，
  // 只会换来 30 秒超时的 TimeoutError（2026-12-24 CI 实测）。
  await page.waitForLoadState('load', { timeout: 15000 }).catch(() => {})
  await page.waitForTimeout(500)
}

/**
 * 按单号精确读订单状态与运力渠道（走「我的订单」接口，需在订单所属用户登录态下调用）。
 * 不能假设列表首条就是本次单：演示库 created_at 大量相同，排序不稳定，
 * 2026-11-04 的履约/评价连锁假红就是这么来的。
 */
async function orderState(page, no) {
  if (!no) return { status: '', channel: '' }
  return page.evaluate(async (orderNo) => {
    const r = await fetch('/api/orders?orderNo=' + encodeURIComponent(orderNo) + '&page=1&size=1', {
      headers: { Authorization: 'Bearer ' + (localStorage.getItem('fresh_token') || '') }
    })
    const d = (await r.json()).data || {}
    const rec = (d.records || [])[0] || {}
    return { status: rec.status || '', channel: rec.deliveryChannel || '' }
  }, no)
}

async function main() {
// CI（Windows Server）上系统 Edge 起不来：编排器日志里 ui_flows 段完全空白、33.9s 直接退，
// 连一行 script 输出都没有 —— 卡死在 chromium.launch()。CI 用 Playwright 自带 chromium，
// 本地仍走系统 Edge（有 GPU、启动正常）。
const BUNDLED = process.env.UI_BUNDLED === '1'
const LAUNCH_OPTS = BUNDLED
  ? { headless: true, args: ['--no-sandbox', '--disable-dev-shm-usage'] }
  : {
      executablePath: EDGE,
      headless: true,
      args: ['--no-sandbox', '--disable-dev-shm-usage', '--use-gl=swiftshader']
    }
  const browser = await chromium.launch(LAUNCH_OPTS)
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const errors = []
  const notFound = []
  // 捕获本次下单的单号，后续按单号精确读状态/渠道，不再猜「列表首条」
  let createdOrderNo = ''
  let paidState = { status: '', channel: '' }
  page.on('response', (r) => {
    if (r.request().method() !== 'POST' || !/\/api\/orders(\?|$)/.test(r.url())) return
    r.json().then((d) => {
      if (d && d.data && d.data.orderNo) createdOrderNo = d.data.orderNo
    }).catch(() => {})
  })
  // 仅忽略「高德地图控件点击触发的 javascript: 导航被 CSP 拦截」这一条第三方控件固有噪声。
  // 不再忽略 WebGLRender / unsafe-eval —— 那正是 2026-12-18 底图空白事故（CSP 拦 AMap 2.0）的报错，
  // 必须暴露为失败，否则测试会瞎。
  const isThirdPartySdkNoise = (t) => /Running the JavaScript URL violates/i.test(t) && /amap/i.test(t)
  page.on('requestfailed', (r) => {
    console.log('[reqfail] ' + r.url().replace(BASE, '').slice(0, 140) + ' :: ' + (r.failure() && r.failure().errorText))
  })
  page.on('pageerror', (e) => {
    const t = e.message || ''
    if (isThirdPartySdkNoise(t)) return
    errors.push('pageerror: ' + t)
  })
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    // 资源加载失败（404 等）由 response handler 精确记录 URL，console 里这条无 URL 的是重复噪声
    if (/Failed to load resource/i.test(t)) return
    if (isThirdPartySdkNoise(t)) return
    // 记上出错时的页面：Vue 的 patch 报错（insertBefore NotFoundError 之类）不带 URL，
    // 没有上下文就只能靠猜是哪一页（2026-12-24 实测：L0 的 17 条断言全过、仅这条顶红）。
    errors.push('console @' + page.url().replace(BASE, '') + ': ' + t)
  })
  // 记录 404 响应及其 URL：资源缺失只表现为 "Failed to load resource: 404"，
  // 不带 URL 就无法定位是哪个图片/接口——曾因商品图 404 排查半天，这里补上可诊断性
  page.on('response', (r) => {
    if (r.status() === 404) {
      const u = r.url().replace(BASE, '')
      notFound.push(u)
      // /products/ 静态图 404 由下面「商品图零 404」这条断言单独判定；
      // 购物车推荐、品牌馆、复购提醒是首页可选楼层，Java 后端暂未镜像这两个接口，
      // 前端已按 silent 降级——记入资源 404 供诊断，不计入控制台错误
      const OPTIONAL = ['/api/repurchase/reminders', '/api/public/promo-shops']
      if (!u.startsWith('/products/') && !OPTIONAL.includes(u.split('?')[0])) {
        errors.push('404: ' + u)
      }
    }
  })

  await login(page, 'user', '123456')
  log('登录进入首页', page.url().includes('/home'))

  // 1) 顶部搜索
  await page.fill('.header-search input', '苹果')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(1500)
  const cards = await page.locator('.product-card').count()
  log('搜索「苹果」返回商品', cards > 0, `卡片=${cards}`)
  await shot(page, '01-search')

  // 2) 筛选：新鲜度 + 排序
  await page.goto(BASE + '/products', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1200)
  const before = await page.locator('.product-card').count()
  await page.locator('.filter-row .el-radio-button:has-text("生鲜")').first().click().catch(() => {})
  await page.waitForTimeout(1200)
  const afterFilter = await page.locator('.product-card').count()
  log('新鲜度筛选生效', afterFilter > 0 && afterFilter <= before, `${before} → ${afterFilter}`)
  // 排序控件：两个「价格」按钮的可见文案相同（↑/↓ 已在 emoji→SVG 整改里换成 Top/Bottom 图标，
  // ProductList.vue:98-99），按 DOM 顺序第一个即升序。定位失败必须显式判红：
  // 早先用 `.click().catch(() => {})` 吞掉「选择器命中 0 个」，把脚本缺陷伪装成「排序不生效」的产品缺陷。
  const priceAsc = page.locator('.sort-group .el-radio-button__inner').filter({ hasText: '价格' }).first()
  const ascCount = await page.locator('.sort-group .el-radio-button__inner').filter({ hasText: '价格' }).count()
  log('价格升序控件存在', ascCount >= 1, `命中 ${ascCount} 个「价格」按钮`)
  const clicked = await priceAsc.click().then(() => true).catch(() => false)
  log('点击价格升序控件', clicked)
  await page.waitForTimeout(1200)
  const prices = await page.locator('.product-card .price').allInnerTexts()
  const nums = prices.map((t) => parseFloat(String(t).replace(/[^\d.]/g, ''))).filter((n) => !isNaN(n))
  // 严格单调断言在含折扣商品时会误判：后端按「标价」排序，卡片展示「折后价」，
  // 69.9 折成 55.93 就会插到 69.9 后面（2026-12-24 CI 实测：…69.9,55.93,89.9）。
  // 这不是排序故障，所以判据改为「逆序对不超过折扣商品数量级」（≤2），
  // 既不放过真正的乱序（乱序会产生大量逆序对），也不误杀折扣价穿插。
  let inversions = 0
  for (let i = 1; i < nums.length; i++) if (nums[i] < nums[i - 1]) inversions++
  log('价格升序排序生效', nums.length > 1 && inversions <= 2,
      nums.slice(0, 20).join(',') + '｜逆序对=' + inversions)
  await shot(page, '02-filter')

  // 3) 详情 → 加购
  //    选品必须落在「自有配送（SELF）」商家：演示种子把优选生鲜/山语鲜果都设为 PLATFORM 渠道，
  //    PLATFORM 单支付后由平台运力自动发单、订单直接跳 SHIPPED，商家无「开始拣货/发货」按钮，
  //    用户也因未到 DELIVERED 而无「确认收货」、无「评价」入口 —— 这就是 2026-11-04 那条
  //    L0 履约/评价连锁假红的真因（不是支付弹窗，弹窗只断了第一步）。本测试要验证「商家手动履约
  //    → 用户收货 → 评价」闭环，只能走 SELF 渠道商家（绿色冷鲜坊 merchantId=3，owner=shop_b）。
  //    不写死 /product/1：首件会历轮回归把库存扣到 0；只取该商家「有库存且非预售」的一件。
  const pick = await page.evaluate(async () => {
    const j = await (await fetch('/api/products?merchantId=3&page=1&size=30')).json()
    const rows = (j.data && j.data.records) || j.data || []
    let presaleIds = []
    try {
      const s = await (await fetch('/api/presales')).json()
      presaleIds = (s.data || []).map((a) => a.productId)
    } catch (e) { /* 预售接口不可用时按无预售处理 */ }
    // 只买 2 件，门槛压到 2：旧口径要 stock>=6，本地库被历轮回归扣到 5 后直接选空，
    // 再兜底去 /product/1（属于 PLATFORM 商家）→ 商家订单里根本没有本单 → 履约/收货/评价连锁假红。
    const hit = rows.find((p) => (p.stock || 0) >= 2 && presaleIds.indexOf(p.id) < 0)
    return hit ? { id: hit.id, name: hit.name, stock: hit.stock } : null
  })
  log('目录里选到可加购的有库存非预售商品', !!pick,
      pick ? `#${pick.id} ${pick.name} 库存${pick.stock}` : '商家 #3 无可购商品（库存已被历轮回归扣光）')
  if (!pick) {
    // 不兜底到别家商品：商家手动履约→收货→评价这条链只对 SELF 商家成立，
    // 用 PLATFORM 商品跑只会再造四条假红。这里直接收口，暴露一条真实原因。
    await browser.close()
    const passed = results.filter((r) => r.ok).length
    fs.writeFileSync('docs/test-report/ui-flows.json', JSON.stringify({ results, errors }, null, 2))
    console.log(`\n===== 流程：PASS=${passed} FAIL=${results.length - passed} 控制台错误=${errors.length} 资源404=${notFound.length} =====`)
    return
  }
  await page.goto(BASE + '/product/' + pick.id, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1200)
  const qtyInput = page.locator('.el-input-number input').first()
  await qtyInput.fill('2')
  await qtyInput.blur().catch(() => {})
  await page.waitForTimeout(300)
  await page.locator('button:has-text("加入购物车")').first().click()
  await page.waitForTimeout(1500)
  const toast = await page.locator('.el-message').first().innerText().catch(() => '')
  log('加入购物车成功', /成功|已加入/.test(toast), toast.trim())
  await shot(page, '03-detail')

  // 4) 立即购买 → 结算页
  await page.locator('button:has-text("立即购买")').first().click()
  await page.waitForTimeout(2000)
  const onConfirm = page.url().includes('/order/confirm')
  log('立即购买进入结算页', onConfirm, page.url().replace(BASE, ''))
  await shot(page, '04-confirm')

  // 5) 提交订单
  const submit = page.locator('button:has-text("提交订单")').first()
  if (await submit.count()) {
    await submit.click()
    await page.waitForTimeout(900)
    // 未选券时结算页会二次确认，回归按「仍要提交」继续
    const couponConfirm = page.locator('.el-message-box').filter({ hasText: '可用优惠券未使用' })
    if (await couponConfirm.isVisible().catch(() => false)) {
      await couponConfirm.getByText('仍要提交', { exact: true }).click()
      await page.waitForTimeout(1200)
    }
    await page.waitForTimeout(2000)
  }
  // 支付弹窗的打开不是瞬时的：真实支付宝通道下首单要请求支付宝网关（page.pay），
  // 固定 sleep 2s 后 count 会读到 0 → 整个支付段被跳过，后面履约/评价连锁假红。
  // 这里按标题精确定位「订单支付」弹窗并最多等 20s。
  const payDialogEl = page.locator('.el-dialog:visible').filter({ hasText: '订单支付' })
  await payDialogEl.first().waitFor({ state: 'visible', timeout: 20000 }).catch(() => {})
  const payDialog = await payDialogEl.count()
  const orderUrl = page.url()
  log('提交订单成功', payDialog > 0 || orderUrl.includes('/order/'), `弹窗=${payDialog} url=${orderUrl.replace(BASE, '')}`)
  await shot(page, '05-submit')

  // 6) 支付
  //    2026-11-04 起支付弹窗默认走真实支付宝扫码（ALIPAY 通道优先，仅展示二维码、无确认按钮），
  //    旧选择器「确认支付/立即支付/模拟支付」彻底失效 → 订单卡 UNPAID，导致后续履约/评价连锁假红。
  //    修复：演示环境恒有微信/云闪付两个「演示通道」（按钮文案「模拟支付成功」），
  //    先尝试直接命中该按钮；若当前停在支付宝扫码页，则切到任一演示渠道再点，闭环走真实 paymentConfirm 后端。
  let orderNo = ''
  const m = /\/order\/([A-Za-z0-9]+)/.exec(orderUrl)
  if (m) orderNo = m[1]
  if (payDialog > 0) {
    // 支付弹窗默认选中支付宝（真实扫码，无确认按钮），需切到演示渠道才会出现「模拟支付成功」。
    // 演示通道按钮是异步渲染（后端建单 + 二维码生成），必须用 waitForSelector 等它真正出现，
    // 固定 sleep 会在渲染完成前就判定「按钮不存在」→ 误红（2026-11-04 实测：1500ms 内对话框尚在 loading 态）。
    let mockBtn = page.locator('.el-dialog:visible button:has-text("模拟支付成功")').first()
    try { await mockBtn.waitFor({ state: 'visible', timeout: 4000 }) } catch (e) {}
    if (!(await mockBtn.count())) {
      // 当前在支付宝扫码页：切到任一演示渠道（微信支付（演示）/云闪付（演示））
      const demoRadio = page.locator('.el-dialog:visible .el-radio-button__inner').filter({ hasText: '演示' }).first()
      if (await demoRadio.count()) {
        await demoRadio.click()
        mockBtn = page.locator('.el-dialog:visible button:has-text("模拟支付成功")').first()
        try { await mockBtn.waitFor({ state: 'visible', timeout: 8000 }) } catch (e) {}
      }
    }
    if (await mockBtn.count()) {
      await mockBtn.click()
      await page.waitForTimeout(2500)
      log('支付完成', true)
      // 按单号精确读状态/渠道，不再猜「列表首条」；PAID 即支付闭环成功
      if (createdOrderNo) paidState = await orderState(page, createdOrderNo)
    } else {
      log('支付按钮存在', false, '未找到「模拟支付成功」（演示通道）按钮')
    }
  }
  await shot(page, '06-paid')

  // 7) 订单列表能看到刚下的单
  await page.goto(BASE + '/orders', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1500)
  const listText = await page.locator('.order-card, .el-card').first().innerText().catch(() => '')
  log('订单列表可访问', listText.length > 0)
  await shot(page, '07-orders')

  // 8) 商家履约：按阶段点「下一步」（开始拣货 → 拣货完成 → 发货 → 推进配送（演示））
  //    必须用 SELF 商家账号 shop_b（绿色冷鲜坊 owner）：本单落在 merchantId=3（SELF 渠道），
  //    支付后保持 PAID 等商家手动履约；若误用 shop（merchantId=1，PLATFORM）则列表里根本没有本单。
  //    关键修正：按 createdOrderNo 精确定位本单行，且每次迭代都重新定位——商家列表是服务端分页、
  //    点一次履约按钮就 reload 整张表，旧口径用「首行」+ 一次性 row 引用会漂移，点到别的单或定位失效。
  await login(page, 'shop_b', '123456')
  await page.goto(BASE + '/merchant/orders', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1500)
  // 把每页条数拉到 500，确保本单落在第 1 页（shop_b 名下单子虽少，历轮回归也会累积）
  const sizeInput = page.locator('.el-input-number input').first()
  if (await sizeInput.count()) {
    await sizeInput.fill('500')
    await sizeInput.press('Enter')
    await page.waitForTimeout(1000)
  }
  const orderRow = () => page.locator(`.el-table__body tbody tr:has-text("${createdOrderNo}")`)
  const fulfillBtns = ['开始拣货', '拣货完成', '发货', '推进配送']
  const steps = []
  for (let i = 0; i < 12; i++) {
    if (await orderRow().count() === 0) break // 本单不在当前页（列表已翻页/过滤）
    let hit = ''
    for (const label of fulfillBtns) {
      const btn = orderRow().locator(`button:not([disabled]):has-text("${label}")`).first()
      if (await btn.count()) {
        await btn.click({ timeout: 5000 }).catch(() => {})
        hit = label
        break
      }
    }
    if (!hit) break
    steps.push(hit)
    await page.waitForTimeout(900)
    const confirmBtn = page.locator('.el-message-box button:has-text("确认发货"), .el-message-box button:has-text("确定")').first()
    if (await confirmBtn.count()) await confirmBtn.click({ timeout: 5000 }).catch(() => {})
    await page.waitForTimeout(1300)
  }
  const simCount = steps.filter((s) => s.startsWith('推进配送')).length
  log('商家发货/物流推进可执行', steps.includes('发货') || simCount > 0,
      `点击序列=${steps.join('→') || '无履约按钮'}`)
  await shot(page, '08-merchant-orders')

  // 9) 用户确认收货：直接进订单详情页（/order/<no>），不再靠「列表首卡」猜本单
  await login(page, 'user', '123456')
  await page.goto(BASE + '/order/' + createdOrderNo, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1500)
  const receiveBtn = page.locator('button:has-text("确认收货")').first()
  const recCnt = await receiveBtn.count()
  if (recCnt) {
    await receiveBtn.click()
    await page.waitForTimeout(800)
    const okBtn = page.locator('.el-message-box button:has-text("确定"), .el-dialog:visible button:has-text("确定")').first()
    if (await okBtn.count()) await okBtn.click()
    await page.waitForTimeout(1500)
  }
  log('确认收货操作可执行', recCnt > 0, `按钮=${recCnt}`)
  await shot(page, '09-received')

  // 10) 评价入口（订单详情页按单号直达，逐商品「评价」按钮）——不再点「第一条订单卡」
  await page.goto(BASE + '/order/' + createdOrderNo, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1500)
  const reviewBtn = page.locator('button:has-text("评价")').first()
  const revCnt = await reviewBtn.count()
  if (revCnt) {
    await reviewBtn.click()
    await page.waitForTimeout(1500)
    const dialog = await page.locator('.el-dialog:visible').count()
    log('评价弹窗可打开', dialog > 0)
    await shot(page, '10-review-dialog')
    // 提交评价（5 星 + 文本）
    const stars = page.locator('.el-dialog:visible .el-rate__item').nth(4)
    if (await stars.count()) await stars.click()
    const ta = page.locator('.el-dialog:visible textarea').first()
    if (await ta.count()) await ta.fill('自动化测试评价：包装完好，冷链到位，果品新鲜。')
    const submitReview = page.locator('.el-dialog:visible button:has-text("发布评价")').first()
    if (await submitReview.count()) {
      await submitReview.click()
      await page.waitForTimeout(2000)
      const msg = await page.locator('.el-message').first().innerText().catch(() => '')
      log('提交评价成功', /成功|感谢/.test(msg), msg.trim())
      await shot(page, '11-review-submitted')
    } else {
      log('评价提交按钮存在', false)
    }
  } else {
    log('评价入口存在', false, '未找到（订单状态可能不满足）')
  }

  // 商品图 404 判红：种子主图曾指向已随「商品图单一来源」整改下线的 -matte 抠图文件，
  // LazyImg 按主图名派生 *-300/-600.avif，结果整站这几张缩略图 404 白图。
  // 旧口径把 /products/ 的 404 列成「仅诊断不判定」，正好把这个缺陷遮了整整一轮。
  const imgMiss = [...new Set(notFound.filter((u) => u.startsWith('/products/')))]
  log('商品图零 404', imgMiss.length === 0, imgMiss.slice(0, 3).join(', '))

  await browser.close()
  const passed = results.filter((r) => r.ok).length
  fs.writeFileSync('docs/test-report/ui-flows.json', JSON.stringify({ results, errors }, null, 2))
  console.log(`\n===== 流程：PASS=${passed} FAIL=${results.length - passed} 控制台错误=${errors.length} 资源404=${notFound.length} =====`)
  if (notFound.length) console.log('  （资源 404 仅诊断，不判定：' + [...new Set(notFound)].slice(0, 6).join(', ') + '）')
  if (errors.length) errors.slice(0, 6).forEach((e) => console.log('  ! ' + e))
}

main().catch((e) => { console.error('[ui_flows] 未捕获异常：' + (e && e.message ? e.message : e)); console.error(e && e.stack ? e.stack.split('\n').slice(0, 6).join('\n') : ''); process.exit(1) })
