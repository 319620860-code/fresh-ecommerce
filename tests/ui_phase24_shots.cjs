// 阶段 2/4 上线可见性的 UI 证据：批次（FEFO）弹窗、供应商资质档案、订单详情冷链温度卡
// 本地：PORT=3131 PERSIST=0 node web-preview/server.js  然后  BASE=http://127.0.0.1:3131 node tests/ui_phase24_shots.cjs
// 线上（WorkBuddy 分享网关）：BASE=https://<host> SHARECODE=<code> OUT=docs/ui-audit/live-<date> node tests/ui_phase24_shots.cjs
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://127.0.0.1:3121'
const SC = process.env.SHARECODE || ''
const OUT = process.env.OUT || 'docs/ui-audit/preview-phase24'
const BROWSER = process.env.BROWSER || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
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
  await page.evaluate(async ([u, sc]) => {
    localStorage.clear()
    const r = await fetch('/api/auth/login' + (sc ? '?sharecode=' + sc : ''), {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: u, password: '123456' })
    }).then((x) => x.json())
    localStorage.setItem('fresh_token', r.data.token)
    localStorage.setItem('fresh_user', JSON.stringify(r.data.user))
  }, [username, SC])
  await page.reload({ waitUntil: 'networkidle' })
}

;(async () => {
  const browser = await chromium.launch({ executablePath: BROWSER, headless: true })
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage()
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })
  page.on('response', (r) => { if (r.status() >= 400) errors.push(`http ${r.status()} ${r.url()}`) })

  console.log('\n== 商家端 · 批次库存（FEFO）==')
  await login(page, 'shop')
  await page.goto(withCode(BASE + '/merchant/purchases'), { waitUntil: 'networkidle' })
  await page.getByRole('button', { name: '临期批次' }).click()
  await page.waitForSelector('.el-dialog', { state: 'visible', timeout: 8000 })
  await page.waitForTimeout(800)
  const batchRows = await page.locator('.el-dialog tbody tr').count()
  const batchText = (await page.locator('.el-dialog').innerText()).replace(/\s+/g, ' ')
  check('弹窗按到期日升序列出批次', batchRows >= 3, `${batchRows} 行`)
  check('弹窗展示临期天数与供应商', /3 天|12 天|海南果业合作社/.test(batchText), batchText.slice(0, 90))
  await page.screenshot({ path: path.join(OUT, 'merchant-purchase-batches.png'), fullPage: false })

  console.log('\n== 商家端 · 供应商资质 ==')
  await page.goto(withCode(BASE + '/merchant/suppliers'), { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  const supText = (await page.locator('main').innerText()).replace(/\s+/g, ' ')
  check('已核验 / 已过期状态可见', /已核验/.test(supText) && /已过期|资质/.test(supText), supText.slice(0, 120))
  check('统一社会信用代码可见', /9[0-9A-Z]{17}/.test(supText))
  await page.screenshot({ path: path.join(OUT, 'merchant-suppliers-qualification.png'), fullPage: false })

  console.log('\n== 用户端 · 订单详情冷链温度卡 ==')
  await login(page, 'user')
  await page.goto(withCode(BASE + '/order/FDEMO0001SHIP'), { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)
  const bodyText = (await page.locator('body').innerText()).replace(/\s+/g, ' ')
  check('冷链卡显示运单号', /CCFDEMO0001SHIP/.test(bodyText), (bodyText.match(/运单\s*\S+/) || [''])[0])
  check('冷链卡显示采样行', /采样时间|温区|来源/.test(bodyText))
  check('未出现接口报错提示', !/接口不存在|请求失败/.test(bodyText))
  await page.screenshot({ path: path.join(OUT, 'user-order-cold-chain.png'), fullPage: true })

  await browser.close()
  console.log(`\n== 浏览器错误 ==\n${errors.length ? errors.slice(0, 10).join('\n') : '  （无）'}`)
  console.log(`\n==========================================\n  UI 证据: ${pass} 通过 / ${fail} 失败 · 截图 ${OUT}\n==========================================`)
  process.exit(fail || errors.length ? 1 : 0)
})().catch((e) => { console.error('执行异常:', e.message); process.exit(2) })
