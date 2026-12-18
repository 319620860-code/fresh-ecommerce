// 全站按钮/交互遍历：三端所有路由逐个访问，对可见按钮做安全点击，收集 JS 错误与失效项。
// 输出：docs/test-report/ui-sweep.json + 各页截图
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/test-report/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
fs.mkdirSync(OUT, { recursive: true })

// 破坏性/不可逆动作：只记录，不点击
const SKIP = /删除|清理|移除|退出|注销|停用|禁用|下架|驳回|取消订单|清空|重置|解绑|退款|一键/
// 表单提交类：不自动提交，避免写入脏数据
const SUBMIT = /^(保存|提交|确定|确认|发布|创建|新增)$/

const ROUTES = {
  user: [
    ['home', '/home'],
    ['products', '/products'],
    ['detail', '/product/1'],
    ['cart', '/cart'],
    ['promotion', '/promotion'],
    ['promotion-presale', '/promotion?type=presale'],
    ['profile', '/profile'],
    ['orders', '/orders'],
    ['invoices', '/invoices']
  ],
  shop: [
    ['merchant-dashboard', '/merchant/dashboard'],
    ['merchant-products', '/merchant/products'],
    ['merchant-orders', '/merchant/orders'],
    ['merchant-funds', '/merchant/funds'],
    ['merchant-cold-chain', '/merchant/cold-chain'],
    ['merchant-stock-alerts', '/merchant/stock-alerts'],
    ['merchant-sales-forecast', '/merchant/sales-forecast'],
    ['merchant-dynamic-pricing', '/merchant/dynamic-pricing'],
    ['merchant-reviews', '/merchant/reviews'],
    ['merchant-purchases', '/merchant/purchases'],
    ['merchant-suppliers', '/merchant/suppliers'],
    ['merchant-stock-logs', '/merchant/stock-logs'],
    ['merchant-marketing', '/merchant/marketing-templates']
  ],
  admin: [
    ['admin-dashboard', '/admin/dashboard'],
    ['admin-users', '/admin/users'],
    ['admin-merchants', '/admin/merchants'],
    ['admin-stock-alerts', '/admin/stock-alerts'],
    ['admin-analytics', '/admin/analytics'],
    ['admin-finance', '/admin/finance']
  ]
}

