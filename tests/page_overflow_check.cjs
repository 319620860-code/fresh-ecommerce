/**
 * 页面溢出检测：三端全部路由在 1440x900 视口下测量
 *  - docOverflow：整页文档超出视口的高度（整页滚动型布局）
 *  - mainOverflow：.console-main 内容区内部超出高度（控制台内部滚动型布局）
 *  - hOverflow：横向溢出（出现横向滚动条）
 *  - 每页记录：el-pagination 有无、el-table 数量与行数、内容最高块
 * 产物：docs/ui-audit/overflow-check/<role>-<name>.png + overflow-report.json
 * 运行：NODE_PATH=C:/Users/asus/.workbuddy/binaries/node/workspace/node_modules node tests/page_overflow_check.cjs
 */
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) {
  delete process.env[k]
}

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/overflow-check'
fs.mkdirSync(OUT, { recursive: true })

const ROUTES = {
  user: [
    ['home', '/home'],
    ['products', '/products'],
    ['detail', '/product/1'],
    ['cart', '/cart'],
    ['promotion-seckill', '/promotion?type=seckill'],
    ['promotion-presale', '/promotion?type=presale'],
    ['profile', '/profile'],
    ['orders', '/orders']
  ],
  shop: [
    ['dashboard', '/merchant/dashboard'],
    ['products', '/merchant/products'],
    ['orders', '/merchant/orders'],
    ['cold-chain', '/merchant/cold-chain'],
    ['stock-alerts', '/merchant/stock-alerts'],
    ['purchases', '/merchant/purchases'],
    ['suppliers', '/merchant/suppliers'],
    ['stock-logs', '/merchant/stock-logs'],
    ['sales-forecast', '/merchant/sales-forecast'],
    ['dynamic-pricing', '/merchant/dynamic-pricing'],
    ['marketing-templates', '/merchant/marketing-templates'],
    ['activity-recommend', '/merchant/activity-recommend'],
    ['activity-mine', '/merchant/activity-mine'],
    ['reviews', '/merchant/reviews']
  ],
  admin: [
    ['dashboard', '/admin/dashboard'],
    ['users', '/admin/users'],
    ['merchants', '/admin/merchants'],
    ['stock-alerts', '/admin/stock-alerts'],
    ['analytics', '/admin/analytics']
  ]
}

const CREDS = { user: ['user', '123456'], shop: ['shop', '123456'], admin: ['admin', '123456'] }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function login(page, role) {
  const [u, p] = CREDS[role]
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(2000)
}

async function measure(page, role, name, url, report) {
  const errs = []
  const onErr = (e) => errs.push('pageerror: ' + e.message)
  const onConsole = (m) => { if (m.type() === 'error') errs.push('console: ' + m.text()) }
  page.on('pageerror', onErr)
  page.on('console', onConsole)

  await page.goto(BASE + url, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1400) // 等图表/表格渲染（销量预测首调含模型训练）

  const m = await page.evaluate(() => {
    const main = document.querySelector('.console-main')
    const rows = document.querySelectorAll('.el-table__body-wrapper .el-table__row')
    // 主内容区直接子块的底部位置，找出把内容撑长的块
    const scope = main || document.querySelector('.layout-main') || document.body
    const blocks = [...scope.children].map((el) => {
      const r = el.getBoundingClientRect()
      const cls = (el.className && typeof el.className === 'string' ? el.className : '').split(' ')[0] || el.tagName.toLowerCase()
      return { cls, top: Math.round(r.top + window.scrollY), bottom: Math.round(r.bottom + window.scrollY), h: Math.round(r.height) }
    }).filter((b) => b.h > 0)
    return {
      docScroll: document.documentElement.scrollHeight,
      docScrollW: document.documentElement.scrollWidth,
      innerH: window.innerHeight,
      innerW: window.innerWidth,
      mainScroll: main ? main.scrollHeight : null,
      mainClient: main ? main.clientHeight : null,
      hasPagination: !!document.querySelector('.el-pagination'),
      tables: document.querySelectorAll('.el-table').length,
      tableRows: rows.length,
      tallest: blocks.sort((a, b) => b.h - a.h).slice(0, 3)
    }
  })

  await page.screenshot({ path: path.join(OUT, `${role}-${name}.png`) })
  page.off('pageerror', onErr)
  page.off('console', onConsole)

  report.pages.push({
    role, name, url,
    docOverflow: m.docScroll - m.innerH,
    hOverflow: m.docScrollW - m.innerW,
    mainOverflow: m.mainScroll !== null ? m.mainScroll - m.mainClient : null,
    hasPagination: m.hasPagination,
    tables: m.tables,
    tableRows: m.tableRows,
    tallest: m.tallest,
    errors: errs
  })
  const tag = m.mainScroll !== null ? `main+${m.mainScroll - m.mainClient}` : `doc+${m.docScroll - m.innerH}`
  console.log(`${role}/${name}: overflow=${tag}px hOver=${m.docScrollW - m.innerW}px tables=${m.tables}/${m.tableRows}rows pagination=${m.hasPagination}`)
}

async function main() {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  })
  const report = { base: BASE, viewport: '1440x900', pages: [] }

  for (const role of Object.keys(ROUTES)) {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
    await login(page, role)
    for (const [name, url] of ROUTES[role]) {
      await measure(page, role, name, url, report).catch((e) => {
        report.pages.push({ role, name, url, fatal: String(e) })
        console.log(`${role}/${name}: FATAL ${e.message}`)
      })
    }
    await page.close()
  }

  await browser.close()
  fs.writeFileSync(path.join(OUT, 'overflow-report.json'), JSON.stringify(report, null, 2))
  console.log('\n===== 汇总（按溢出排序）=====')
  report.pages
    .slice()
    .sort((a, b) => (b.mainOverflow ?? b.docOverflow) - (a.mainOverflow ?? a.docOverflow))
    .forEach((p) => {
      const v = p.mainOverflow ?? p.docOverflow
      console.log(`${String(v).padStart(6)}px  ${p.role}/${p.name}  pag=${p.hasPagination} tables=${p.tables}/${p.tableRows}`)
    })
}

main().catch((e) => { console.error(e); process.exit(2) })
