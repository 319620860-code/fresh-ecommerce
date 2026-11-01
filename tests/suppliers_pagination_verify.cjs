const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = path.resolve(__dirname, '../docs/ui-audit/similar-issues')
process.env.NO_PROXY = 'localhost,127.0.0.1'
process.env.no_proxy = 'localhost,127.0.0.1'
const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe'

;(async () => {
  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })

  // 登录 shop，从页面上下文发 API（自动带 token）
  await page.evaluate(() => { try { localStorage.clear() } catch (e) {} })
  await page.goto(`${BASE}/login`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('input[placeholder^="用户名"]', { timeout: 30000 })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('.submit-btn')
  await page.waitForTimeout(2000)

  // 记录当前供应商，造 12 条验证数据
  const before = await page.evaluate(async () => {
    const r = await fetch('/api/merchant/suppliers', { headers: { Authorization: 'Bearer ' + localStorage.getItem('fresh_token') } })
    const j = await r.json()
    return (j.data || []).map((s) => ({ id: s.id, name: s.name }))
  })
  console.log('before:', JSON.stringify(before))

  const created = []
  for (let i = 1; i <= 12; i++) {
    const id = await page.evaluate(async (i) => {
      const r = await fetch('/api/merchant/suppliers', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + localStorage.getItem('fresh_token') },
        body: JSON.stringify({ name: `分页验证供应商-${i}`, contact: '验证', phone: '13800000000', remark: 'temp' })
      })
      const j = await r.json()
      return j.data?.id ?? j.data ?? null
    }, i)
    created.push(id)
  }
  console.log('created:', created.filter(Boolean).length, 'ids ok:', created.every(Boolean))

  // 打开页面验证分页
  await page.goto(`${BASE}/merchant/suppliers`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.merchant-suppliers .el-table', { timeout: 15000 })
  await page.waitForTimeout(600)
  const total = await page.locator('.merchant-suppliers .pager .el-pagination__total').textContent()
  const rowsP1 = await page.locator('.merchant-suppliers .el-table__row').count()
  const firstP1 = await page.locator('.merchant-suppliers .el-table__row').first().textContent()
  await page.locator('.merchant-suppliers .pager .el-pager .number').nth(1).click()
  await page.waitForTimeout(500)
  const firstP2 = await page.locator('.merchant-suppliers .el-table__row').first().textContent()
  const activePage = await page.locator('.merchant-suppliers .pager .el-pager .number.is-active').textContent()
  await page.screenshot({ path: `${OUT}/04-suppliers-page2.png`, fullPage: true })

  // 清理：只删本次创建的
  let deleted = 0
  for (const id of created) {
    if (!id) continue
    const ok = await page.evaluate(async (id) => {
      const r = await fetch('/api/merchant/suppliers/' + id, {
        method: 'DELETE',
        headers: { Authorization: 'Bearer ' + localStorage.getItem('fresh_token') }
      })
      return r.ok
    }, id)
    if (ok) deleted++
  }
  const after = await page.evaluate(async () => {
    const r = await fetch('/api/merchant/suppliers', { headers: { Authorization: 'Bearer ' + localStorage.getItem('fresh_token') } })
    const j = await r.json()
    return (j.data || []).length
  })

  console.log(JSON.stringify({
    total, rowsP1,
    firstP1: (firstP1 || '').slice(0, 30),
    firstP2: (firstP2 || '').slice(0, 30),
    activePage: (activePage || '').trim(),
    switched: (firstP1 || '') !== (firstP2 || ''),
    createdCount: created.filter(Boolean).length,
    deleted, remaining: after
  }, null, 2))
  await browser.close()
})().catch((e) => { console.error('FATAL', e); process.exit(1) })
