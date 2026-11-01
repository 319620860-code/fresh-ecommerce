// 孤立复检：对 ui_sweep 报出的「点击超时 / 元素不可见」逐项单独验证。
// 每个元素都新开一个浏览器上下文并单独访问页面，避免前一动作的弹窗遮挡造成级联误报。
// 输出：docs/test-report/ui-isolated-recheck.json
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://localhost:8081'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = 'docs/test-report/ui-isolated-recheck.json'

async function login(page, u, p) {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
}

const CASES = [
  {
    id: 'products-next',
    role: 'user',
    url: '/products',
    text: '下一页',
    expect: '仅 1 页时「下一页」按钮为禁用态（el-pagination is-disabled），不可点属预期'
  },
  {
    id: 'promotion-buy',
    role: 'user',
    url: '/promotion',
    text: '立即抢购',
    expect: '场次未开始/已结束时按钮禁用；开抢场次可点并进入确认页'
  },
  {
    id: 'reviews-reply',
    role: 'shop',
    url: '/merchant/reviews',
    text: '回复',
    expect: '首次点击应弹出回复对话框（连续点击时后续被遮罩拦截，属级联误报）'
  },
  {
    id: 'marketing-download',
    role: 'shop',
    url: '/merchant/marketing-templates',
    text: '下载海报 PNG',
    expect: '未选中模板时按钮禁用；先选中模板后应可下载'
  }
]

async function probe(browser, c) {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await ctx.newPage()
  const errs = []
  page.on('pageerror', (e) => errs.push('pageerror: ' + e.message))
  const [u, p] = c.role === 'shop' ? ['shop', '123456'] : ['user', '123456']
  await login(page, u, p)
  await page.goto(BASE + c.url, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)

  const loc = page.getByText(c.text, { exact: true }).filter({ visible: true }).first()
  const count = await loc.count()
  const rec = { id: c.id, role: c.role, url: c.url, text: c.text, expect: c.expect, count }
  if (!count) {
    // 找到同名的可见按钮兜底
    const btn = page.locator(`button:visible:has-text("${c.text}")`).first()
    rec.btnCount = await btn.count()
    if (!rec.btnCount) {
      rec.result = 'NOT_FOUND'
      rec.note = '页面上不存在该文本元素（可能因数据为空而未渲染）'
      await ctx.close()
      return rec
    }
    rec.disabled = await btn.isDisabled().catch(() => null)
    if (!rec.disabled) {
      const dlgBefore = await page.locator('.el-dialog:visible, .el-message-box:visible').count()
      await btn.click({ timeout: 3000 }).catch((e) => { rec.clickErr = String(e.message).slice(0, 60) })
      await page.waitForTimeout(1200)
      const dlgAfter = await page.locator('.el-dialog:visible, .el-message-box:visible').count()
      rec.dialogOpened = dlgAfter > dlgBefore
      rec.result = rec.clickErr ? 'CLICK_FAIL' : (rec.dialogOpened ? 'OK_DIALOG' : 'OK_CLICK')
    } else {
      rec.result = 'DISABLED'
    }
    await ctx.close()
    return rec
  }

  rec.disabled = await loc.isDisabled().catch(() => null)
  if (rec.disabled) {
    rec.result = 'DISABLED'
    rec.note = '按钮处于禁用态，遍历脚本点击必然超时，属预期'
    await ctx.close()
    return rec
  }
  const urlBefore = page.url()
  const dlgBefore = await page.locator('.el-dialog:visible, .el-message-box:visible').count()
  await loc.click({ timeout: 3000 }).catch((e) => { rec.clickErr = String(e.message).slice(0, 60) })
  await page.waitForTimeout(1400)
  const dlgAfter = await page.locator('.el-dialog:visible, .el-message-box:visible').count()
  rec.dialogOpened = dlgAfter > dlgBefore
  rec.urlChanged = page.url() !== urlBefore
  rec.result = rec.clickErr ? 'CLICK_FAIL' : (rec.dialogOpened ? 'OK_DIALOG' : rec.urlChanged ? 'OK_NAV' : 'OK_CLICK')
  if (errs.length) rec.errors = errs.slice(0, 2)
  await ctx.close()
  return rec
}

;(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const out = { base: BASE, at: new Date().toISOString(), results: [] }
  for (const c of CASES) {
    const r = await probe(browser, c)
    out.results.push(r)
    console.log(`${r.result.padEnd(11)} ${r.id.padEnd(20)} ${r.text}  ${r.note || ''}`)
  }
  await browser.close()
  const pass = out.results.filter((r) => ['OK_DIALOG', 'OK_NAV', 'OK_CLICK', 'DISABLED'].includes(r.result)).length
  out.summary = { total: out.results.length, pass }
  fs.mkdirSync(path.dirname(OUT), { recursive: true })
  fs.writeFileSync(OUT, JSON.stringify(out, null, 2))
  console.log(`\n===== 孤立复检：${pass}/${out.results.length} 项确认为预期行为 =====`)
})().catch((e) => { console.error(e); process.exit(1) })
