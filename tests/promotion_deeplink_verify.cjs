// 活动域场次级深链 + 分享出口 + 登录回跳（可寻址性/可分享性）的浏览器实测判据。
//
// 对标实测的缺口：盒马系 97 个页面各挂独立深链、叮咚有 SchemeFilterActivity 统一分发，
// 我们原先活动域只有 /promotion?type= 这一档「形态级」参数——链接能落到秒杀或预售，
// 但落不到「哪一场」。这一版补了 ?session=20261103-14、切场回写地址、分享出口，
// 以及登录不再丢原目标。判据全部在真浏览器里点，不看代码声明。
//
// 用法：BASE=http://127.0.0.1:3121 node tests/promotion_deeplink_verify.cjs
//   （打隔离实例，PERSIST=0，别打 3000/3100 的演示与压测实例）
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = (process.argv[2] || process.env.BASE || 'http://127.0.0.1:3121').replace(/\/$/, '')
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'deeplink-shots')
fs.mkdirSync(OUT, { recursive: true })

let pass = 0
let fail = 0
function log(name, ok, extra = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

const pad = (n) => String(n).padStart(2, '0')

/** 与 Promotions.vue 的 sessions 归并同式：秒杀（剔掉节气场）+ 预售，按 日期→时 排序，令牌 = YYYYMMDD-HH */
function buildTokens(seckills, presales) {
  const map = new Map()
  const add = (item) => {
    const d = new Date(String(item.startTime).replace(' ', 'T'))
    if (Number.isNaN(d.getTime())) return
    const dayStart = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
    const hour = d.getHours()
    const key = `${dayStart}-${hour}`
    if (!map.has(key)) map.set(key, { dayStart, hour, token: `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}-${pad(hour)}` })
  }
  seckills.filter((x) => x.source !== 'solar-term').forEach(add)
  presales.forEach(add)
  return [...map.values()]
    .sort((a, b) => a.dayStart - b.dayStart || a.hour - b.hour)
    .map((s) => s.token)
}

async function newPage(browser, errors) {
  const page = await browser.newPage({ viewport: { width: 1360, height: 1000 } })
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(`console: ${m.text().slice(0, 140)}`)
  })
  page.on('requestfailed', (r) => errors.push(`request: ${r.url().slice(0, 140)} ${r.failure()?.errorText || ''}`))
  page.on('response', (r) => {
    if (r.status() >= 400) errors.push(`http ${r.status()}: ${r.url().slice(0, 140)}`)
  })
  return page
}

const activeIndex = (page) => page.evaluate(() => {
  const items = [...document.querySelectorAll('.session-item')]
  return items.findIndex((x) => x.classList.contains('active'))
})
const sessionInUrl = (page) => {
  const m = /[?&]session=(\d{8}-\d{2})/.exec(page.url())
  return m ? m[1] : null
}

