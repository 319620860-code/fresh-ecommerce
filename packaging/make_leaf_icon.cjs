// 用 Edge 渲染 favicon.svg（绿叶）并截图为 256x256 PNG
const { chromium } = require('playwright-core')
const fs = require('fs')

const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const SVG = 'D:/biyesheji/fresh-ecommerce/frontend/public/favicon.svg'
const OUT = 'D:/fresh-demo/app/leaf-icon.png'

async function main() {
  const svg = fs.readFileSync(SVG, 'utf8')
  const html = `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
    html,body{margin:0;padding:0;background:transparent}
    .box{width:256px;height:256px}
    svg{width:256px;height:256px;display:block}
  </style></head><body><div class="box">${svg}</div></body></html>`

  const browser = await chromium.launch({ executablePath: EDGE, headless: true })
  const page = await browser.newPage({ viewport: { width: 256, height: 256 } })
  await page.setContent(html)
  await page.waitForTimeout(500)
  await page.screenshot({ path: OUT, omitBackground: true })
  await browser.close()
  console.log('PNG 已生成:', OUT, fs.statSync(OUT).size, 'bytes')
}

main().catch((e) => { console.error(e); process.exit(1) })