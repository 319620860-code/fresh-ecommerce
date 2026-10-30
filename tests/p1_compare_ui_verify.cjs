/**
 * 商品对比 UI 验收：商品页「加入对比」→ 浮条 → 对比页矩阵（差异高亮）。
 * 用法：node tests/p1_compare_ui_verify.cjs [baseUrl]
 * 输出：docs/ui-audit/p1-compare-v1/*.png + result.json
 */
const { chromium } = require('playwright-core')
const fs = require('fs')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3197'
const OUT = 'docs/ui-audit/p1-compare-v1'
fs.mkdirSync(OUT, { recursive: true })

for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'NO_PROXY', 'no_proxy']) {
  process.env[k] = ''
}
const CHROME = process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const result = { steps: [], consoleErrors: [] }
const step = (name, ok, detail) => {
  result.steps.push({ name, ok, detail })
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' — ' + detail : ''}`)
}

;(async () => {
  const browser = await chromium.launch({ executablePath: CHROME, args: ['--no-sandbox'] })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  page.on('console', (m) => { if (m.type() === 'error') result.consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => result.consoleErrors.push('PAGEERROR: ' + e.message))

  // 1) 商品 1 加入对比
  await page.goto(`${BASE}/product/1`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(600)
  const addBtn = page.locator('button:has-text("加入对比")').first()
  step('商品页出现「加入对比」按钮', (await addBtn.count()) > 0)
  await addBtn.click()
  await page.waitForTimeout(400)
  step('浮条显示已选 1 件', (await page.locator('.compare-bar').count()) > 0 &&
    (await page.locator('.compare-bar').innerText()).includes('已选 1 件'))
  const goBtn = page.locator('.compare-bar button:has-text("去对比")')
  step('不足 2 件时「去对比」禁用', await goBtn.isDisabled())
  await page.screenshot({ path: `${OUT}/01-add-first.png` })

  // 2) 商品 3 加入对比 → 去对比
  await page.goto(`${BASE}/product/3`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(600)
  await page.locator('button:has-text("加入对比")').first().click()
  await page.waitForTimeout(400)
  const barText = await page.locator('.compare-bar').innerText()
  step('浮条显示已选 2 件', barText.includes('已选 2 件'), barText.replace(/\s+/g, ' '))
  await page.locator('.compare-bar button:has-text("去对比")').click()
  await page.waitForTimeout(1500)
  step('跳转到对比页', page.url().includes('/compare'), page.url())
  const grid = page.locator('.compare-grid')
  step('对比矩阵渲染', (await grid.count()) > 0)
  const cols = await page.locator('.cg-product').count()
  step('两列商品', cols === 2, `cols=${cols}`)
  const diffRows = await page.locator('.cg-label.diff').count()
  step('存在差异高亮行', diffRows > 0, `diffRows=${diffRows}`)
  const labels = await page.locator('.cg-label').allTextContents()
  step('参数行包含价格/产地/保质期',
    labels.some((t) => t.includes('价格')) && labels.some((t) => t.includes('产地')) &&
    labels.some((t) => t.includes('保质期')), labels.slice(0, 5).join('|'))
  await page.screenshot({ path: `${OUT}/02-compare-matrix.png`, fullPage: true })

  // 3) 移出一件 → 回到不足 2 件提示
  await page.locator('.cg-product button:has-text("移出对比")').first().click()
  await page.waitForTimeout(800)
  const emptyTip = page.locator('text=少于 2 件商品')
  step('移出后提示少于 2 件', (await emptyTip.count()) > 0)

  step('无前端控制台错误', result.consoleErrors.length === 0, result.consoleErrors.slice(0, 3).join(' | '))
  fs.writeFileSync(`${OUT}/result.json`, JSON.stringify(result, null, 2))
  await browser.close()
  const failed = result.steps.filter((s) => !s.ok).length
  console.log(`\nSUMMARY: ${result.steps.length - failed}/${result.steps.length} PASS, consoleErrors=${result.consoleErrors.length}`)
  process.exit(failed ? 1 : 0)
})().catch((e) => {
  console.error('FATAL', e)
  process.exit(2)
})
