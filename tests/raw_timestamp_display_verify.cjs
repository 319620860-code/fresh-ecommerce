// 时间字段显示口径验证：管理端/商家端列表不得出现裸毫秒时间戳，且不得因时间字段类型崩溃
// 本地：cd web-preview && PORT=3456 PERSIST=0 node server.js
//   然后 BASE=http://127.0.0.1:3456 node tests/raw_timestamp_display_verify.cjs
// 回归过的缺陷：
//   1. 镜像把 stock_alert.created_at / purchase.created_at / purchase.stocked_at 存成毫秒数，
//      表格直接绑定 prop 时渲染出 1792840632431 这种裸数字；
//   2. 采购单「已入库」页签对毫秒数调用 String.replace，抛 TypeError 整格渲染失败。
// 注意：第 1 节「时间不止一个取值」只对全新种子成立。用旧的持久化状态文件跑（历史数据是
// 同一毫秒批量落库的）时这一条会红，那是数据本身如此，不是显示缺陷。
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.env.BASE || 'http://127.0.0.1:3456'
const SC = process.env.SHARECODE || ''
const OUT = process.env.OUT || 'docs/test-report/shots/raw-timestamp-display'
const BROWSER = process.env.BROWSER || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const withCode = (p) => (SC ? `${p}${p.includes('?') ? '&' : '?'}sharecode=${SC}` : p)
fs.mkdirSync(OUT, { recursive: true })

const errors = []
let pass = 0
let fail = 0
function check(name, ok, extra = '') {
  if (ok) { pass++; console.log(`  \x1b[32m✔\x1b[0m ${name}${extra ? '：' + extra : ''}`) }
  else { fail++; console.log(`  \x1b[31m✘\x1b[0m ${name}${extra ? '：' + extra : ''}`) }
}

async function login(page, username) {
  await page.goto(withCode(BASE + '/login'), { waitUntil: 'domcontentloaded' })
  await page.evaluate(() => localStorage.clear())
  await page.goto(withCode(BASE + '/login'), { waitUntil: 'networkidle' })
  if (SC) {
    await page.fill('input[placeholder="用户名 / 手机号"]', username)
    await page.fill('input[placeholder="密码"]', '123456')
    await page.click('button.submit-btn')
    await page.waitForTimeout(2500)
    return
  }
  await page.evaluate(async ([u]) => {
    const r = await fetch('/api/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: u, password: '123456' })
    }).then((x) => x.json())
    localStorage.setItem('fresh_token', r.data.token)
    localStorage.setItem('fresh_user', JSON.stringify(r.data.user))
  }, [username])
  await page.reload({ waitUntil: 'networkidle' })
}

/** 整页可见文本里是否混入 10~13 位裸时间戳（排除 11 位手机号） */
async function rawStamps(page) {
  const text = await page.evaluate(() => document.body.innerText)
  return [...new Set((text.match(/\b\d{10,13}\b/g) || []).filter((v) => !/^1[3-9]\d{9}$/.test(v)))]
}

async function open(page, username, route) {
  await login(page, username)
  await page.goto(withCode(BASE + route), { waitUntil: 'networkidle' })
  await page.waitForSelector('.el-table__body tbody tr', { timeout: 15000 })
  await page.waitForTimeout(900)
}

/** 全站扫描用：空列表页也属正常，等不到行不报错，只按已渲染的表格判定 */
async function openSoft(page, username, route) {
  await login(page, username)
  await page.goto(withCode(BASE + route), { waitUntil: 'networkidle' })
  await page.waitForSelector('.el-table, .el-empty, .empty-tip', { timeout: 15000 }).catch(() => {})
  await page.waitForTimeout(900)
}

/**
 * 按表头文案取该列每行的文本。
 * 注意一页可能有多个表格（采购单页上方还有「补货建议」表），必须先按表头定位到目标表，
 * 再在该表内按下标取列——跨表取第一个 .el-table__body 会读到另一张表的数据。
 */
async function columnTexts(page, header) {
  return page.evaluate((h) => {
    const table = [...document.querySelectorAll('.el-table')].find((t) =>
      [...t.querySelectorAll('.el-table__header th')].some((th) => th.innerText.trim() === h)
    )
    if (!table) return null
    const ths = [...table.querySelectorAll('.el-table__header th')]
    const idx = ths.findIndex((th) => th.innerText.trim() === h)
    return [...table.querySelectorAll('.el-table__body tbody tr')].map(
      (tr) => (tr.children[idx] ? tr.children[idx].innerText.trim() : '')
    )
  }, header)
}

/** 目标表的全部行文本（用于断言行内任意位置出现日期） */
async function tableRows(page, header) {
  return page.evaluate((h) => {
    const table = [...document.querySelectorAll('.el-table')].find((t) =>
      [...t.querySelectorAll('.el-table__header th')].some((th) => th.innerText.trim() === h)
    )
    if (!table) return []
    return [...table.querySelectorAll('.el-table__body tbody tr')].map((tr) => tr.innerText.replace(/\s+/g, ' ').trim())
  }, header)
}

function expectClock(name, cells) {
  check(`${name} 渲染为 YYYY-MM-DD HH:mm`, !!cells && cells.length > 0
    && cells.every((c) => /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/.test(c)), (cells || []).slice(0, 2).join(' | '))
}

