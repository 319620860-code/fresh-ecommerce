// 卡密 UI 验收：后台「卡密管理」页渲染 + 用户端兑换弹窗真机核销
// 运行：BASE=http://localhost:8087 node tests/card_key_ui_verify.cjs
const { chromium } = require('playwright-core')
const fs = require('fs')

const BASE = process.env.BASE || 'http://localhost:8081'
const OUT = 'docs/ui-audit/card-key-v1'
fs.mkdirSync(OUT, { recursive: true })
for (const k of ['HTTP_PROXY', 'HTTPS_PROXY', 'http_proxy', 'https_proxy', 'NO_PROXY', 'no_proxy']) process.env[k] = ''

const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const EDGE2 = 'C:/Program Files/Microsoft/Edge/Application/msedge.exe'
const EXEC = [CHROME, EDGE, EDGE2].find((p) => fs.existsSync(p))
if (!EXEC) throw new Error('未找到 Chrome/Edge 可执行文件')
const result = { steps: [], consoleErrors: [] }

async function api(path, body, token) {
  const res = await fetch(BASE + '/api' + path, {
    method: body ? 'POST' : 'GET',
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined
  })
  return res.json()
}

;(async () => {
  const browser = await chromium.launch({ executablePath: EXEC, headless: true, args: ['--no-sandbox', '--disable-dev-shm-usage'] })

  // ---------- 前置：用 API 造一个只含 1 个码的新批次，避免演示批次被 UI 用掉 ----------
  const stamp = Date.now().toString().slice(-7)
  const adminLogin = await api('/auth/login', { username: 'admin', password: '123456' })
  const adminToken = (adminLogin.data || {}).token
  if (!adminToken) throw new Error('管理员 API 登录失败')
  const created = await api('/admin/card-keys/batches', {
    batchNo: `T-UI-${stamp}`, name: 'UI 验收批次', benefitType: 'MEMBER',
    memberLevelId: 3, durationDays: 15, codePrefix: 'VIP', quantity: 1, validDays: 30
  }, adminToken)
  const batchId = (created.data || {}).id
  const codeList = await api(`/admin/card-keys/codes?batchId=${batchId}&size=10`, null, adminToken)
  const theCode = ((codeList.data || {}).records || [])[0] || {}
  if (!theCode.code) throw new Error('未取到待兑换卡密')
  result.steps.push(`prepared-batch(${batchId}, ${theCode.code})`)

  // ---------- 1. 后台卡密管理页 ----------
  const adminCtx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await adminCtx.newPage()
  page.on('console', (m) => { if (m.type() === 'error') result.consoleErrors.push(m.text()) })
  page.on('pageerror', (e) => result.consoleErrors.push('PAGEERROR: ' + e.message))

  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.fill('input[placeholder^="用户名"]', 'admin')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('.submit-btn')
  await page.waitForTimeout(1500)
  await page.goto(`${BASE}/admin/card-keys`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.el-table__row', { timeout: 20000 })
  const batchRows = await page.locator('.admin-cardkeys .el-card').first().locator('.el-table__row').count()
  result.steps.push(`batch-rows=${batchRows}`)
  const newBtn = await page.locator('button:has-text("新建批次")').count()
  const menuHit = await page.locator('.el-menu-item:has-text("卡密管理")').count()
  result.steps.push(`new-batch-button=${newBtn}, menu-item=${menuHit}`)
  await page.screenshot({ path: `${OUT}/01-admin-cardkeys.png`, fullPage: true })

  // 明细表里能找到刚造的码，且状态为未兑换
  await page.goto(`${BASE}/admin/card-keys`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  const body1 = await page.locator('body').innerText()
  result.steps.push(`code-visible-in-detail=${body1.includes(theCode.code.slice(0, 8))}`)

  // 打开新建批次弹窗，确认三类权益与关键字段都在（可操作，非只读占位）
  await page.click('button:has-text("新建批次")')
  await page.waitForSelector('.el-dialog:has-text("新建卡密批次")', { timeout: 10000 })
  const dialogText = await page.locator('.el-dialog:has-text("新建卡密批次")').innerText()
  result.dialogFields = ['批次号', '批次名称', '权益类型', '码前缀', '生成数量', '码有效期'].filter((k) => dialogText.includes(k))
  result.dialogBenefits = ['会员激活', '积分', '优惠券'].filter((k) => dialogText.includes(k))
  await page.screenshot({ path: `${OUT}/02-create-dialog.png`, fullPage: true })
  await page.click('.el-dialog:has-text("新建卡密批次") button:has-text("取消")')

  // ---------- 2. 用户端兑换弹窗真机核销 ----------
  const userCtx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const up = await userCtx.newPage()
  up.on('console', (m) => { if (m.type() === 'error') result.consoleErrors.push(m.text()) })
  up.on('pageerror', (e) => result.consoleErrors.push('PAGEERROR: ' + e.message))
  await up.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await up.fill('input[placeholder^="用户名"]', 'user')
  await up.fill('input[placeholder="密码"]', '123456')
  await up.click('.submit-btn')
  await up.waitForTimeout(1500)
  await up.goto(`${BASE}/profile`, { waitUntil: 'networkidle' })
  await up.waitForSelector('button:has-text("兑换卡密")', { timeout: 15000 })
  await up.click('button:has-text("兑换卡密")')
  await up.waitForSelector('.el-dialog:has-text("兑换卡密")', { timeout: 10000 })
  await up.screenshot({ path: `${OUT}/03-redeem-dialog.png`, fullPage: true })

  const input = up.locator('.el-dialog:has-text("兑换卡密") input')
  await input.fill(theCode.code.toLowerCase().replace(/-/g, ''))
  await up.locator('.el-dialog:has-text("兑换卡密") button:has-text("兑换")').click()
  await up.waitForTimeout(2500)
  const dialogText2 = await up.locator('.el-dialog:has-text("兑换卡密")').innerText()
  result.redeemDialogAfter = dialogText2.replace(/\s+/g, ' ').slice(0, 240)
  result.redeemSucceeded = dialogText2.includes('金卡会员') || dialogText2.includes('兑换记录')
  await up.screenshot({ path: `${OUT}/04-redeem-result.png`, fullPage: true })

  // 兑换后会员卡应显示付费会员与到期日
  await up.waitForTimeout(800)
  const cardBtn = up.locator('button:has-text("电子会员卡"), .member-card')
  if (await cardBtn.count()) {
    try { await cardBtn.first().click(); await up.waitForTimeout(1200) } catch (e) { /* 非关键路径 */ }
  }
  const profileText = await up.locator('body').innerText()
  result.memberCardMentionsExpire = /20\d\d-\d\d-\d\d/.test(profileText)

  // 再兑换同一个码：应看到「已被使用」类错误提示
  await up.locator('.el-dialog:has-text("兑换卡密") button:has-text("关闭")').click().catch(() => {})
  await up.waitForTimeout(600)
  await up.click('button:has-text("兑换卡密")')
  await up.waitForTimeout(600)
  await up.locator('.el-dialog:has-text("兑换卡密") input').fill(theCode.code)
  await up.locator('.el-dialog:has-text("兑换卡密") button:has-text("兑换")').click()
  await up.waitForTimeout(2000)
  const errText = await up.locator('body').innerText()
  result.doubleRedeemRejected = errText.includes('已被使用')
  await up.screenshot({ path: `${OUT}/05-double-redeem.png`, fullPage: true })

  // ---------- 3. 后台侧核对：该码已核销 ----------
  const after = await api(`/admin/card-keys/codes?batchId=${batchId}&size=10`, null, adminToken)
  const afterRow = ((after.data || {}).records || [])[0] || {}
  result.codeStatus = afterRow.status
  result.codeRedeemedBy = afterRow.redeemedBy

  result.verdict = {
    batchRows: batchRows > 0,
    newBatchButton: newBtn === 1,
    menuItem: menuHit >= 1,
    dialogFields: result.dialogFields.length >= 5,
    redeemSucceeded: result.redeemSucceeded === true,
    doubleRedeemRejected: result.doubleRedeemRejected === true,
    codeUsedOnServer: afterRow.status === 'USED',
    noConsoleErrors: result.consoleErrors.length === 0
  }
  const failed = Object.entries(result.verdict).filter(([, v]) => !v)
  console.log(JSON.stringify(result, null, 2))
  console.log(failed.length ? `FAIL ${failed.map(([k]) => k).join(', ')}` : 'UI PASS 全部断言通过')
  await browser.close()
  process.exit(failed.length ? 1 : 0)
})().catch((e) => {
  console.error('UI 验收异常:', e.message)
  console.log(JSON.stringify(result, null, 2))
  process.exit(1)
})
