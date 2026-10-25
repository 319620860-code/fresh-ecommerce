const { chromium } = require('playwright-core')
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const BASE = process.env.BASE || 'http://localhost:8081'
;(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, args: ['--no-sandbox'] })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errs = []
  page.on('pageerror', (e) => errs.push('PAGEERR: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errs.push('CONSOLE: ' + m.text()) })
  page.on('response', (r) => { if (r.status() >= 400) errs.push('HTTP ' + r.status() + ' ' + r.url().replace(BASE, '')) })
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' }).catch((e) => console.log('goto err:', e.message))
  await page.waitForTimeout(2500)
  console.log('URL:', page.url())
  const inputs = await page.$$eval('input', (els) => els.map((e) => ({ ph: e.getAttribute('placeholder'), cls: e.className })))
  console.log('INPUTS:', JSON.stringify(inputs))
  const btns = await page.$$eval('button', (els) => els.map((e) => (e.textContent || '').trim()).filter(Boolean).slice(0, 8))
  console.log('BUTTONS:', JSON.stringify(btns))
  const bodyText = await page.evaluate(() => (document.body.innerText || '').slice(0, 200))
  console.log('BODY:', JSON.stringify(bodyText))
  console.log('ERRORS(' + errs.length + '):')
  errs.slice(0, 15).forEach((e) => console.log('  ! ' + e))
  await browser.close()
})().catch((e) => { console.error('SCRIPT_ERR', e); process.exit(2) })
