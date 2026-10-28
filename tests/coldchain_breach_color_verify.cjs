// 冷链温度曲线分段着色验收：
// 1) 温区内曲线保持品牌绿
// 2) 注入超温后，越界段与越界采样点显示为橙色（品牌 accent），不是整条线变红/变绿
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3131'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'coldchain-color-shots')
const PRODUCT_ID = 14
fs.mkdirSync(OUT, { recursive: true })

let pass = 0
let fail = 0
function log(name, ok, extra = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function apiLogin(username) {
  const res = await fetch(BASE + '/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: '123456' })
  })
  const body = await res.json()
  return body.data?.token
}

async function injectBreach(token) {
  const res = await fetch(BASE + `/api/cold-chain/simulate-breach?productId=${PRODUCT_ID}`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` }
  })
  return res.json()
}

async function main() {
  const token = await apiLogin('shop')
  const b1 = await injectBreach(token)
  const b2 = await injectBreach(token)
  log('注入超温采样成功', b1.code === 200 && b2.code === 200)

  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
  const errors = []
  page.on('console', (m) => {
    if (m.type() !== 'error') return
    const t = m.text()
    if (/Failed to load resource/i.test(t)) return
    errors.push('console: ' + t)
  })
  page.on('pageerror', (e) => errors.push('pageerror: ' + String(e)))

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.reload({ waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
  log('商家登录成功', page.url().includes('/merchant'), page.url().replace(BASE, ''))

  await page.goto(BASE + '/merchant/cold-chain', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const milk = page.locator('.probe-card', { hasText: '低温鲜牛奶' }).first()
  log('牛奶探针存在', (await milk.count()) === 1)
  await milk.click()
  await page.waitForTimeout(1200)

  const stats = await page.evaluate(() => {
    const canvas = [...document.querySelectorAll('.chart canvas')].sort(
      (a, b) => b.width * b.height - a.width * a.height
    )[0]
    if (!canvas) return { error: 'no canvas' }
    const data = canvas.getContext('2d').getImageData(0, 0, canvas.width, canvas.height).data
    let orange = 0
    let green = 0
    for (let i = 0; i < data.length; i += 4) {
      if (data[i + 3] < 120) continue
      const r = data[i]
      const g = data[i + 1]
      const b = data[i + 2]
      // 品牌橙 #f59e0b / 品牌绿 #0d8036，含抗锯齿过渡
      if (r >= 220 && g >= 110 && g <= 190 && b <= 90) orange++
      if (r <= 80 && g >= 90 && g <= 170 && b <= 110) green++
    }
    return { orange, green, w: canvas.width, h: canvas.height }
  })
  log('图表画布已渲染', !stats.error && stats.w > 0 && stats.h > 0, JSON.stringify(stats))
  log('合规段保持品牌绿', stats.green > 200, `green=${stats.green}`)
  log('越界段显示橙色', stats.orange > 30, `orange=${stats.orange}`)

  await page.screenshot({ path: path.join(OUT, 'coldchain-breach.png'), fullPage: true })
  log('无前端运行时报错', errors.length === 0, errors.slice(0, 2).join(' | '))

  await browser.close()
  console.log(`\n${pass} passed, ${fail} failed`)
  process.exit(fail ? 1 : 0)
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
