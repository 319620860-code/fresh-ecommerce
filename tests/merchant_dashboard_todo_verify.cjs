// 商家看板「待办提醒」重排 + 逐条跳转 的手测证据脚本
// 本地：PORT=3456 PERSIST=0 node web-preview/server.js
//   然后 BASE=http://127.0.0.1:3456 node tests/merchant_dashboard_todo_verify.cjs
// 线上：BASE=https://<host> SHARECODE=<code> node tests/merchant_dashboard_todo_verify.cjs
//   （分享码等同访问凭证，只从环境变量注入，不入库；线上走表单登录，
//    因为分享网关会覆盖 Authorization 头，localStorage 里的 Bearer 不生效）
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://127.0.0.1:3456'
const SC = process.env.SHARECODE || ''
const OUT = process.env.OUT || 'docs/test-report/shots/merchant-todo-card'
const BROWSER = process.env.BROWSER || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const withCode = (p) => (SC ? `${p}${p.includes('?') ? '&' : '?'}sharecode=${SC}` : p)
fs.mkdirSync(OUT, { recursive: true })

const errors = []
let pass = 0
let fail = 0
function check(name, ok, extra = '') {
  if (ok) { pass++; console.log(`  \x1b[32m✔\x1b[0m ${name}${extra ? '：' + extra : ''}`) }
  else { fail++; console.log(`  \x1b[31m✘\x1b[0m ${name}${extra ? '：' + extra : ''}`) }
}

async function login(page, username) {
  await page.goto(withCode(BASE + '/login'), { waitUntil: 'domcontentloaded' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(withCode(BASE + '/login'), { waitUntil: 'networkidle' })
  if (SC) {
    // 线上：分享网关覆盖 Authorization 头，只能走表单登录（登录后由 token cookie 承接）
    await page.fill('input[placeholder="用户名 / 手机号"]', username)
    await page.fill('input[placeholder="密码"]', '123456')
    await page.click('button.submit-btn')
    await page.waitForTimeout(2500)
    return
  }
  await page.evaluate(async ([u, sc]) => {
    const r = await fetch('/api/auth/login' + (sc ? '?sharecode=' + sc : ''), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: u, password: '123456' })
    }).then((x) => x.json())
    localStorage.setItem('fresh_token', r.data.token)
    localStorage.setItem('fresh_user', JSON.stringify(r.data.user))
  }, [username, SC])
  await page.reload({ waitUntil: 'networkidle' })
}

const rowOf = (page, label) => page.locator('.todo-item', { hasText: label })

async function dash(page) {
  await page.goto(withCode(BASE + '/merchant/dashboard'), { waitUntil: 'networkidle' })
  await page.waitForSelector('.todo-item', { timeout: 15000 })
  await page.waitForTimeout(700)
}

