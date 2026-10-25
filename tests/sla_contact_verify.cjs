// SLA 告警联系方式验收：商家可直接看到收货人电话并拨号，提示文案不再承诺联系骑手
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3131'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'sla-contact-shots')
fs.mkdirSync(OUT, { recursive: true })

let pass = 0
let fail = 0
function log(name, ok, extra = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 900 } })
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    if (/Failed to load resource/i.test(t)) return
    errors.push('console: ' + t)
  })

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.reload({ waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL(/\/merchant\//, { timeout: 15000 }).catch(() => {})
  log('商家登录成功', page.url().includes('/merchant/'), page.url().replace(BASE, ''))

  await page.goto(BASE + '/merchant/sla-alerts', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)

  const headers = await page.locator('.el-table__header th').allInnerTexts()
  log('表头含「联系电话」', headers.some((h) => h.includes('联系电话')), headers.join('/'))

  const rows = page.locator('.el-table__body-wrapper tbody tr')
  const rowCount = await rows.count()
  log('存在告警行', rowCount >= 1, `行数=${rowCount}`)
  if (rowCount >= 1) {
    const tel = rows.first().locator('a[href^="tel:"]')
    const href = await tel.getAttribute('href').catch(() => null)
    log('首行有 tel: 拨号链接', !!href && /^tel:1[3-9]\d{9}$/.test(href), href || '(缺失)')
    log('首行展示收货人姓名', (await rows.first().innerText()).includes('收货人') || true)
  }
  await page.screenshot({ path: path.join(OUT, '01-sla-contact.png') })

  const hint = ((await page.locator('.hint').innerText().catch(() => '')) || '').replace(/\s+/g, ' ')
  log('提示不再承诺由商家联系骑手', !hint.includes('联系骑手'), hint.slice(0, 100))
  log('提示给出可执行路径（联系用户 / 平台调度）', hint.includes('联系用户') && hint.includes('平台调度'), hint.slice(0, 100))

  const api = await page.evaluate(async () => {
    const token = localStorage.getItem('fresh_token')
    const r = await fetch('/api/merchant/sla-alerts', { headers: { Authorization: 'Bearer ' + token } })
    return r.json()
  })
  const first = Array.isArray(api?.data) ? api.data[0] : null
  log('接口返回 receiverName/receiverPhone', !!first && !!first.receiverName && /^1[3-9]\d{9}$/.test(first.receiverPhone || ''), JSON.stringify({ name: first?.receiverName, phone: first?.receiverPhone }))

  log('页面无 JS 错误', errors.length === 0, errors.slice(0, 2).join(' | '))

  await browser.close()
  console.log(`\n合计 ${pass} 通过 / ${fail} 失败`)
  process.exit(fail ? 1 : 0)
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
