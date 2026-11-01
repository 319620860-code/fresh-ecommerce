/* P1 功能实测：商家图片编辑器（上传/裁剪/调色/图集）+ 营销模板器 */
const path = require('path')
const os = require('os')
const fs = require('fs')
const { chromium } = require('playwright-core')

const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const BASE = 'http://localhost:8081'
const OUT = path.join(os.tmpdir(), 'p1-verify')
const TEST_IMG = path.join(os.tmpdir(), 'p1-test-apple.png')

fs.mkdirSync(OUT, { recursive: true })

;(async () => {
  const browser = await chromium.launch({
    executablePath: EDGE,
    args: ['--no-sandbox', '--disable-dev-shm-usage']
  })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  page.on('pageerror', (e) => console.log('PAGE ERROR:', e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') console.log('CONSOLE ERROR:', m.text().slice(0, 200))
  })

  // 1. 登录（shop / 123456）
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL('**/home', { timeout: 10000 }).catch(() => {})
  await page.waitForTimeout(1200)
  await page.screenshot({ path: path.join(OUT, '01-home.png') })
  console.log('login ok, url:', page.url())

  // 2. 营销模板器
  await page.goto(BASE + '/merchant/marketing-templates', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  await page.screenshot({ path: path.join(OUT, '02-marketing-templates.png'), fullPage: true })
  // 选择「产地直采」模板 + 绑定第一个商品
  await page.click('.mt-tpl-card:nth-child(3)')
  await page.waitForTimeout(300)
  await page.click('.mt-form .el-select input')
  await page.waitForTimeout(600)
  const opt = page.locator('.el-select-dropdown__item').first()
  if (await opt.count()) {
    await opt.click()
    await page.waitForTimeout(1200)
  }
  await page.screenshot({ path: path.join(OUT, '03-marketing-bound.png'), fullPage: true })
  console.log('marketing templates ok')

  // 3. 商品管理 → 新增商品 → 主图编辑器
  await page.goto(BASE + '/merchant/products', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  await page.screenshot({ path: path.join(OUT, '04-products.png') })
  await page.click('button:has-text("新建商品")')
  await page.waitForTimeout(800)
  // 上传主图（隐藏的 file input）
  await page.setInputFiles('input[type="file"][accept*="jpeg"]', TEST_IMG)
  await page.waitForTimeout(1500)
  await page.screenshot({ path: path.join(OUT, '05-editor-open.png') })
  console.log('editor opened')
  // 应用「鲜亮」预设
  await page.click('.ie-preset:nth-child(2)')
  await page.waitForTimeout(600)
  await page.screenshot({ path: path.join(OUT, '06-editor-vivid.png') })
  // 拖动色温滑块（微调）
  const warmth = page.locator('.ie-row').nth(3).locator('.el-slider__button')
  if (await warmth.count()) {
    const box = await warmth.boundingBox()
    if (box) {
      await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
      await page.mouse.down()
      await page.mouse.move(box.x + 60, box.y + box.height / 2, { steps: 5 })
      await page.mouse.up()
      await page.waitForTimeout(500)
    }
  }
  await page.screenshot({ path: path.join(OUT, '07-editor-adjusted.png') })
  // 确认使用 → 上传回写
  await page.click('.el-dialog button:has-text("确认使用")')
  await page.waitForTimeout(2500)
  await page.screenshot({ path: path.join(OUT, '08-main-uploaded.png') })
  console.log('main image uploaded')
  // 4. 图集批量：多选 2 张 + 统一调色
  await page.setInputFiles('input[type="file"][multiple]', [TEST_IMG, TEST_IMG])
  await page.waitForTimeout(1500)
  await page.screenshot({ path: path.join(OUT, '09-gallery-queue.png'), fullPage: true })
  await page.click('button:has-text("统一调色")')
  await page.waitForTimeout(1200)
  await page.screenshot({ path: path.join(OUT, '10-gallery-editor.png') })
  await page.click('.el-dialog button:has-text("确认使用")')
  await page.waitForTimeout(1200)
  await page.click('button:has-text("上传全部")')
  await page.waitForTimeout(5000)
  await page.screenshot({ path: path.join(OUT, '11-gallery-uploaded.png'), fullPage: true })
  console.log('gallery batch ok')

  await browser.close()
  console.log('ALL DONE')
})().catch((e) => {
  console.error('FATAL:', e.message)
  process.exit(1)
})