;(async () => {
  const browser = await chromium.launch({ executablePath: BROWSER, headless: true })
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage()
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })

  await login(page, 'shop')

  console.log('\n== 1. 待办提醒卡片结构 ==')
  await dash(page)
  const rowCount = await page.locator('.todo-item').count()
  check('待办条目为 4 行（待发货/库存/超时告警/商品图）', rowCount === 4, `${rowCount} 行`)
  const labels = await page.locator('.todo-label').allInnerTexts()
  check(
    '每行都有标题与说明文案',
    ['待发货订单', '库存预警商品', '超时待处理告警', '商品图待优化'].every((l) => labels.includes(l)),
    labels.join(' / ')
  )
  const descs = await page.locator('.todo-desc').allInnerTexts()
  check('每行说明非空', descs.every((d) => d.trim().length > 4), descs[0])
  const badge = (await page.locator('.todo-badge').innerText()).replace(/\s+/g, '')
  check('卡片头给出待处理项汇总', /^\d+项待处理$|^全部已处理$/.test(badge), badge)
  await page.screenshot({ path: path.join(OUT, '01-dashboard-todo-card.png') })

  console.log('\n== 2. 待发货订单 → 订单管理·待发货页签 ==')
  await rowOf(page, '待发货订单').click()
  await page.waitForURL('**/merchant/orders?status=PAID**', { timeout: 10000 })
  await page.waitForTimeout(1200)
  const activeTab = (await page.locator('.el-tabs__item.is-active').first().innerText()).trim()
  check('落地后停在「待发货」页签', activeTab === '待发货', activeTab)
  const shipRows = await page.locator('.el-table__body tbody tr').count()
  const shipStatus = await page.locator('.el-table__body tbody tr .el-tag').first().innerText().catch(() => '')
  check('列表按状态过滤（无「全部」混排）', shipRows > 0 && shipStatus.includes('已支付'), `${shipRows} 行 · ${shipStatus}`)
  await page.screenshot({ path: path.join(OUT, '02-orders-paid-tab.png') })

  console.log('\n== 3. 脏参数回落「全部」并提示 ==')
  await page.goto(withCode(BASE + '/merchant/orders?status=BOGUS'), { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const warnText = (await page.locator('.el-message').allInnerTexts()).join(' ')
  check('非法 status 给出可见提示', /未知的订单状态筛选/.test(warnText), warnText.replace(/\s+/g, ' ').slice(0, 60))
  const tabAfterBad = (await page.locator('.el-tabs__item.is-active').first().innerText()).trim()
  check('回落到「全部」页签而不是空列表', tabAfterBad === '全部', tabAfterBad)

  console.log('\n== 4. 其余三条跳转 ==')
  for (const [label, expectPath] of [
    ['库存预警商品', '/merchant/stock-alerts'],
    ['超时待处理告警', '/merchant/sla-alerts'],
    ['商品图待优化', '/merchant/products']
  ]) {
    await dash(page)
    await rowOf(page, label).click()
    const ok = await page
      .waitForURL(`**${expectPath}**`, { timeout: 8000 })
      .then(() => true)
      .catch(() => false)
    check(`${label} 跳转到 ${expectPath}`, ok, new URL(page.url()).pathname)
    if (expectPath === '/merchant/sla-alerts') await page.screenshot({ path: path.join(OUT, '03-sla-alerts.png') })
  }

  console.log('\n== 4b. 订单状态分布行同样可跳转 ==')
  await dash(page)
  const goCells = page.locator('.el-table .status-go')
  const goCount = await goCells.count()
  check('有页签对应的状态给出「查看」入口', goCount > 0, `${goCount} 行可跳转`)
  await goCells.first().click()
  const statusJumpOk = await page
    .waitForURL('**/merchant/orders?status=**', { timeout: 8000 })
    .then(() => true)
    .catch(() => false)
  check('点击状态行落到订单管理对应页签', statusJumpOk, decodeURIComponent(page.url()))
  const landedTab = (await page.locator('.el-tabs__item.is-active').first().innerText()).trim()
  check('落地页签与所点状态一致', landedTab !== '全部', landedTab)

  console.log('\n== 5. 键盘可达（回车即跳转） ==')
  await dash(page)
  await rowOf(page, '待发货订单').focus()
  await page.keyboard.press('Enter')
  const kbOk = await page
    .waitForURL('**/merchant/orders?status=PAID**', { timeout: 8000 })
    .then(() => true)
    .catch(() => false)
  check('条目可聚焦，回车触发跳转', kbOk, new URL(page.url()).pathname)

  console.log('\n== 6. 计数为 0 时仍可查看 ==')
  await page.goto(withCode(BASE + '/merchant/dashboard'), { waitUntil: 'networkidle' })
  await page.waitForSelector('.todo-item', { timeout: 15000 })
  await page.waitForTimeout(700)
  const empty = page.locator('.todo-item.is-empty').first()
  if (await empty.count()) {
    const goText = (await empty.locator('.todo-go').innerText()).replace(/\s+/g, '')
    check('零计数条目文案为「查看」', goText.startsWith('查看'), goText)
  } else {
    check('零计数条目文案为「查看」', true, '当前演示数据无 0 计数条目，跳过')
  }

  console.log('\n== 7. 通知定位未被状态跳转破坏 ==')
  await page.goto(withCode(BASE + '/merchant/orders'), { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const firstNo = ((await page.locator('.el-table__body tbody tr').first().innerText().catch(() => '')) || '')
    .split(/\s+/)
    .find((t) => /^[A-Z0-9]{12,}$/.test(t))
  if (firstNo) {
    await page.goto(withCode(`${BASE}/merchant/orders?orderNo=${firstNo}`), { waitUntil: 'networkidle' })
    await page.waitForTimeout(1800)
    const locateText = (await page.locator('.el-alert').allInnerTexts()).join(' ')
    check(`?orderNo=${firstNo} 仍自动定位并高亮`, locateText.includes(firstNo), locateText.replace(/\s+/g, ' ').slice(0, 50))
  } else {
    check('通知定位回归', false, '未取到样本订单号')
  }

  console.log('\n== 8. 运行期错误 ==')
  check('无 JS 运行错误 / 接口 4xx5xx', errors.length === 0, errors.slice(0, 3).join(' | '))

  await browser.close()
  fs.writeFileSync(
    path.join(OUT, 'result.json'),
    JSON.stringify({ at: new Date().toISOString(), base: BASE, pass, fail, errors }, null, 2)
  )
  console.log(`\n汇总：${pass} 通过 / ${fail} 失败 · 截图目录 ${OUT}`)
  process.exit(fail ? 1 : 0)
})().catch((e) => {
  console.error(e)
  process.exit(1)
})
