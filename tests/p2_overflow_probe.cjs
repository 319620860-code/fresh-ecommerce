// 定位移动端横向溢出元素
const { chromium } = require('playwright-core')
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const BASE = 'http://localhost:8081'

async function main() {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } })
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder^="用户名"]', 'shop')
  await page.fill('input[placeholder="密码"]', '123456')
  await page.click('button.submit-btn')
  await page.waitForTimeout(1500)

  for (const path of ['/merchant/marketing-templates', '/merchant/products']) {
    await page.goto(BASE + path)
    await page.waitForTimeout(1200)
    const wide = await page.evaluate(() => {
      const vw = document.documentElement.clientWidth
      const out = []
      document.querySelectorAll('*').forEach((el) => {
        const r = el.getBoundingClientRect()
        if (r.right > vw + 2 || r.left < -2) {
          const cls = (el.className && typeof el.className === 'string') ? el.className.split(' ').slice(0, 2).join('.') : ''
          out.push(`${el.tagName.toLowerCase()}${cls ? '.' + cls : ''} right=${Math.round(r.right)} w=${Math.round(r.width)}`)
        }
      })
      return { vw, sw: document.documentElement.scrollWidth, out: out.slice(0, 12) }
    })
    console.log(`\n== ${path} vw=${wide.vw} scrollWidth=${wide.sw}`)
    wide.out.forEach((l) => console.log('  ', l))
  }
  await browser.close()
}
main().catch((e) => { console.error(e); process.exit(2) })
