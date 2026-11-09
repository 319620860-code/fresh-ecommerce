/* 验收：平台后台「运维操作」下面的云端备份卡已按要求移除（不应再渲染），
   并顺带对首页/活动页做 JS 错误与 404 冒烟。 */
const { chromium } = require('playwright-core')
const BASE = process.env.BASE || 'http://127.0.0.1:3305'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

async function login(page, u, p) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', u)
  await page.fill('input[type="password"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(2000)
}

;(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage()
  const errs = []
  const nf = []
  page.on('pageerror', (e) => errs.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error' && !/Failed to load resource/.test(m.text())) errs.push('console: ' + m.text()) })
  page.on('response', (r) => { if (r.status() >= 400) nf.push(r.status() + ' ' + r.url().replace(BASE, '')) })

  await login(page, 'admin', '123456')
  await page.goto(BASE + '/admin/dashboard', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)
  const card = page.locator('.cloud-backup-card')
  const cardCount = await card.count()
  const opsVisible = await page.locator('text=运维操作').count()
  console.log(`${cardCount === 0 ? 'PASS' : 'FAIL'} | 云端备份卡已从运维操作下方移除 | 卡片数=${cardCount} 运维卡=${opsVisible}`)
  const todoItems = await page.locator('.todo-item').count()
  const todoArrows = await page.locator('.todo-item .todo-arrow').count()
  const disabledItem = await page.locator('.todo-item.disabled').count()
  console.log(`${todoArrows === todoItems && disabledItem === 0 ? 'PASS' : 'FAIL'} | 待办卡片均可点且带跳转箭头 | 卡片=${todoItems} 箭头=${todoArrows} 禁用=${disabledItem}`)
  await page.screenshot({ path: 'docs/test-report/shots/verify-cloud-backup-card.png', fullPage: false })

  for (const [name, path] of [['首页', '/home'], ['限时促销', '/promotion']]) {
    await page.goto(BASE + path, { waitUntil: 'networkidle' })
    await page.waitForTimeout(1500)
    console.log(`INFO | ${name} ${path} 标题="${(await page.title()).slice(0, 20)}" 正文长度=${(await page.locator('body').innerText()).length}`)
  }
  const badNf = nf.filter((u) => !/^404 \/products\//.test(u))
  console.log(`${errs.length === 0 && badNf.length === 0 ? 'PASS' : 'FAIL'} | 三页零 JS 错误 / 零非预期 4xx | 错误=${errs.length} 请求失败=${badNf.length}`)
  for (const e of errs.slice(0, 4)) console.log('   ' + e.slice(0, 140))
  for (const e of badNf.slice(0, 6)) console.log('   ' + e.slice(0, 140))
  await browser.close()
  process.exit(errs.length === 0 && badNf.length === 0 && cardCount === 0 && todoArrows === todoItems && disabledItem === 0 ? 0 : 1)
})().catch((e) => { console.error('脚本异常：', e.message); process.exit(2) })