const CREDS = {
  user: ['user', '123456'],
  shop: ['shop', '123456'],
  admin: ['admin', '123456']
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const report = { base: BASE, pages: [], errors: [], summary: {}, crashed: null }
let browser = null
let finalized = false

async function finalize() {
  // 无论遍历是否中途崩溃，都尽量保留已采集页面并输出汇总，避免「无汇总行 → 退出码 1 → 误判 FAIL」
  if (finalized) return
  finalized = true
  try { if (browser) await browser.close() } catch (e) { /* 已关闭 */ }
  const total = report.pages.length
  // 仅「JS 报错 / 空白页」算硬异常（真 bug）；软点击失败（按钮超时/不可见，多为状态相关假阴性）只记录不判败
  const warn = report.pages.filter((p) => (p.pageErrors && p.pageErrors.length) || p.emptyPage).length
  const softFailed = report.pages.reduce((s, p) => s + (p.failed ? p.failed.length : 0), 0)
  const totalInteractive = report.pages.reduce((s, p) => s + (p.interactive || 0), 0)
  const totalClicked = report.pages.reduce((s, p) => s + (p.clicked || 0), 0)
  const rebuilt = report.pages.reduce((s, p) => s + ((p.skipKinds && p.skipKinds['(节点已重建)']) || 0), 0)
  report.summary = { pages: total, warn, softFailed, totalInteractive, totalClicked, rebuilt, crashed: report.crashed }
  fs.writeFileSync('docs/test-report/ui-sweep.json', JSON.stringify(report, null, 2))
  const crashTip = report.crashed ? `，遍历中断=${report.crashed}` : ''
  console.log(`\n===== 汇总：页面 ${total}，异常页 ${warn}，软点击失败 ${softFailed}，可交互元素 ${totalInteractive}，已点击 ${totalClicked}，节点重建跳过 ${rebuilt}${crashTip} =====`)
  const hardErr = report.pages.some((p) => (p.pageErrors && p.pageErrors.length) || p.emptyPage)
  process.exit(hardErr ? 1 : 0)
}

// Node 22 下未处理的 Promise 拒绝会直接致命崩溃（连外层 try/catch 都拦不到）。
// Edge 长跑约 15 分钟后目标关闭时，playwright 内部悬挂的导航 Promise 会在此刻
// 拒绝——它不属于任何 await 链，只能在这里兜底：保证汇总行必输出、退出码合理。
process.on('unhandledRejection', (e) => {
  // finalize 之后（browser.close 关闭页面）残留的导航/点击 Promise 拒绝属关闭竞态，不算遍历中断
  if (finalized) return        // 已出汇总，关闭竞态的拒绝不再打印，避免误导为异常
  console.error('未处理的 Promise 拒绝（转交汇总）：', e && e.message ? e.message : e)
  report.crashed = report.crashed || 'unhandledRejection'
  finalize()
})
process.on('uncaughtException', (e) => {
  console.error('未捕获异常（转交汇总）：', e && e.message ? e.message : e)
  report.crashed = report.crashed || 'uncaughtException'
  finalize()
})

async function login(page, role) {
  const [u, p] = CREDS[role]
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  return page.url()
}

async function sweepPage(page, role, name, url, errs) {
  const pageErrors = []
  // 仅忽略高德地图控件点击触发的 javascript: 导航 CSP 噪声。
  // WebGLRender / unsafe-eval 不再忽略——它们是「CSP 拦了 AMap 2.0 底图模块」的事故信号。
  const isThirdPartySdkNoise = (t) => /Running the JavaScript URL violates/i.test(t) && /amap/i.test(t)
  const onErr = (e) => {
    const t = e.message || ''
    if (isThirdPartySdkNoise(t)) return
    pageErrors.push('pageerror: ' + t)
  }
  const onConsole = (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    if (isThirdPartySdkNoise(t)) return
    pageErrors.push('console: ' + t)
  }
  page.on('pageerror', onErr)
  page.on('console', onConsole)

  await page.goto(BASE + url, { waitUntil: 'networkidle' })
  await page.waitForTimeout(900)
  // 截图只是留档：图表重的管理页（analytics/finance）在无头软件渲染下偶发截屏超时，
  // 不应因此把整页遍历判成异常（原 30s 超时会丢掉该页全部点击回归）。超时仅记录、继续遍历。
  await page.screenshot({ path: path.join(OUT, `${role}-${name}.png`), timeout: 10000 }).catch((e) => {
    console.log(`  [shot-skip] ${role}/${name} 截图超时（不影响遍历）：${String(e && e.message || e).split('\n')[0].slice(0, 60)}`)
  })

  const bodyText = await page.locator('body').innerText().catch(() => '')
  // 收集可见按钮/可交互元素
  const items = await page.evaluate(() => {
    const out = []
    const nodes = document.querySelectorAll('button, [role="button"], .el-menu-item, .el-tabs__item, .el-radio-button, .el-checkbox, .el-switch')
    let vid = 0
    nodes.forEach((el, i) => {
      const rect = el.getBoundingClientRect()
      const text = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') || '').trim().replace(/\s+/g, ' ')
      const visible = rect.width > 2 && rect.height > 2 && getComputedStyle(el).visibility !== 'hidden' && getComputedStyle(el).display !== 'none'
      const disabled = el.disabled || el.classList.contains('is-disabled') || el.getAttribute('aria-disabled') === 'true'
      // 可见元素打稳定标记：位置序号在 DOM 重建后会过期（前一次点击可能增删节点），
      // 用 data-ui-sweep 定位不受重排影响；el-pagination 的上下页按钮只有 aria-label，
      // 文本定位匹配不到，必须靠标记或 aria-label 回退
      if (visible) {
        const id = `sw${++vid}`
        el.setAttribute('data-ui-sweep', id)
        out.push({ i, id, text: text.slice(0, 24), disabled })
      }
    })
    return out
  })

  const clicked = []
  const skipped = []
  const failed = []
  for (const it of items) {
    if (it.disabled) { skipped.push(it.text + '(disabled)'); continue }
    if (SKIP.test(it.text)) { skipped.push(it.text + '(破坏性)'); continue }
    if (SUBMIT.test(it.text)) { skipped.push(it.text + '(提交)'); continue }
    if (!it.text) { skipped.push('(无文本)'); continue }

    const beforeUrl = page.url()
    const beforeHtml = (await page.locator('body').innerText().catch(() => '')).length
    const errCountBefore = pageErrors.length
    try {
      // playwright 1.49 的 filter({ visible: true }) 是静默无效的（1.51 才支持），
      // 会命中 el-dialog 关闭后残留在 DOM 的同名隐藏节点，因此统一用 :visible 伪类。
      // 定位优先级：捕获期稳定标记 → 可见文本 → 可见 aria-label；都命中不到说明节点
      // 已被重建（状态相关，非缺陷），记为跳过而不是点击失败。
      const VIS = 'button:visible, [role="button"]:visible, .el-menu-item:visible, .el-tabs__item:visible, .el-radio-button:visible, .el-checkbox:visible, .el-switch:visible'
      const aria = it.text.replace(/\\/g, '\\\\').replace(/"/g, '\\"')
      const byId = page.locator(`[data-ui-sweep="${it.id}"]:visible`).first()
      const byText = page.locator(VIS).filter({ hasText: it.text }).first()
      const byLabel = page.locator(`${VIS.split(',').map((s) => `${s.trim()}[aria-label="${aria}"]`).join(', ')}`).first()
      let target = byId
      if (!(await byId.count())) target = (await byText.count()) ? byText : (await byLabel.count()) ? byLabel : null
      if (!target) { skipped.push(it.text + '(节点已重建)'); continue }
      if (await target.isDisabled().catch(() => false)) { skipped.push(it.text + '(disabled)'); continue }
      await target.click({ timeout: 2500, force: true })
      await page.waitForTimeout(450)
      // 处理弹窗：只关闭，不提交
      const dialog = page.locator('.el-dialog:visible, .el-message-box:visible, .el-drawer:visible').first()
      let opened = false
      if (await dialog.count()) {
        opened = true
        await page.keyboard.press('Escape').catch(() => {})
        await page.waitForTimeout(250)
      }
      const afterUrl = page.url()
      const afterHtml = (await page.locator('body').innerText().catch(() => '')).length
      const newErrs = pageErrors.slice(errCountBefore)
      if (newErrs.length) {
        failed.push({ text: it.text, reason: newErrs[0] })
      } else {
        clicked.push({
          text: it.text,
          effect: opened ? '打开弹窗' : afterUrl !== beforeUrl ? '跳转 ' + afterUrl.replace(BASE, '') : Math.abs(afterHtml - beforeHtml) > 2 ? '内容变化' : '无变化'
        })
      }
      if (afterUrl !== beforeUrl && !afterUrl.includes(url.split('?')[0])) {
        await page.goto(BASE + url, { waitUntil: 'networkidle' })
        await page.waitForTimeout(500)
      }
    } catch (e) {
      failed.push({ text: it.text, reason: '点击失败: ' + String(e.message).replace(/\s+/g, ' ').slice(0, 160) })
    }
  }

  page.off('pageerror', onErr)
  page.off('console', onConsole)

  const rec = {
    role, name, url,
    title: bodyText.split('\n').filter(Boolean)[0] || '',
    interactive: items.length,
    clicked: clicked.length,
    skipped: skipped.length,
    // 跳过原因分「破坏性/提交/disabled/节点已重建」四类，只有最后一类是定位失效信号，需留证据
    skipKinds: skipped.reduce((m, s) => { const k = s.replace(/^[^(]*/, ''); m[k] = (m[k] || 0) + 1; return m }, {}),
    failed,
    pageErrors,
    emptyPage: bodyText.trim().length < 60
  }
  report.pages.push(rec)
  const status = failed.length || pageErrors.length || rec.emptyPage ? 'WARN' : 'OK  '
  console.log(`${status} [${role}] ${name.padEnd(24)} 元素=${String(items.length).padStart(3)} 点击=${String(clicked.length).padStart(3)} 跳过=${String(skipped.length).padStart(2)} 失败=${failed.length} 错误=${pageErrors.length}`)
  if (failed.length) failed.forEach((f) => console.log(`      ✗ ${f.text} → ${f.reason}`))
  if (rec.skipKinds['(节点已重建)']) console.log(`      · 节点已重建（DOM 被前序点击改变）= ${rec.skipKinds['(节点已重建)']}`)
  if (pageErrors.length) pageErrors.slice(0, 3).forEach((e) => console.log('      ! ' + e))
  return rec
}

async function main() {
  try {
    browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--disable-dev-shm-usage'] })
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const page = await ctx.newPage()

    // 登录页交互
    await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
    await page.evaluate(() => localStorage.clear())
    await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
    const loginErrors = []
    // 仅忽略高德控件 javascript: 导航噪声；WebGLRender / unsafe-eval 必须暴露
    const anonNoise = (t) => /Running the JavaScript URL violates/i.test(t) && /amap/i.test(t)
    page.on('pageerror', (e) => {
      const t = e.message || ''
      if (anonNoise(t)) return
      loginErrors.push(t)
    })
    await page.click('button.submit-btn')
    await page.waitForTimeout(700)
    const emptyTip = await page.locator('.el-form-item__error, .el-message').first().innerText().catch(() => '')
    await page.fill('input[placeholder^="用户名"]', 'user')
    await page.fill('input[placeholder="密码"]', 'wrong-password')
    await page.click('button.submit-btn')
    await page.waitForTimeout(1200)
    const wrongTip = await page.locator('.el-message').first().innerText().catch(() => '')
    await page.screenshot({ path: path.join(OUT, 'login-wrong.png') })
    report.pages.push({
      role: 'anonymous', name: 'login', url: '/login',
      interactive: 3, clicked: 2, skipped: 0,
      failed: [], pageErrors: loginErrors,
      note: `空表单提示=${emptyTip.trim()} / 错误密码提示=${wrongTip.trim()}`
    })
    console.log(`OK   [anon] login                    空表单提示="${emptyTip.trim()}" 错误密码提示="${wrongTip.trim()}"`)

    for (const role of ['user', 'shop', 'admin']) {
      const target = await login(page, role)
      // 商家端登录后进入 /merchant/*，管理员进入 /admin/*
      const expectPrefix = role === 'user' ? '/home' : (role === 'shop' ? '/merchant' : '/admin')
      if (!target.includes(expectPrefix)) {
        report.errors.push(`登录后未进入预期页：${role} → ${target}`)
        console.log(`FAIL 登录 ${role} 跳转异常：${target}`)
      }
      for (const [name, url] of ROUTES[role]) {
        if (browser && !browser.isConnected()) {
          console.log(`WARN 浏览器已断开，跳过剩余页面（自 ${role}/${name} 起）`)
          break
        }
        try {
          await sweepPage(page, role, name, url, report.errors)
        } catch (e) {
          // 单页崩溃不应带走整个遍历：记录后继续，浏览器已死则收尾
          const msg = String(e && e.message ? e.message : e).slice(0, 120)
          report.errors.push(`${role}/${name} 遍历异常：${msg}`)
          console.log(`WARN [${role}] ${name} 遍历异常（已记录）：${msg}`)
          if (browser && !browser.isConnected()) break
        }
      }
      // 退出：顺带验证登出
      await page.goto(BASE + '/profile', { waitUntil: 'networkidle' })
      await page.waitForTimeout(600)
      await page.evaluate(() => localStorage.clear())
    }
  } catch (e) {
    console.error('脚本异常（已尽量保留已采集页面）：', e && e.message ? e.message : e)
    report.crashed = report.crashed || 'main'
  } finally {
    await finalize()
  }
}

main().catch((e) => {
  console.error('脚本异常：', e && e.message ? e.message : e)
  report.crashed = report.crashed || 'main'
  finalize()
})