;(async () => {
  const browser = await chromium.launch({ executablePath: BROWSER, headless: true })
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage()
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()) })

  console.log('\n== 1. 平台端库存预警 ==')
  await open(page, 'admin', '/admin/stock-alerts')
  expectClock('预警时间', await columnTexts(page, '预警时间'))
  const alertCells = await columnTexts(page, '预警时间')
  check('扫描逐条落库，时间不止一个取值', new Set(alertCells).size > 1, `不同取值 ${new Set(alertCells).size} 个`)
  check('页面无裸毫秒数字', (await rawStamps(page)).length === 0, (await rawStamps(page)).join(','))
  await page.screenshot({ path: path.join(OUT, '01-admin-stock-alerts.png'), fullPage: true })

  console.log('\n== 2. 商家端库存预警 ==')
  await open(page, 'shop', '/merchant/stock-alerts')
  expectClock('预警时间', await columnTexts(page, '预警时间'))
  check('页面无裸毫秒数字', (await rawStamps(page)).length === 0, (await rawStamps(page)).join(','))
  await page.screenshot({ path: path.join(OUT, '02-merchant-stock-alerts.png'), fullPage: true })

  console.log('\n== 3. 商家端采购单·全部 ==')
  await open(page, 'shop', '/merchant/purchases')
  expectClock('创建时间', await columnTexts(page, '创建时间'))
  check('页面无裸毫秒数字', (await rawStamps(page)).length === 0, (await rawStamps(page)).join(','))
  await page.screenshot({ path: path.join(OUT, '03-purchases-pending.png'), fullPage: true })

  console.log('\n== 4. 商家端采购单·已入库（曾抛 TypeError）==')
  const before = errors.length
  await page.click('.el-tabs__item:has-text("已入库")')
  await page.waitForTimeout(1600)
  check('切换页签无渲染报错', errors.length === before, errors.slice(before, before + 1).join(' '))
  const stockedCreated = await columnTexts(page, '创建时间')
  expectClock('已入库列表创建时间', stockedCreated)
  // 入库时间渲染在固定右侧的「操作」列里，取 .stocked-at 文本单独断言
  const stockedAt = await page.$$eval('.stocked-at', (els) => els.map((e) => e.innerText.trim()))
  check(
    '入库时间为日期串或占位符（非裸数字、非空）',
    stockedAt.length > 0 && stockedAt.every((v) => /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/.test(v) || v === '—'),
    stockedAt.slice(0, 3).join(' | ')
  )
  check('已入库行至少有一条带真实入库时间', stockedAt.some((v) => /^\d{4}-\d{2}-\d{2}/.test(v)))
  check('已入库页签列表被正确过滤', (stockedCreated || []).length > 0
    && (await tableRows(page, '采购单号')).every((r) => r.includes('已入库')),
    `${(stockedCreated || []).length} 行`)
  check('页面无裸毫秒数字', (await rawStamps(page)).length === 0, (await rawStamps(page)).join(','))
  await page.screenshot({ path: path.join(OUT, '04-purchases-stocked.png'), fullPage: true })

  console.log('\n== 5. 商家端履约超时告警（共用 formatTime 后回归）==')
  await open(page, 'shop', '/merchant/sla-alerts')
  const sla = await columnTexts(page, '告警时间')
  check('告警时间仍为分钟级日期串', !!sla && sla.every((c) => /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/.test(c)),
    (sla || []).slice(0, 2).join(' | '))
  await page.screenshot({ path: path.join(OUT, '05-sla-alerts.png'), fullPage: true })

  console.log('\n== 6. 全站表格裸时间戳单元格扫描 ==')
  const SWEEP = {
    admin: ['/admin/users', '/admin/merchants', '/admin/interventions', '/admin/stock-alerts', '/admin/finance', '/admin/coupons'],
    shop: ['/merchant/orders', '/merchant/stock-logs', '/merchant/reviews', '/merchant/sla-alerts',
      '/merchant/suppliers', '/merchant/purchases', '/merchant/cold-chain', '/merchant/funds'],
    user: ['/orders', '/invoices']
  }
  const dirty = []
  for (const [role, routes] of Object.entries(SWEEP)) {
    for (const r of routes) {
      const before = errors.length
      await openSoft(page, role === 'user' ? 'user' : role, r)
      const tabs = await page.$$eval('.el-tabs__item', (els) => els.map((e) => e.innerText.trim())).catch(() => [])
      for (const t of tabs.slice(0, 4)) {
        await page.click(`.el-tabs__item:has-text("${t}")`).catch(() => {})
        await page.waitForTimeout(500)
      }
      // 单元格文本恰好是一串 10~13 位数字才算裸时间戳；11 位手机号是另一回事，单独排除
      const cells = await page.evaluate(() => {
        const out = []
        for (const td of document.querySelectorAll('.el-table__body td')) {
          const txt = (td.innerText || '').trim()
          if (/^\d{10,13}$/.test(txt) && !/^1[3-9]\d{9}$/.test(txt)) out.push(txt)
        }
        return [...new Set(out)]
      })
      if (cells.length) dirty.push(`${r}[${cells.slice(0, 2).join(',')}]`)
      if (errors.length > before) dirty.push(`${r} 报错:${errors[before].slice(0, 50)}`)
    }
  }
  check('所有列表页无裸时间戳单元格、无渲染报错', dirty.length === 0, dirty.slice(0, 5).join(' / '))

  console.log('\n== 7. 控制台 ==')
  check('全程无 JS 报错', errors.length === 0, errors.slice(0, 3).join(' / '))

  await browser.close()
  console.log(`\nRESULT: pass=${pass} fail=${fail}`)
  process.exit(fail === 0 ? 0 : 1)
})().catch((e) => {
  console.error('脚本异常', e)
  process.exit(2)
})
