// 惜食盲盒归入「我的活动」页签的 UI 验收：
// 页签存在与默认态、切页签后盲盒管理可用（新建入口保留）、
// ?tab=blind-box 深链、旧路径 /merchant/blind-boxes 跳转、菜单高亮、console 零报错
// 运行：BASE=http://127.0.0.1:3012 node tests/blind_box_activity_tab_verify.cjs
const { chromium } = require('playwright-core')
const fs = require('fs')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/blind-box-tab-v1'
fs.mkdirSync(OUT, { recursive: true })
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'NO_PROXY', 'no_proxy']) process.env[k] = ''

const CANDIDATES = [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
]
const EXEC = CANDIDATES.find((p) => fs.existsSync(p))
const checks = []
const ok = (name, cond, detail = '') => {
  checks.push({ name, pass: !!cond, detail: String(detail).slice(0, 160) })
  console.log(`${cond ? 'PASS' : 'FAIL'} ${name}${cond ? '' : '  ' + String(detail).slice(0, 160)}`)
}

;(async () => {
  if (!EXEC) throw new Error('未找到 Chrome/Edge 可执行文件')
  const browser = await chromium.launch({ executablePath: EXEC, headless: true, args: ['--no-sandbox', '--disable-dev-shm-usage'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const consoleErrors = []
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => consoleErrors.push('PAGEERROR: ' + e.message))

  // 商家登录
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('.submit-btn')
  await page.waitForTimeout(1500)

  // 1) 我的活动：页签存在，默认停在秒杀/预售
  await page.goto(`${BASE}/merchant/activity-mine`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.mine-tabs .el-tabs__item', { timeout: 15000 })
  const tabLabels = await page.locator('.mine-tabs .el-tabs__item').allInnerTexts()
  ok('我的活动含两个活动类型页签',
    tabLabels.some((t) => t.includes('秒杀')) && tabLabels.some((t) => t.includes('惜食盲盒')),
    JSON.stringify(tabLabels))
  const active0 = await page.locator('.mine-tabs .el-tabs__item.is-active').innerText()
  ok('默认页签为秒杀/预售', active0.includes('秒杀'), active0)
  ok('默认页签下活动列表卡片可见', await page.locator('.mine-card').isVisible())
  await page.screenshot({ path: `${OUT}/01-tab-seckill-default.png`, fullPage: true })

  // 2) 切到盲盒页签：管理内容可用，新建入口保留，页面级大标题让位于页签
  await page.locator('.mine-tabs .el-tabs__item', { hasText: '惜食盲盒' }).click()
  await page.waitForSelector('.bb-manage', { timeout: 15000 })
  ok('切页签后盲盒管理渲染', await page.locator('.bb-manage').isVisible())
  ok('盲盒列表有数据（演示盒存在）', (await page.locator('.bb-card').count()) > 0,
    `count=${await page.locator('.bb-card').count()}`)
  ok('「新建盲盒」入口保留可见', await page.locator('button:has-text("新建盲盒")').first().isVisible())
  ok('嵌入态隐藏页面级大标题（避免与页签重复）',
    (await page.locator('.bb-head h2').count()) === 0)
  ok('切页签后 URL 带 tab=blind-box', page.url().includes('tab=blind-box'), page.url())
  await page.screenshot({ path: `${OUT}/02-tab-blindbox-embedded.png`, fullPage: true })

  // 3) 新建盲盒弹窗在页签内可直接打开（编辑入口可用，不是只读占位）
  await page.locator('button:has-text("新建盲盒")').first().click()
  await page.waitForSelector('.el-dialog:has-text("新建盲盒"), .el-dialog:has-text("盲盒")', { timeout: 8000 })
  const dlgText = await page.locator('.el-dialog').first().innerText()
  ok('新建盲盒弹窗字段齐备', ['盲盒名称', '盲盒价', '内含商品', '创建'].every((k) => dlgText.includes(k)), dlgText.replace(/\s+/g, ' ').slice(0, 160))
  await page.screenshot({ path: `${OUT}/03-create-blindbox-dialog.png`, fullPage: true })
  await page.locator('.el-dialog button:has-text("取消")').first().click().catch(() => {})

  // 4) 深链直达：?tab=blind-box 打开即停在盲盒页签
  await page.goto(`${BASE}/merchant/activity-mine?tab=blind-box`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.mine-tabs .el-tabs__item.is-active', { timeout: 15000 })
  const activeDeep = await page.locator('.mine-tabs .el-tabs__item.is-active').innerText()
  ok('深链直达盲盒页签', activeDeep.includes('惜食盲盒'), activeDeep)
  const menuActive = await page.locator('.el-menu-item.is-active').allInnerTexts()
  ok('左侧菜单高亮到「惜食盲盒」', menuActive.some((t) => t.includes('惜食盲盒')), JSON.stringify(menuActive))
  await page.screenshot({ path: `${OUT}/04-deeplink-and-menu.png`, fullPage: true })

  // 5) 旧路径不失效：/merchant/blind-boxes 跳转到活动页签
  await page.goto(`${BASE}/merchant/blind-boxes`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(800)
  ok('旧路径跳转到我的活动的盲盒页签',
    page.url().includes('/merchant/activity-mine') && page.url().includes('tab=blind-box'), page.url())

  ok('全程 console 无报错', consoleErrors.length === 0, JSON.stringify(consoleErrors.slice(0, 3)))

  await browser.close()
  const failed = checks.filter((c) => !c.pass)
  console.log(`\n结果：PASS=${checks.length - failed.length} FAIL=${failed.length}`)
  process.exit(failed.length ? 1 : 0)
})().catch((e) => {
  console.error('验收脚本异常:', e.message)
  process.exit(1)
})