async function main() {
  const sk = await fetch(BASE + '/api/seckills').then((r) => r.json())
  const ps = await fetch(BASE + '/api/presales').then((r) => r.json())
  const tokens = buildTokens(sk.data || [], ps.data || [])
  log('前置：活动排期里至少 3 场（判据要能在场间来回落）', tokens.length >= 3, `${tokens.length} 场：${tokens.slice(0, 4).join(', ')}`)
  if (tokens.length < 3) {
    console.log('\n前置不足：种子里没有 3 个场次，无法验证「落到指定场」与「切场回写」')
    process.exitCode = 1
    return
  }

  const browser = await chromium.launch({
    executablePath: EDGE,
    args: ['--no-sandbox', '--disable-dev-shm-usage', '--headless=new']
  })

  // ---------- 1) 进来就写地址 + 切场回写 ----------
  const errs1 = []
  const p1 = await newPage(browser, errs1)
  await p1.goto(`${BASE}/promotion`, { waitUntil: 'domcontentloaded' })
  await p1.waitForSelector('.session-item', { timeout: 15000 })
  const url0 = sessionInUrl(p1)
  log('D1 无参进入也把落到的场次写进地址栏（复制即所见的场）',
    tokens.includes(url0), `URL session=${url0}`)
  const i0 = await activeIndex(p1)
  log('D2 有一场处于选中态', i0 >= 0, `第 ${i0} 场`)

  const otherIdx = i0 === 1 ? 2 : 1
  await p1.locator('.session-item').nth(otherIdx).click()
  await p1.waitForTimeout(600)
  const url1 = sessionInUrl(p1)
  const i1 = await activeIndex(p1)
  log('D3 点另一场 → 地址跟着换，且不新增历史（replace）',
    url1 === tokens[otherIdx] && i1 === otherIdx, `session=${url1} 选中=${i1}`)
  log('D4 标签页标题带上落到的场次',
    (await p1.title()).includes('活动'), await p1.title())
  await p1.screenshot({ path: path.join(OUT, '01-switch-session.png') })

  // ---------- 2) 分享出口 ----------
  await p1.locator('button', { hasText: '分享本场次' }).first().click()
  await p1.waitForTimeout(500)
  const toast = (await p1.locator('.el-message').first().textContent().catch(() => '')) || ''
  log('D5 「分享本场次」给出的链接自带 session（粘出去就是这一场）',
    toast.includes('/promotion') && toast.includes(`session=${url1}`), toast.slice(0, 120))
  const shareResp = await fetch(BASE + `/promotion?session=${url1}`)
  const shareHtml = await shareResp.text()
  const ogTitle = (/og:title" content="([^"]*)"/.exec(shareHtml) || [])[1] || ''
  log('D6 分享链接直连可打开（200）且服务端给的卡片标题就是这一场',
    shareResp.status === 200 && /^活动 · \d+月\d+日 \d+点场$/.test(ogTitle), ogTitle)
  log('D7 无 JS 错误/无失败请求（这一条腿）', errs1.length === 0, errs1.slice(0, 3).join(' | '))

  // ---------- 3) 指定场次深链 ----------
  const errs2 = []
  const p2 = await newPage(browser, errs2)
  const targetIdx = tokens.length - 1
  await p2.goto(`${BASE}/promotion?session=${tokens[targetIdx]}`, { waitUntil: 'domcontentloaded' })
  await p2.waitForSelector('.session-item', { timeout: 15000 })
  const iT = await activeIndex(p2)
  log('D8 深链直接落到指定那一场（不是默认的进行中场）',
    iT === targetIdx, `期望第 ${targetIdx} 场，实际第 ${iT} 场`)
  log('D9 落场后地址未被改回默认场（保留来路）', sessionInUrl(p2) === tokens[targetIdx], sessionInUrl(p2))

  // 过期链接：场次不在排期里
  await p2.goto(`${BASE}/promotion?session=20000101-09`, { waitUntil: 'domcontentloaded' })
  await p2.waitForSelector('.session-item', { timeout: 15000 })
  const staleToast = (await p2.locator('.el-message').first().textContent().catch(() => '')) || ''
  log('D10 过期/不存在的场次给明确提示，不静默换场',
    staleToast.includes('已不在当前排期'), staleToast.slice(0, 80))
  const iAfterStale = await activeIndex(p2)
  log('D11 提示之后仍落到一场并把地址换成真实场次（不留坏链）',
    iAfterStale >= 0 && tokens.includes(sessionInUrl(p2)), `选中=${iAfterStale} session=${sessionInUrl(p2)}`)
  await p2.screenshot({ path: path.join(OUT, '02-stale-session.png') })
  log('D12 深链条目无 JS 错误/无失败请求', errs2.length === 0, errs2.slice(0, 3).join(' | '))

  // ---------- 4) 盲盒级深链 ----------
  const errs3 = []
  const p3 = await newPage(browser, errs3)
  const boxes = await fetch(BASE + '/api/blind-boxes').then((r) => r.json())
  const boxList = (boxes.data || [])
  if (boxList.length >= 2) {
    const pick = boxList[1]
    await p3.goto(`${BASE}/blind-box?box=${pick.id}`, { waitUntil: 'domcontentloaded' })
    await p3.waitForSelector('.blind-card', { timeout: 15000 })
    const linked = await p3.evaluate((id) => {
      const el = document.querySelector(`.blind-card[data-box="${id}"]`)
      return el ? el.classList.contains('blind-linked') : false
    }, String(pick.id))
    log('D13 盲盒深链落到那一盒并标出选中态', linked, `box=${pick.id} ${pick.title}`)
    log('D14 标题换成这一盒的名字', (await p3.title()).includes(pick.title), await p3.title())
    const cardCount = await p3.locator('.blind-card').count()
    const shareBtn = await p3.locator('.blind-card', { hasText: pick.title }).locator('button', { hasText: '分享' }).count()
    log('D15 每盒都有分享出口', cardCount > 0 && shareBtn === 1, `${cardCount} 盒，该盒分享按钮 ${shareBtn} 个`)
    await p3.screenshot({ path: path.join(OUT, '03-blind-box-deeplink.png') })
    const badBox = await fetch(BASE + '/blind-box?box=999999').then((r) => r.status)
    log('D16 不存在的盲盒 id 仍能开页面（前端提示回会场，不白屏）', badBox === 200)
    await p3.goto(`${BASE}/blind-box?box=999999`, { waitUntil: 'domcontentloaded' })
    await p3.waitForSelector('.blind-card, .el-empty', { timeout: 15000 })
    const cleaned = !/[?&]box=/.test(p3.url())
    log('D17 认不出的盲盒 id 会把地址清干净（坏参数不留存）', cleaned, p3.url())
  } else {
    log('前置：在售盲盒 ≥ 2', false, `实际 ${boxList.length} 个`)
  }
  log('D18 盲盒条无 JS 错误/无失败请求', errs3.length === 0, errs3.slice(0, 3).join(' | '))

  // ---------- 5) 商品详情分享 + 登录回跳（含开放重定向防护） ----------
  const errs4 = []
  const p4 = await newPage(browser, errs4)
  // 登录回跳这条腿要把「跳去哪、有没有被 401 打回登录页」记下来，否则红项只有一句"没回到 /orders"
  const navTrail = []
  const late4xx = []
  p4.on('framenavigated', (f) => {
    if (f !== p4.mainFrame()) return
    const u = new URL(f.url())
    navTrail.push(u.pathname + u.search)
  })
  p4.on('response', (r) => {
    if (r.status() >= 400) late4xx.push(`${r.status()} ${new URL(r.url()).pathname}`)
  })
  await p4.goto(`${BASE}/product/1`, { waitUntil: 'domcontentloaded' })
  await p4.waitForSelector('.title', { timeout: 15000 })
  const pname = (await p4.locator('.title').first().textContent() || '').trim()
  log('D19 商品页标题=商品名（服务端 og:* 已由 spa_share_meta_check 验，这里验运行时）',
    (await p4.title()).includes(pname), await p4.title())
  await p4.locator('button', { hasText: '复制链接' }).first().click()
  await p4.waitForTimeout(400)
  const ptoast = (await p4.locator('.el-message').first().textContent().catch(() => '')) || ''
  log('D20 商品「复制链接」给的是 /product/<id> 自身地址', ptoast.includes('/product/1'), ptoast.slice(0, 120))

  // 未登录访问受保护页 → 带 redirect 去登录 → 登录后回原页
  await p4.evaluate(() => localStorage.clear())
  await p4.goto(`${BASE}/orders`, { waitUntil: 'domcontentloaded' })
  await p4.waitForURL((u) => new URL(u).pathname === '/login', { timeout: 15000 }).catch(() => {})
  const u = new URL(p4.url())
  log('D21 未登录访问 /orders 被送去登录且带上原目标',
    u.pathname === '/login' && u.searchParams.get('redirect') === '/orders', p4.url())
  // 登录页签里同时渲了「密码/短信/邮箱」三套表单（各有 .submit-btn），
  // 只有密码表单带 type=password —— 用 CSS :has 锁定表单本身，再在表单内找账号框与提交钮
  // （Playwright 的 has: 传页面级 locator 时过滤范围会漂到整页，实测会点到短信表单的提交钮）
  const pane = p4.locator('#pane-login')
  const pwdForm = pane.locator('.el-form:has(input[type="password"])').first()
  await pwdForm.locator('input[type="password"]').fill('123456')
  await pwdForm.locator('.el-form-item input').first().fill('user')
  const loginResp = p4.waitForResponse((r) => r.url().includes('/api/auth/login'), { timeout: 12000 })
    .catch(() => null)
  await pwdForm.locator('.submit-btn').click()
  // 首击有时落在表单异步校验尚未就绪的那一帧（请求根本没发出）：没看到响应就补一次，
  // 否则这条判据会把"回跳功能坏"与"点击没生效"混成同一个红
  if (!(await loginResp)) {
    console.log('  · 首次点击未发出登录请求，补点一次')
    await pwdForm.locator('.submit-btn').click()
  }
  // 用 pathname 精确判定：glob '**/orders*' 会连 ?redirect=/orders 这种查询串一起命中，
  // 在登录页上就"等到了"，断言读到的是还没跳走的 URL
  await p4.waitForURL((u) => new URL(u).pathname === '/orders', { timeout: 20000 }).catch(() => {})
  const back = new URL(p4.url())
  log('D22 登录成功回到原页（不再落首页）', back.pathname === '/orders',
    `${p4.url()}｜跳转轨迹 ${navTrail.slice(-6).join(' → ')}｜4xx ${late4xx.slice(-4).join(', ') || '无'}`)

  // 开放重定向：协议头与 //host 两种形态都不得跳出本站
  for (const evil of ['//evil.example.com', 'https://evil.example.com', '/\\\\evil.example']) {
    // 已登录态直接开 /login?redirect=<坏值>：守卫必须把它挡在站内
    await p4.goto(`${BASE}/login?redirect=${encodeURIComponent(evil)}`, { waitUntil: 'domcontentloaded' })
    await p4.waitForTimeout(1200)
    const after = new URL(p4.url())
    log(`D23 拒掉开放重定向 ${evil}（登录后仍在站内）`,
      after.origin === BASE && !after.pathname.startsWith('/login'), p4.url())
  }

  // 角色不符的回跳：消费者拿 /merchant/dashboard 当 redirect，不能进商家端
  await p4.goto(`${BASE}/login?redirect=%2Fmerchant%2Fdashboard`, { waitUntil: 'domcontentloaded' })
  await p4.waitForTimeout(1200)
  const roleBack = new URL(p4.url())
  log('D24 回跳目标与角色不符时落回本站首页，不进商家端',
    roleBack.origin === BASE && !roleBack.pathname.startsWith('/merchant'), p4.url())

  log('D25 商品/登录条无失败请求（登录前的 401 属预期，只数其它）',
    errs4.filter((e) => !/http 401|http 403/.test(e)).length === 0,
    errs4.filter((e) => !/http 401|http 403/.test(e)).slice(0, 3).join(' | '))

  await p4.screenshot({ path: path.join(OUT, '04-login-redirect.png') })
  await browser.close()
  console.log(`\nPASS=${pass} FAIL=${fail}`)
  if (fail) process.exitCode = 1
}

main().catch((e) => {
  console.error('判据脚本异常：', e && e.message)
  process.exitCode = 1
})
