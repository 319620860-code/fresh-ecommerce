// 商家端履约告警页验收：列表可达 → 处理告警 → 待处理清空
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3001'
const OUT = 'docs/test-report/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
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
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    if (/Failed to load resource/i.test(t)) return
    errors.push('console: ' + t)
  })
  page.on('response', (r) => {
    const u = r.url().replace(BASE, '')
    if (r.status() >= 400 && !u.startsWith('/products/')) errors.push(r.status() + ': ' + u)
  })

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  log('商家登录成功', page.url().includes('/merchant/dashboard'), page.url())

  await page.goto(BASE + '/merchant/sla-alerts', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  log('履约告警页打开', page.url().includes('/merchant/sla-alerts'))
  const heading = await page.locator('.console-title').innerText().catch(() => '')
  log('页面标题为「履约告警」', heading.includes('履约告警'), heading)

  const kpiCount = await page.locator('.kpi-card').count()
  log('SLA 概览 4 项 KPI 渲染', kpiCount === 4, `KPI=${kpiCount}`)

  const rows = page.locator('.el-table__body-wrapper tbody tr')
  const rowCount = await rows.count()
  log('待处理告警列表有数据', rowCount >= 1, `行数=${rowCount}`)
  const firstText = rowCount ? await rows.first().innerText() : ''
  log('列表展示订单号与超时分钟', /PDEMO|ORD|订单/.test(firstText) && /分钟/.test(firstText), firstText.replace(/\s+/g, ' ').slice(0, 80))
  await page.screenshot({ path: path.join(OUT, 'sla-alerts-before.png'), fullPage: true })

  const pendingBefore = await page.locator('.el-table__body-wrapper tbody tr').count()
  await page.locator('.el-table__body-wrapper tbody tr').first().getByText('标记已处理').click()
  await page.waitForTimeout(400)
  const dialogTitle = await page.locator('.el-message-box__title').innerText().catch(() => '')
  log('处理前弹出二次确认', dialogTitle.includes('处理超时告警'), dialogTitle)
  await page.locator('.el-message-box__btns .el-button--primary').click()
  await page.waitForTimeout(1500)

  const emptyHint = await page.locator('.el-empty__description').innerText().catch(() => '')
  const rowCountAfter = await page.locator('.el-table__body-wrapper tbody tr').count()
  log('处理后待处理列表清空', rowCountAfter === 0 || emptyHint.includes('履约状态良好'), `行数=${rowCountAfter} 提示=${emptyHint}`)
  await page.screenshot({ path: path.join(OUT, 'sla-alerts-after.png'), fullPage: true })

  await page.locator('.el-radio-button:has-text("已处理")').click()
  await page.waitForTimeout(1200)
  const handledRows = await page.locator('.el-table__body-wrapper tbody tr').count()
  log('已处理筛选可见处理记录', handledRows === pendingBefore, `已处理=${handledRows} 原待处理=${pendingBefore}`)

  log('全程无 JS 错误 / 接口 4xx-5xx', errors.length === 0, errors.slice(0, 3).join(' | '))

  await browser.close()
  console.log(`\n== 履约告警页验收: ${pass} 通过 / ${fail} 失败 ==`)
  process.exit(fail === 0 ? 0 : 1)
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
