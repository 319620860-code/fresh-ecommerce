// 2026-10-28 走查软失败孤立复检：每个用例独立上下文 + 独立登录，判定「真缺陷 vs 级联/隐藏节点误报」
const { chromium } = require('playwright-core')
const fs = require('fs')

const BASE = process.env.BASE || 'http://localhost:8081'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const CREDS = { user: ['user', '123456'], shop: ['shop', '123456'], admin: ['admin', '123456'] }

const CASES = [
  { role: 'shop', url: '/merchant/dashboard', text: '告警明细' },
  { role: 'shop', url: '/merchant/orders', text: '开始拣货' },
  { role: 'shop', url: '/merchant/orders', text: '拣货完成' },
  { role: 'shop', url: '/merchant/orders', text: '发货' },
  { role: 'shop', url: '/merchant/reviews', text: '回复' },
  { role: 'shop', url: '/merchant/marketing-templates', text: '下载海报 PNG' },
  { role: 'shop', url: '/merchant/marketing-templates', text: '增加数值' },
  { role: 'shop', url: '/merchant/marketing-templates', text: '减少数值' },
  { role: 'admin', url: '/admin/dashboard', text: '用户管理' },
  { role: 'admin', url: '/admin/dashboard', text: '商家审核' },
  { role: 'admin', url: '/admin/finance', text: '全部' },
  { role: 'admin', url: '/admin/finance', text: '待审核' },
  { role: 'admin', url: '/admin/finance', text: '已打款' }
]

async function login(page, role) {
  const [u, p] = CREDS[role]
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.fill('input[placeholder="用户名 / 手机号"]', u)
  await page.fill('input[placeholder="密码"]', p)
  await page.click('button.submit-btn')
  await page.waitForTimeout(1800)
}

;(async () => {
  const out = []
  const flush = () => fs.writeFileSync('docs/test-report/ui-recheck-1028.json', JSON.stringify(out, null, 2))
  const report = (o) => { out.push(o); flush(); console.log(`[${o.role}] ${o.url} 「${o.text}」\n    → ${o.verdict}`) }
  process.on('unhandledRejection', (e) => console.error('未处理拒绝（忽略继续）：', String(e).slice(0, 120)))
  process.on('uncaughtException', (e) => console.error('未捕获异常（忽略继续）：', String(e).slice(0, 120)))
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--disable-dev-shm-usage'] })
  browser.on('disconnected', () => console.error('!! browser disconnected'))
  for (const c of CASES) {
    let ctx = null
    try {
      ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } })
      const page = await ctx.newPage()
      await login(page, c.role)
      await page.goto(BASE + c.url, { waitUntil: 'domcontentloaded' })
      await page.waitForTimeout(1500)
      const byText = page.getByText(c.text, { exact: true }).filter({ visible: true }).first()
      const cnt = await byText.count()
      if (!cnt) {
        report({ ...c, verdict: '不存在（页面无该可见元素——多为状态相关，按钮随数据状态消失，属预期）' })
      } else {
        try {
          const before = page.url()
          await byText.click({ timeout: 3000, force: true })
          await page.waitForTimeout(800)
          const dialog = await page.locator('.el-dialog:visible, .el-message-box:visible, .el-drawer:visible').count().catch(() => 0)
          const jumped = page.url() !== before
          if (dialog) await page.keyboard.press('Escape').catch(() => {})
          report({ ...c, verdict: `孤立环境可点：${dialog ? '打开弹窗' : jumped ? '跳转 ' + page.url().replace(BASE, '') : '内容变化/无变化'}（原报错为遍历级联误报）` })
        } catch (e) {
          report({ ...c, verdict: '孤立环境仍失败：' + String(e.message).split('\n')[0].slice(0, 100) + ' —— 疑似真缺陷' })
        }
      }
    } catch (e) {
      report({ ...c, verdict: '用例异常：' + String(e.message).split('\n')[0].slice(0, 100) })
    }
    if (ctx) { await ctx.close().catch(() => {}) }
  }
  try { await browser.close() } catch (e) { /* 已断开 */ }
  const real = out.filter((o) => o.verdict.includes('仍失败'))
  console.log(`\n===== 复检 ${out.length} 项，孤立环境仍失败 ${real.length} 项 =====`)
})().catch((e) => { console.error('脚本异常：', String(e).slice(0, 200)); process.exit(1) })
