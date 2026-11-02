// 消费者端「节气秒杀专场」UI 验收（浏览器实测，三处入口/角标都要真在页面上）：
//   1) 专场页 /solar-term：页头节气上下文与后端读数一致，卡片都是节气场且带角标
//   2) 限时促销页 /promotion：秒杀卡片有「节气」角标，横幅上有专场入口且能点进去
//   3) 商城首页 /home：秒杀楼层卡片有「节气」角标，楼层侧有「节气专场」入口且能跳
// 全程记录控制台报错与失败请求，任一非 0 即判红（白屏只剩 404 是这类改动的典型翻车形态）。
const { chromium } = require('playwright-core')
const fs = require('fs')
const path = require('path')

const BASE = process.argv[2] || process.env.BASE || 'http://127.0.0.1:3006'
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const OUT = path.join('logs', 'solar-term-shots')
fs.mkdirSync(OUT, { recursive: true })

let pass = 0
let fail = 0
function log(name, ok, extra = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

async function newPage(browser, errors) {
  const page = await browser.newPage({ viewport: { width: 1360, height: 1000 } })
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push(`console: ${m.text().slice(0, 120)}`)
  })
  page.on('requestfailed', (r) => errors.push(`request: ${r.url().slice(0, 120)} ${r.failure()?.errorText || ''}`))
  page.on('response', (r) => {
    if (r.status() >= 400) errors.push(`http ${r.status()}: ${r.url().slice(0, 120)}`)
  })
  return page
}

