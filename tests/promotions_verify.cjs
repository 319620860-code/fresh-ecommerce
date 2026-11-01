// 促销页 V2 验证：7 场次、预订中页签、分类筛选可用性
// 运行前提：后端已在 8081 运行（部署包）
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = 'http://localhost:8081'
const OUT = 'docs/ui-audit/promotions-v2'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
fs.mkdirSync(OUT, { recursive: true })

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 })
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })

  // ---- 登录 ----
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'user')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(2000)
  console.log('login ->', page.url())

  // ---- 打开促销页 ----
  await page.goto(BASE + '/promotion', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)
  await page.screenshot({ path: path.join(OUT, '00_default.png') })
  await page.screenshot({ path: path.join(OUT, '00_default_full.png'), fullPage: true })

  // ---- 断言 1：场次数量 ----
  const sessionNames = await page.$$eval('.session-item .session-name', (els) => els.map((e) => e.textContent.trim()))
  console.log('场次(' + sessionNames.length + '):', JSON.stringify(sessionNames))
  const hasPresaleOngoing = sessionNames.includes('预订中')
  console.log('存在「预订中」页签:', hasPresaleOngoing ? 'PASS' : 'FAIL')

  // ---- 逐个场次截图，记录每个场次的卡片数与模式 ----
  const items = await page.$$('.session-item')
  const sessionMeta = []
  for (let i = 0; i < items.length; i++) {
    const name = sessionNames[i]
    await items[i].click()
    await page.waitForTimeout(1400)
    const safe = name.replace(/[^\u4e00-\u9fa5a-zA-Z0-9]/g, '')
    await page.screenshot({ path: path.join(OUT, 'session_' + (i + 1) + '_' + safe + '.png') })
    const cards = await page.$$eval('.seckill-card, .presale-card', (els) => els.length)
    const mode = await page.$eval('.promo-banner', (el) => el.className).catch(() => '')
    sessionMeta.push({ index: i, name, cards, isSeckill: mode.includes('seckill') })
    console.log('  场次[' + name + '] 卡片数 =', cards)
  }

  // ---- 断言 2：分类筛选真的能筛（选「进行中」秒杀场，3 个商品） ----
  const idxOngoing = sessionMeta.findIndex((m) => m.name === '进行中' && m.cards >= 2)
  if (idxOngoing >= 0) {
    await (await page.$$('.session-item'))[idxOngoing].click()
    await page.waitForTimeout(1400)
    const catButtons = await page.$$('.category-tabs .el-radio-button')
    const catLabels = []
    for (const b of catButtons) {
      catLabels.push((await b.textContent()).replace(/\s+/g, ' ').trim())
    }
    console.log('可见品类按钮:', JSON.stringify(catLabels))

    const total = await page.$$eval('.seckill-card, .presale-card', (els) => els.length)
    console.log('「全部」卡片数 =', total)

    // 逐个点非「全部」的品类，统计卡片数并截图
    let sum = 0
    let ok = true
    for (const b of catButtons) {
      const label = (await b.textContent()).replace(/\s+/g, ' ').trim()
      if (label.startsWith('全部')) continue
      await b.click()
      await page.waitForTimeout(900)
      const n = await page.$$eval('.seckill-card, .presale-card', (els) => els.length)
      sum += n
      // 每个非「全部」品类必须有卡片（否则该按钮不该出现）
      if (n === 0) ok = false
      console.log('  品类[' + label + '] 卡片数 =', n)
      await page.screenshot({ path: path.join(OUT, 'filter_' + label.replace(/[^\u4e00-\u9fa5]/g, '') + '.png') })
    }
    console.log('各品类卡片数合计 =', sum, sum === total ? '(= 全部，PASS)' : '(!= 全部，FAIL)')
    console.log('每个可见品类都有商品:', ok ? 'PASS' : 'FAIL')

    // 点回「全部」验证恢复
    const allBtn = (await page.$$('.category-tabs .el-radio-button')).find(async (b) => (await b.textContent()).startsWith('全部'))
    if (allBtn) { await allBtn.click(); await page.waitForTimeout(900) }
    const restored = await page.$$eval('.seckill-card, .presale-card', (els) => els.length)
    console.log('切回「全部」卡片数 =', restored, restored === total ? 'PASS' : 'FAIL')
    await page.screenshot({ path: path.join(OUT, 'filter_all_restored.png') })
  } else {
    console.log('未找到「进行中」场次，跳过分类筛选断言')
  }

  // ---- 移动端促销页 ----
  const mctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2 })
  const mp = await mctx.newPage()
  mp.on('pageerror', (e) => errors.push('m pageerror: ' + e.message))
  mp.on('console', (m) => { if (m.type() === 'error') errors.push('m console: ' + m.text()) })
  await mp.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await mp.evaluate(() => localStorage.clear())
  await mp.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await mp.fill('input[placeholder^="用户名"]', 'user')
  await mp.fill('input[placeholder="密码"]', '123456')
  await mp.click('button.submit-btn')
  await mp.waitForTimeout(2000)
  await mp.goto(BASE + '/promotion', { waitUntil: 'networkidle' })
  await mp.waitForTimeout(2200)
  await mp.screenshot({ path: path.join(OUT, 'm_promotion.png') })
  await mp.screenshot({ path: path.join(OUT, 'm_promotion_full.png'), fullPage: true })

  await browser.close()
  fs.writeFileSync(path.join(OUT, 'errors.json'), JSON.stringify(errors, null, 2))
  console.log('errors:', errors.length)
  errors.slice(0, 10).forEach((e) => console.log('  ', e))
}
main().catch((e) => { console.error(e); process.exit(1) })
