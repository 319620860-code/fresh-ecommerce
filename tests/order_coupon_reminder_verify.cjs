// 结算页未选券提醒验收：行内提示 → 展开券下拉 → 提交二次确认 → 选券后提醒消失
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3131'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'coupon-reminder-shots')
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

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.reload({ waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', 'user')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  log('用户登录成功', !page.url().includes('/login'), page.url().replace(BASE, ''))

  await page.goto(BASE + '/order/confirm?productId=14&quantity=1', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)

  const reminder = page.locator('.coupon-reminder')
  const reminderVisible = await reminder.isVisible().catch(() => false)
  log('未选券时出现行内提醒', reminderVisible)
  if (reminderVisible) {
    log('提醒文案含可用券张数', /有 \d+ 张可用优惠券未使用/.test(await reminder.innerText()))
    await reminder.scrollIntoViewIfNeeded()
    await page.waitForTimeout(300)
  }
  await page.screenshot({ path: path.join(OUT, '01-reminder.png') })

  const dropdown = page
    .locator('.el-select-dropdown')
    .filter({ has: page.locator('.el-select-dropdown__item') })
    .first()
  log('初始未展开券下拉', !(await dropdown.isVisible().catch(() => false)))
  if (reminderVisible) {
    await reminder.getByText('去选择').click()
    await page.waitForTimeout(400)
  }
  log('点「去选择」展开券下拉', await dropdown.isVisible().catch(() => false))
  const optionCount = await dropdown.locator('.el-select-dropdown__item').count()
  log('下拉含可选项', optionCount >= 1, `选项=${optionCount}`)
  await page.screenshot({ path: path.join(OUT, '02-dropdown.png') })

  // 先收起下拉，再提交
  await page.locator('.page-title').click()
  await page.waitForTimeout(300)
  await page.locator('button:has-text("提交订单")').click()
  const box = page.locator('.el-message-box')
  await box.waitFor({ state: 'visible', timeout: 5000 }).catch(() => {})
  await page.waitForTimeout(400)
  const boxVisible = await box.isVisible().catch(() => false)
  log('未选券提交弹出二次确认', boxVisible)
  if (boxVisible) {
    const text = await box.innerText()
    log('确认文案说明券未使用', /可用优惠券未使用/.test(text), text.replace(/\s+/g, ' ').slice(0, 80))
    log('提供「去使用 / 仍要提交」', /去使用/.test(text) && /仍要提交/.test(text))
    await page.screenshot({ path: path.join(OUT, '03-confirm.png') })
    await box.getByText('去使用', { exact: true }).click()
    await page.waitForTimeout(500)
    log(
      '点「去使用」回到结算页且未下单',
      page.url().includes('/order/confirm') &&
        !(await page.locator('.pay-dialog').isVisible().catch(() => false))
    )
  }

  // 选一张券 → 提醒消失
  if (optionCount >= 1) {
    if (!(await dropdown.isVisible().catch(() => false))) {
      if (await reminder.isVisible().catch(() => false)) await reminder.getByText('去选择').click()
      else await page.locator('.promo-row .el-select').first().click()
      await page.waitForTimeout(400)
    }
    await page.locator('.el-select-dropdown__item').first().click()
    await page.waitForTimeout(900)
    await page.locator('.page-title').click()
    await page.waitForTimeout(300)
    log('选券后提醒消失', !(await reminder.isVisible().catch(() => false)))
    await page.screenshot({ path: path.join(OUT, '04-selected.png') })

    await page.locator('button:has-text("提交订单")').click()
    await page.waitForTimeout(1500)
    const couponConfirm = await page
      .locator('.el-message-box:has-text("可用优惠券未使用")')
      .isVisible()
      .catch(() => false)
    log('已选券提交不再弹券确认', !couponConfirm)
    log('已选券提交进入收银台', await page.locator('.pay-dialog').isVisible().catch(() => false))
    await page.screenshot({ path: path.join(OUT, '05-payment.png') })
  }

  log('页面无 JS 错误', errors.length === 0, errors.slice(0, 2).join(' | '))

  await browser.close()
  console.log(`\n合计 ${pass} 通过 / ${fail} 失败`)
  process.exit(fail ? 1 : 0)
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
