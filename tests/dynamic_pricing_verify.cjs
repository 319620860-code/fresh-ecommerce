const { chromium } = require('playwright-core')
const fs = require('fs')

// 防止沙箱 HTTP 代理劫持 localhost
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'ALL_PROXY', 'all_proxy']) {
  delete process.env[k]
}

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/dynamic-pricing-v1'
fs.mkdirSync(OUT, { recursive: true })

async function main() {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    args: ['--no-sandbox']
  })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()) })
  page.on('pageerror', (e) => errors.push(String(e)))

  const summary = { steps: [], consoleErrors: 0 }

  // 1. 商家登录
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL('**/merchant/**', { timeout: 15000 })
  summary.steps.push('merchant login OK')

  // 2. 进入智能定价页
  await page.goto(BASE + '/merchant/dynamic-pricing', { waitUntil: 'networkidle' })
  await page.waitForSelector('.el-table', { timeout: 15000 })
  await page.waitForTimeout(800)
  await page.screenshot({ path: `${OUT}/01-pricing-page.png` })

  // 3. 找第一个带可编辑价格输入框的行
  const rows = page.locator('.el-table__body-wrapper .el-table__row')
  const count = await rows.count()
  let target = -1
  for (let i = 0; i < count; i++) {
    const input = rows.nth(i).locator('input')
    if (await input.count() > 0) {
      target = i
      break
    }
  }
  if (target < 0) {
    console.log(JSON.stringify({ ...summary, error: 'no editable price input found' }, null, 2))
    await browser.close()
    process.exit(2)
  }
  const input = rows.nth(target).locator('input')
  const before = await input.inputValue()
  summary.steps.push(`found editable input at row ${target}, default value=${before}`)

  // 4. 改价：改成比建议价低 10%（保证不超过原价上限）
  const newVal = (parseFloat(before) * 0.9).toFixed(2)
  await input.fill(String(newVal))
  await input.press('Enter')
  await page.waitForTimeout(300)
  const after = await input.inputValue()
  summary.editedFrom = before
  summary.editedTo = after
  summary.editApplied = (after === newVal)
  await page.screenshot({ path: `${OUT}/02-price-edited.png` })

  // 5. 点该行的「采纳」
  await rows.nth(target).locator('button:has-text("采纳")').click()
  await page.waitForSelector('.el-message-box', { timeout: 8000 })
  // 确认弹窗里应出现我们改后的价格
  const boxText = await page.locator('.el-message-box').innerText()
  summary.confirmShowsEditedPrice = boxText.includes(newVal)
  await page.screenshot({ path: `${OUT}/03-confirm-dialog.png` })
  await page.locator('.el-message-box button:has-text("确定")').click()

  // 6. 等待成功 toast
  await page.waitForSelector('.el-message--success', { timeout: 8000 })
  const toast = await page.locator('.el-message--success').last().innerText()
  summary.adoptToast = toast
  await page.waitForTimeout(800)
  await page.screenshot({ path: `${OUT}/04-after-adopt.png` })

  summary.consoleErrors = errors.length
  summary.pass = summary.editApplied && summary.confirmShowsEditedPrice && /已采纳/.test(toast) && errors.length === 0
  console.log(JSON.stringify(summary, null, 2))
  await browser.close()
  process.exit(summary.pass ? 0 : 1)
}

main().catch((e) => {
  console.error('SCRIPT ERROR', e)
  process.exit(3)
})
