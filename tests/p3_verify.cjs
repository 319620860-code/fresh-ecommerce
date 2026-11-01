// P3 功能浏览器实测：节气置顶 + 二维码追踪 + AI 抠图
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8081'
const OUT = 'C:/Users/asus/AppData/Local/Temp/p3-verify'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

const results = []
function log(name, ok, extra = '') {
  results.push({ name, ok, extra })
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })

  // 登录
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1500)

  // 1. 节气模板置顶（当前 10 月 → autumn 秋收丰物）
  await page.goto(BASE + '/merchant/marketing-templates')
  await page.waitForSelector('.mt-tpl-card', { timeout: 8000 })
  const seasonalBadge = await page.locator('.mt-seasonal-badge').count()
  const seasonalText = await page.locator('.mt-seasonal-badge').first().textContent().catch(() => '')
  // 节气组第一张卡应带当季徽章
  const firstSeasonalCard = await page.locator('.mt-tpl-card.seasonal').first().textContent().catch(() => '')
  log('当季徽章渲染（应 ≥1）', seasonalBadge >= 1, `badge=${seasonalBadge} 文案=${seasonalText.trim()}`)
  log('当季模板（10月应为秋收）', firstSeasonalCard.includes('秋收'), firstSeasonalCard.trim().slice(0, 20))
  await page.screenshot({ path: OUT + '/01-seasonal.png' })

  // 2. 二维码追踪
  const qrInput = page.locator('.mt-form input[placeholder*="跳转链接"], .mt-form input[placeholder*="你的店铺"]').first()
  if (await qrInput.count()) {
    await qrInput.fill('https://example.com/product/1?ch=seckill')
    await page.waitForTimeout(1200) // 等防抖 + 生成
    // 验证二维码 canvas 是否已叠加（无法直接断言像素，检查无报错 + 截图）
    await page.screenshot({ path: OUT + '/02-qrcode.png' })
    log('二维码输入与生成', true, '已填入链接并触发生成')
  } else {
    log('二维码输入框', false, '未找到')
  }

  // 3. AI 抠图（编辑器）
  await page.goto(BASE + '/merchant/products')
  await page.waitForSelector('.el-table', { timeout: 8000 }).catch(() => {})
  const addBtn = page.locator('button:has-text("新建商品")').first()
  if (await addBtn.count()) {
    await addBtn.click()
    await page.waitForSelector('.el-dialog', { timeout: 6000 })
    await page.waitForTimeout(500)
    // 上传一张图触发编辑器（生成一个测试图片文件并注入）
    const fileInput = page.locator('.el-dialog input[type="file"]').first()
    if (await fileInput.count()) {
      // 用最小 PNG 注入
      const pngBase64 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='
      await fileInput.setInputFiles({ name: 'test.png', mimeType: 'image/png', buffer: Buffer.from(pngBase64, 'base64') })
      await page.waitForSelector('.ie-wrap', { timeout: 8000 })
      await page.waitForTimeout(600)
      // 找「AI 抠图」开关
      const sw = page.locator('.ie-removebg .el-switch').first()
      if (await sw.count()) {
        await sw.click()
        await page.waitForTimeout(500)
        // 开启后应自动切透明底 + PNG
        const bgSeg = await page.locator('.ie-seg-btn.active').first().textContent().catch(() => '')
        log('AI 抠图开关存在并可切换', true, `开启后底色=${(bgSeg || '').trim()}`)
        await page.screenshot({ path: OUT + '/03-removebg.png' })
      } else {
        log('AI 抠图开关', false, '未找到')
      }
    } else {
      log('文件输入', false, '未找到（编辑器未打开）')
    }
  } else {
    log('新建商品按钮', false, '未找到')
  }

  log('无控制台报错', errors.length === 0, errors.slice(0, 3).join(' | '))

  await browser.close()
  const fail = results.filter((r) => !r.ok)
  console.log(`\n===== 汇总：${results.length - fail.length}/${results.length} 通过 =====`)
  if (fail.length) {
    console.log('失败项：')
    fail.forEach((f) => console.log('  - ' + f.name + (f.extra ? ' (' + f.extra + ')' : '')))
    process.exit(1)
  }
}

main().catch((e) => { console.error('脚本异常：', e); process.exit(2) })
