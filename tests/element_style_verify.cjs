// Element Plus 按需样式验收：函数式 toast/confirm、v-loading、el-table 样式必须真实生效
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3121'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'element-style-shots')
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

  const sheets = await page.evaluate(async () => {
    const out = []
    for (const link of document.querySelectorAll('link[rel="stylesheet"]')) {
      const text = await (await fetch(link.href)).text()
      out.push({ name: link.href.split('/').pop(), bytes: text.length })
    }
    return out
  })
  const entryCss = sheets.reduce((s, x) => s + x.bytes, 0)
  log('首屏样式表 < 120KB', entryCss > 0 && entryCss < 120 * 1024, `${sheets.map((x) => x.name + '=' + x.bytes).join(', ')} 合计=${entryCss}`)

  const primary = await page.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--el-color-primary').trim())
  log('Element 基础变量已注入', /^#[0-9a-f]{6}$/i.test(primary), `--el-color-primary=${primary || '(空)'}`)

  // 函数式 ElMessage：错误口令触发接口层 toast
  await page.fill('input[placeholder="用户名 / 手机号"]', 'user')
  await page.fill('input[placeholder="密码"]', 'wrong-password')
  await page.click('button.submit-btn')
  const toast = page.locator('.el-message--error').first()
  await toast.waitFor({ state: 'visible', timeout: 8000 }).catch(() => {})
  const toastStyle = await toast.evaluate((el) => {
    const s = getComputedStyle(el)
    return { bg: s.backgroundColor, radius: s.borderRadius, padding: s.padding }
  }).catch(() => null)
  log('ElMessage 弹出', !!toastStyle && (await toast.isVisible().catch(() => false)))
  log('ElMessage 样式生效', !!toastStyle && toastStyle.bg !== 'rgba(0, 0, 0, 0)' && parseFloat(toastStyle.radius) > 0, JSON.stringify(toastStyle))
  await page.screenshot({ path: path.join(OUT, 'el-message.png') })

  // 正常登录商家
  await page.reload({ waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL(/\/merchant\/dashboard/, { timeout: 15000 }).catch(() => {})
  log('商家登录成功', page.url().includes('/merchant/dashboard'), page.url())

  // ElMessageBox：履约告警二次确认
  await page.goto(BASE + '/merchant/sla-alerts', { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  const pendingRows = await page.locator('.el-table__body-wrapper tbody tr').count()
  log('待处理告警可用于确认框验证', pendingRows >= 1, `行数=${pendingRows}（需全新 PERSIST=0 实例）`)
  if (pendingRows >= 1) {
    await page.locator('.el-table__body-wrapper tbody tr').first().getByText('标记已处理').click()
    const box = page.locator('.el-message-box')
    await box.waitFor({ state: 'visible', timeout: 5000 }).catch(() => {})
    await page.waitForTimeout(500) // 等淡入动画结束，避免截图捕捉到半透明中间态
    const boxStyle = await box.evaluate((el) => {
      const s = getComputedStyle(el)
      const btn = el.querySelector('.el-button')
      return {
        width: s.width,
        bg: s.backgroundColor,
        radius: s.borderRadius,
        btnBg: btn ? getComputedStyle(btn).backgroundColor : ''
      }
    }).catch(() => null)
    log('ElMessageBox 弹出', !!boxStyle)
    log('ElMessageBox 样式生效', !!boxStyle && boxStyle.width === '420px' && boxStyle.bg !== 'rgba(0, 0, 0, 0)' && !!boxStyle.btnBg, JSON.stringify(boxStyle))
    await page.screenshot({ path: path.join(OUT, 'el-message-box.png') })
    await page.locator('.el-message-box__btns .el-button').first().click()
    await page.waitForTimeout(300)
  }

  // v-loading 指令样式 + el-table 表头样式（订单页两者都在）
  await page.goto(BASE + '/merchant/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  const mask = await page.evaluate(() => {
    const el = document.createElement('div')
    el.className = 'el-loading-mask'
    document.body.appendChild(el)
    const s = getComputedStyle(el)
    const out = { bg: s.backgroundColor, display: s.display }
    el.remove()
    return out
  })
  log('v-loading 指令样式生效', mask.bg === 'rgba(255, 255, 255, 0.9)', JSON.stringify(mask))
  const thStyle = await page.locator('.el-table th.el-table__cell').first().evaluate((el) => {
    const s = getComputedStyle(el)
    return { bg: s.backgroundColor, color: s.color }
  }).catch(() => null)
  log('el-table 表头样式生效', !!thStyle && thStyle.bg !== 'rgba(0, 0, 0, 0)', JSON.stringify(thStyle))
  await page.screenshot({ path: path.join(OUT, 'merchant-orders.png'), fullPage: true })

  log('全程无 JS 错误', errors.length === 0, errors.slice(0, 3).join(' | '))

  await browser.close()
  console.log(`\n== Element 按需样式验收: ${pass} 通过 / ${fail} 失败 ==`)
  process.exit(fail === 0 ? 0 : 1)
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
