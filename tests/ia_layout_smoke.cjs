const path = require('path')
const fs = require('fs')
const { chromium } = require(path.resolve(__dirname, 'node_modules/playwright-core'))

const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const BASE = 'http://127.0.0.1:3121'
const OUT = path.resolve(__dirname, 'ui_walk_ia')
fs.mkdirSync(OUT, { recursive: true })

async function login(username) {
  const r = await fetch(BASE + '/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: '123456' })
  })
  const j = await r.json()
  if (!j || !j.data || !j.data.token) throw new Error('login failed: ' + username + ' ' + JSON.stringify(j))
  return j.data
}

const cases = [
  { role: 'user', path: '/home', name: 'USER-home' },
  { role: 'user', path: '/products', name: 'USER-products' },
  { role: 'user', path: '/profile', name: 'USER-profile' },
  { role: 'user', path: '/invoices', name: 'USER-invoices' },
  { role: 'user', path: '/cart', name: 'USER-cart' },
  { role: 'merchant', path: '/merchant/dashboard', name: 'M-dashboard' },
  { role: 'merchant', path: '/merchant/shop', name: 'M-shop' },
  { role: 'merchant', path: '/merchant/promo', name: 'M-promo' },
  { role: 'merchant', path: '/merchant/reviews', name: 'M-reviews' },
  { role: 'merchant', path: '/merchant/orders', name: 'M-orders' },
  { role: 'merchant', path: '/merchant/suppliers', name: 'M-suppliers' },
  { role: 'merchant', path: '/merchant/dynamic-pricing', name: 'M-pricing' },
  { role: 'merchant', path: '/merchant/funds', name: 'M-funds' },
  { role: 'admin', path: '/admin/dashboard', name: 'A-dashboard' },
  { role: 'admin', path: '/admin/interventions', name: 'A-interventions' },
  { role: 'admin', path: '/admin/delivery-zones', name: 'A-zones' },
  { role: 'admin', path: '/admin/finance', name: 'A-finance' }
]

;(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const accounts = {
    user: await login('user'),
    merchant: await login('shop'),
    admin: await login('admin')
  }
  const report = []
  const contexts = {}
  for (const role of ['user', 'merchant', 'admin']) {
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const acc = accounts[role]
    await ctx.addInitScript(([token, user]) => {
      localStorage.setItem('fresh_token', token)
      localStorage.setItem('fresh_user', JSON.stringify(user))
    }, [acc.token, acc.user])
    contexts[role] = ctx
  }

  for (const c of cases) {
    const page = await contexts[c.role].newPage()
    const errors = []
    page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push('console: ' + m.text())
    })
    page.on('response', (r) => {
      if (r.status() >= 400) errors.push('http' + r.status() + ' ' + r.url())
    })
    await page.goto(BASE + c.path, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1200)
    await page.screenshot({ path: path.join(OUT, c.name + '.png'), fullPage: true })
    const info = await page.evaluate(() => {
      const nav = [...document.querySelectorAll('.header-menu .el-menu-item')].map((e) => e.textContent.trim())
      const groups = [...document.querySelectorAll('.console-menu > .el-sub-menu > .el-sub-menu__title')].map((e) =>
        e.textContent.trim()
      )
      const items = [...document.querySelectorAll('.console-menu .el-menu-item')].map((e) => e.textContent.trim())
      return {
        title: document.title,
        nav,
        groups,
        items,
        categoryBar: !!document.querySelector('.category-bar'),
        tabs: [...document.querySelectorAll('.el-tabs__item')].map((e) => e.textContent.trim()),
        docWidth: document.documentElement.scrollWidth,
        viewport: window.innerWidth,
        bodyText: document.body.innerText.slice(0, 120)
      }
    })
    report.push({ name: c.name, ...info, errors })
    if (c.name === 'USER-profile') {
      const addressTab = page.locator('.el-tabs__item', { hasText: '收货地址' })
      await addressTab.click()
      await page.waitForTimeout(600)
      await page.screenshot({ path: path.join(OUT, 'USER-profile-address.png'), fullPage: true })
      const secTab = page.locator('.el-tabs__item', { hasText: '账号与安全' })
      await secTab.click()
      await page.waitForTimeout(600)
      await page.screenshot({ path: path.join(OUT, 'USER-profile-account.png'), fullPage: true })
    }
    await page.close()
  }
  await browser.close()
  fs.writeFileSync(path.join(OUT, 'result.json'), JSON.stringify(report, null, 2))
  for (const r of report) {
    console.log(
      `${r.name} | ${r.title} | tabs=${r.tabs.join('/')} | groups=${r.groups.join('/')} | overflow=${
        r.docWidth > r.viewport ? 'YES' : 'no'
      } | errors=${r.errors.length}`
    )
    if (r.errors.length) console.log('   ' + r.errors.slice(0, 5).join('\n   '))
  }

  // 1280 窄屏复查：只验文档不横向溢出、菜单/表单不塌
  const narrow = await chromium.launch({ executablePath: EDGE, headless: true })
  const narrowCases = [
    { role: 'user', path: '/home', name: '1280-home' },
    { role: 'user', path: '/profile', name: '1280-profile' },
    { role: 'merchant', path: '/merchant/orders', name: '1280-m-orders' },
    { role: 'admin', path: '/admin/delivery-zones', name: '1280-a-zones' }
  ]
  const narrowReport = []
  const narrowCtx = {}
  for (const role of ['user', 'merchant', 'admin']) {
    const ctx = await narrow.newContext({ viewport: { width: 1280, height: 900 } })
    const acc = accounts[role]
    await ctx.addInitScript(([token, user]) => {
      localStorage.setItem('fresh_token', token)
      localStorage.setItem('fresh_user', JSON.stringify(user))
    }, [acc.token, acc.user])
    narrowCtx[role] = ctx
  }
  for (const c of narrowCases) {
    const page = await narrowCtx[c.role].newPage()
    const errors = []
    page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
    page.on('console', (m) => {
      if (m.type() === 'error') errors.push('console: ' + m.text())
    })
    await page.goto(BASE + c.path, { waitUntil: 'networkidle' })
    await page.waitForTimeout(800)
    await page.screenshot({ path: path.join(OUT, c.name + '.png'), fullPage: true })
    const info = await page.evaluate(() => ({
      docWidth: document.documentElement.scrollWidth,
      viewport: window.innerWidth,
      asideWidth: document.querySelector('.console-aside')?.getBoundingClientRect().width || null
    }))
    narrowReport.push({ name: c.name, ...info, errors })
    await page.close()
  }
  await narrow.close()
  fs.writeFileSync(path.join(OUT, 'result-1280.json'), JSON.stringify(narrowReport, null, 2))
  for (const r of narrowReport) {
    console.log(
      `${r.name} | overflow=${r.docWidth > r.viewport ? 'YES' : 'no'} | aside=${r.asideWidth} | errors=${r.errors.length}`
    )
  }
})()
