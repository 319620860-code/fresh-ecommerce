// 验证商家端订单详情商品图片渲染修复
const { chromium } = require('playwright-core')
const fs = require('fs')

const BASE = 'http://localhost:8081'
const OUT = 'docs/test-report/shots'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })

  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(2000)

  await page.goto(BASE + '/merchant/orders', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)

  // 点击第一行的「详情」
  const detailBtn = page.locator('button:has-text("详情"), .el-table button:has-text("订单详情")').first()
  await detailBtn.click()
  await page.waitForSelector('.el-drawer', { timeout: 8000 })
  await page.waitForTimeout(1500)

  const imgCount = await page.locator('.el-drawer .oi-img').count()
  const emojiCount = await page.locator('.el-drawer .oi-emoji').count()
  const imgSrc = await page.locator('.el-drawer .oi-img').first().getAttribute('src').catch(() => '')
  const loaded = await page.evaluate(() => {
    const im = document.querySelector('.el-drawer .oi-img')
    return im ? { complete: im.complete, w: im.naturalWidth, h: im.naturalHeight } : null
  })
  // 检查是否还有裸文本路径
  const rawText = await page.locator('.el-drawer').innerText().catch(() => '')

  console.log('img 元素数:', imgCount)
  console.log('emoji 元素数:', emojiCount)
  console.log('img src:', imgSrc)
  console.log('图片加载状态:', JSON.stringify(loaded))
  console.log('是否残留裸路径文本:', /\/products\/[^\s]+\.(jpg|png)/.test(rawText) ? '是（异常）' : '否（正常）')

  await page.screenshot({ path: OUT + '/54_order_detail_img_fixed.png' })

  const pass = imgCount > 0 && loaded && loaded.w > 0 && !/\/products\/[^\s]+\.(jpg|png)/.test(rawText)
  console.log(pass ? '\nPASS 订单详情商品图片渲染正常' : '\nFAIL 图片渲染异常')

  await browser.close()
}

main().catch((e) => { console.error(e); process.exit(1) })