async function main() {
  const api = await fetch(BASE + '/api/seckills/solar-term').then((r) => r.json())
  const page_data = api.data || {}
  const expectItems = (page_data.items || []).length
  log('后端专场接口有进行中场次', expectItems >= 1, `matched=${page_data.matchedCount}`)
  if (expectItems < 1) {
    console.log('\n前置不足：净种子里没有进行中的节气场次，UI 判据无从验证')
    process.exitCode = 1
    return
  }

  const browser = await chromium.launch({
    executablePath: EDGE,
    args: ['--no-sandbox', '--disable-dev-shm-usage', '--headless=new']
  })
  const errors = []

  // ---------- 1) 专场页 ----------
  const p1 = await newPage(browser, errors)
  await p1.goto(`${BASE}/solar-term`, { waitUntil: 'networkidle' })
  const heroTitle = (await p1.locator('.hero-title').first().textContent() || '').trim()
  log('专场页页头主标题=「节气 · 主题」且与后端读数一致',
    heroTitle === page_data.displayName, `页面=${heroTitle} 接口=${page_data.displayName}`)
  const heroTip = (await p1.locator('.hero-tip').first().textContent() || '').trim()
  log('页头副标题用后端给的节令提示（不是写死文案）', heroTip === page_data.tip, heroTip)
  const heroNext = (await p1.locator('.hero-season').first().textContent() || '').trim()
  log('页头标出下一个节气', heroNext.includes(page_data.nextTermName), heroNext)
  const cardCount = await p1.locator('.solar-card').count()
  log('专场卡片数与接口一致', cardCount === expectItems, `页面 ${cardCount} / 接口 ${expectItems}`)
  const badges = await p1.locator('.solar-card .solar-tag').count()
  log('每张专场卡片都带「节气」角标', badges === cardCount && badges > 0, `角标 ${badges} / 卡片 ${cardCount}`)
  const priced = await p1.locator('.solar-card .solar-price').count()
  const cd = await p1.locator('.solar-card .countdown span').count()
  log('卡片有秒杀价与倒计时', priced === cardCount && cd === cardCount, `价 ${priced} 倒计时 ${cd}`)
  const killBtns = await p1.locator('.solar-card button', { hasText: '立即抢购' }).count()
  log('进行中场次给出「立即抢购」按钮', killBtns >= 1, `按钮 ${killBtns} 个`)
  const clockA = (await p1.locator('.hero-count').first().textContent() || '').trim()
  await p1.waitForTimeout(2200)
  const clockB = (await p1.locator('.hero-count').first().textContent() || '').trim()
  log('页头倒计时在走（秒级 tick 生效）', clockA !== clockB, `${clockA} → ${clockB}`)
  await p1.screenshot({ path: path.join(OUT, '01-solar-term-page.png'), fullPage: true })
  await p1.close()

  // ---------- 2) 限时促销页：角标 + 入口 ----------
  // 促销页把同一天按「开抢时刻」切成多个场次，默认只渲染其中一组；
  // 节气场的开抢点与草莓/蓝莓/白虾那组不同，所以要逐组点过去看角标。
  const p2 = await newPage(browser, errors)
  await p2.goto(`${BASE}/promotion?type=seckill`, { waitUntil: 'networkidle' })
  await p2.waitForTimeout(800)
  const sessionTabs = await p2.locator('.session-item').count()
  let promoSolar = 0
  let seenOnSession = -1
  let promoCards = 0
  for (let i = 0; i < sessionTabs; i++) {
    await p2.locator('.session-item').nth(i).click()
    await p2.waitForTimeout(500)
    const cards = await p2.locator('.seckill-card').count()
    const tags = await p2.locator('.seckill-card .solar-tag').count()
    if (tags > 0 && promoSolar === 0) {
      promoSolar = tags
      promoCards = cards
      seenOnSession = i + 1
    }
  }
  log('促销页某个场次里，秒杀卡片带「节气」角标（解决商城里认不出专场的问题）',
    promoSolar >= 1, seenOnSession > 0 ? `第 ${seenOnSession} 组：角标 ${promoSolar} / 卡片 ${promoCards}` : '所有场次都没有角标')
  const bannerEntry = p2.locator('.channel-bar .channel-item', { hasText: '节气专场' })
  const hasEntry = (await bannerEntry.count()) > 0
  log('活动页频道区有「节气专场」入口', hasEntry)
  const solarCountText = (await bannerEntry.first().textContent().catch(() => '')) || ''
  log('频道区把专场场次数直接读出来（不用点进去才知道有没有货）',
    /当季时令 · \d+ 场/.test(solarCountText.replace(/\s+/g, ' ')), solarCountText.replace(/\s+/g, ' ').trim())
  if (hasEntry) {
    await bannerEntry.first().click()
    await p2.waitForURL('**/solar-term', { timeout: 8000 })
    log('点入口跳进专场页', p2.url().includes('/solar-term'), p2.url())
    // 一级导航收敛后：专场页必须仍被「活动」这个一级项认领，不能成为导航上的孤儿页
    const activeText = (await p2.locator('.header-menu .el-menu-item.is-active').allInnerTexts())
      .join('').replace(/\s+/g, '')
    log('桌面端停在专场页时一级导航高亮「活动」', activeText.includes('活动'), `高亮项=${activeText || '（无）'}`)
  } else {
    log('点入口跳进专场页', false, '频道入口缺失')
  }
  await p2.close()

  // ---------- 2b) 移动端（≤760px 底部标签栏）：文案与激活态 ----------
  const p2b = await newPage(browser, errors)
  await p2b.setViewportSize({ width: 390, height: 844 })
  await p2b.goto(`${BASE}/solar-term`, { waitUntil: 'networkidle' })
  const tabTexts = (await p2b.locator('.mobile-tabbar .mt-item').allInnerTexts()).map((t) => t.replace(/\s+/g, ''))
  log('移动端底部标签用「活动」（与桌面一级同名，不再单叫「秒杀」）',
    tabTexts.some((t) => t.includes('活动')), tabTexts.join('|'))
  const activeTabs = (await p2b.locator('.mobile-tabbar .mt-item.active').allInnerTexts())
    .map((t) => t.replace(/\s+/g, ''))
  log('移动端停在专场页时「活动」标签唯一高亮',
    activeTabs.length === 1 && activeTabs[0].includes('活动'), `激活=${activeTabs.join('|') || '（无）'}`)
  await p2b.screenshot({ path: path.join(OUT, '02-mobile-solar-term.png') })
  await p2b.close()

  // ---------- 3) 首页：楼层角标 + 楼层入口 ----------
  const p3 = await newPage(browser, errors)
  await p3.goto(`${BASE}/home`, { waitUntil: 'networkidle' })
  await p3.waitForTimeout(800)
  const railSolar = await p3.locator('.flash-card .flash-badge.solar').count()
  log('首页秒杀楼层卡片带「节气」角标', railSolar >= 1, `角标 ${railSolar} 个`)
  // 一级导航已收敛：桌面不再单列「节气专场」，页脚保留二级入口（同一促销域不给两个一级位）
  const navSolar = await p3.locator('.header-menu li', { hasText: '节气专场' }).count()
  const navAct = await p3.locator('.header-menu li', { hasText: '活动' }).count()
  log('一级导航收敛为「活动」且不再单列「节气专场」', navSolar === 0 && navAct >= 1,
    `一级「节气专场」${navSolar} 项 / 「活动」${navAct} 项`)
  const footLink = await p3.locator('a, li', { hasText: '节气专场' }).count()
  log('页脚「特色服务」仍保留节气专场二级入口', footLink >= 1, `命中 ${footLink} 处`)
  const railLink = p3.locator('.flash-solar')
  log('首页秒杀楼层有「节气专场」入口', (await railLink.count()) > 0)
  if ((await railLink.count()) > 0) {
    await railLink.first().click()
    await p3.waitForURL('**/solar-term', { timeout: 8000 })
    log('首页入口跳进专场页', p3.url().includes('/solar-term'), p3.url())
  } else {
    log('首页入口跳进专场页', false, '入口缺失')
  }
  await p3.close()

  log('全程无控制台报错 / 无失败请求 / 无 4xx 资源', errors.length === 0, errors.slice(0, 3).join(' | '))
  await browser.close()

  console.log(`\n合计 ${pass + fail} 项，PASS ${pass}，FAIL ${fail}`)
  console.log('截图目录：', OUT)
  // 推迟一拍再退：Windows 下立刻 exit 会撞 libuv 断言，以 127 退出把全绿判成红
  process.exitCode = fail ? 1 : 0
  setTimeout(() => process.exit(fail ? 1 : 0), 250)
}

main().catch((e) => {
  console.error('测试异常：', e.message)
  process.exit(1)
})
