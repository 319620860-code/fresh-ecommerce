// 针对 UI 遍历中「点击超时」的三个元素做定点复检
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8081'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

async function login(page, u, p) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
}

;(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()

  // 1) 商品列表分页
  await login(page, 'user', '123456')
  await page.goto(BASE + '/products?page=1', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const totalTxt = await page.locator('.el-pagination').innerText().catch(() => '(无分页)')
  const nextBtn = page.locator('.el-pagination .btn-next')
  const cnt = await nextBtn.count()
  let clickable = false
  let note = ''
  if (cnt) {
    const disabled = await nextBtn.evaluate((el) => el.disabled || el.classList.contains('is-disabled')).catch(() => null)
    const box = await nextBtn.boundingBox()
    const covered = await page.evaluate(() => {
      const el = document.querySelector('.el-pagination .btn-next')
      if (!el) return 'no-el'
      const r = el.getBoundingClientRect()
      const top = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)
      return top === el || el.contains(top) ? 'ok' : (top ? top.className.toString().slice(0, 40) : 'null')
    })
    note = `count=${cnt} disabled=${disabled} box=${box ? Math.round(box.width) + 'x' + Math.round(box.height) : 'null'} topElement=${covered}`
    try {
      await nextBtn.click({ timeout: 3000 })
      await page.waitForTimeout(1200)
      clickable = true
      note += ' → 点击成功'
    } catch (e) {
      note += ' → 点击失败: ' + e.message.split('\n')[0]
    }
  }
  console.log('分页：' + totalTxt.replace(/\n/g, ' ') + ' | ' + note)

  // 2) 促销页「立即预约」
  await page.goto(BASE + '/promotion?type=presale', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  const presaleBtn = page.locator('button:has-text("立即预约")').first()
  const pCnt = await presaleBtn.count()
  let pNote = `count=${pCnt}`
  if (pCnt) {
    const info = await presaleBtn.evaluate((el) => {
      const r = el.getBoundingClientRect()
      const top = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)
      return {
        disabled: el.disabled || el.classList.contains('is-disabled'),
        rect: [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)],
        top: top ? (top.className || top.tagName).toString().slice(0, 50) : 'null'
      }
    })
    pNote += ' ' + JSON.stringify(info)
    try {
      await presaleBtn.click({ timeout: 3000 })
      await page.waitForTimeout(1200)
      pNote += ' → 点击成功'
    } catch (e) {
      pNote += ' → 点击失败: ' + e.message.split('\n')[0]
    }
  }
  console.log('预售按钮：' + pNote)

  // 3) 商家评价「回复」
  await login(page, 'shop', '123456')
  await page.goto(BASE + '/merchant/reviews', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  const replyBtn = page.locator('button:has-text("回复")').first()
  const rCnt = await replyBtn.count()
  let rNote = `count=${rCnt}`
  if (rCnt) {
    const info = await replyBtn.evaluate((el) => {
      const r = el.getBoundingClientRect()
      const top = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)
      return {
        disabled: el.disabled || el.classList.contains('is-disabled'),
        rect: [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)],
        top: top ? (top.className || top.tagName).toString().slice(0, 50) : 'null'
      }
    })
    rNote += ' ' + JSON.stringify(info)
    try {
      await replyBtn.click({ timeout: 3000 })
      await page.waitForTimeout(1000)
      const dialog = await page.locator('.el-dialog:visible').count()
      rNote += ' → 点击成功, 弹窗数=' + dialog
    } catch (e) {
      rNote += ' → 点击失败: ' + e.message.split('\n')[0]
    }
  }
  console.log('回复按钮：' + rNote)

  await browser.close()
})()
