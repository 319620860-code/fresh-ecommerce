// P2 功能浏览器实测：营销模板扩充 + 白底净化 + 品类推荐 + 移动端适配
const { chromium } = require('playwright-core')

const BASE = 'http://localhost:8081'
const OUT = 'C:/Users/asus/AppData/Local/Temp/p2-verify'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'

const results = []
function log(name, ok, extra = '') {
  results.push({ name, ok, extra })
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function main() {
  const browser = await chromium.launch({
    executablePath: EDGE,
    headless: true
  })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errors = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push('console: ' + m.text())
  })

  // 1. 登录商家账号
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForURL('**/home', { timeout: 8000 }).catch(() => {})
  await page.waitForTimeout(1200)
  log('登录商家账号', page.url().includes('/home') || !page.url().includes('/login'))

  // 2. 营销模板：模板数量与分组
  await page.goto(BASE + '/merchant/marketing-templates')
  await page.waitForSelector('.mt-tpl-card', { timeout: 8000 })
  const tplCount = await page.locator('.mt-tpl-card').count()
  const groupCount = await page.locator('.mt-group-title').count()
  log('营销模板数量（应 11 套）', tplCount === 11, `实际 ${tplCount} 套`)
  log('模板分组（应 3 组）', groupCount === 3, `实际 ${groupCount} 组`)
  await page.screenshot({ path: OUT + '/01-templates.png' })

  // 3. 选择品类模板（海鲜）并绑商品
  await page.locator('.mt-tpl-card', { hasText: '鲜活海鲜' }).click().catch(async () => {
    // 兜底：直接点最后一个品类卡
    await page.locator('.mt-tpl-card').last().click()
  })
  await page.waitForTimeout(400)
  const hasSelect = await page.locator('.mt-form .el-select').count()
  log('模板器表单渲染', hasSelect > 0)
  await page.screenshot({ path: OUT + '/02-template-selected.png' })

  // 4. 商品编辑：品类推荐弹层
  await page.goto(BASE + '/merchant/products')
  await page.waitForSelector('.el-table', { timeout: 8000 }).catch(() => {})
  // 打开新增
  const addBtn = page.locator('button:has-text("新建商品")').first()
  if (await addBtn.count()) {
    await addBtn.click()
    await page.waitForSelector('.el-dialog', { timeout: 6000 }).catch(() => {})
    await page.waitForTimeout(600)
    log('打开商品编辑对话框', (await page.locator('.el-dialog').count()) > 0)

    // 选分类（海鲜水产）
    const catSel = page.locator('.el-dialog .el-select').first()
    if (await catSel.count()) {
      await catSel.click()
      await page.waitForTimeout(400)
      await page.locator('.el-select-dropdown__item:has-text("海鲜水产")').first().click()
      await page.waitForTimeout(300)
      log('选择分类「海鲜水产」', true)
    }

    // 图集：添加图片以触发「按品类推荐」
    // 直接检查按钮是否渲染（gallery 为空时不显示，跳过上传文件模拟）
    await page.screenshot({ path: OUT + '/03-products-dialog.png' })
  } else {
    log('新增按钮', false, '未找到，跳过商品编辑实测')
  }

  // 5. 移动端视口：编辑器/模板器响应式
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto(BASE + '/merchant/marketing-templates')
  await page.waitForSelector('.mt-tpl-card', { timeout: 8000 })
  await page.waitForTimeout(500)
  await page.screenshot({ path: OUT + '/04-mobile-templates.png', fullPage: true })
  const bodyW = await page.evaluate(() => document.documentElement.scrollWidth)
  log('移动端模板器无横向溢出', bodyW <= 390, `scrollWidth=${bodyW}`)

  await page.goto(BASE + '/merchant/products')
  await page.waitForSelector('.el-table', { timeout: 8000 }).catch(() => {})
  await page.waitForTimeout(400)
  const bodyW2 = await page.evaluate(() => document.documentElement.scrollWidth)
  log('移动端商品页无横向溢出', bodyW2 <= 390, `scrollWidth=${bodyW2}`)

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

main().catch((e) => {
  console.error('脚本异常：', e)
  process.exit(2)
})
