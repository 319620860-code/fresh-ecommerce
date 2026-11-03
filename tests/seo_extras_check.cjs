// SEO 收口判据（/scan 参数化 + 品牌 deep link + robots/sitemap，两侧同口径）：
//   ① /scan?barcode=<合法条码> 直出该商品的 og:type=product 分享卡，条码非法退通用文案；
//   ② /brand-hall?shop=<id> 标题带店名，找不到/未过审退通用文案；
//   ③ robots.txt 指路 sitemap，sitemap 覆盖公开页 + 全部在售 /product/:id。
//
// 用法：
//   node tests/seo_extras_check.cjs [BASE]                 只验一侧（默认镜像 http://127.0.0.1:3121）
//   BASE_JAVA=http://127.0.0.1:8081 node tests/seo_extras_check.cjs   再验「两侧同口径」
//
// 条码规则与 lib/barcode.js / ProductServiceImpl.scan 同源：69 + 8 位商品号 + Luhn 校验位。
const BASE = (process.argv[2] || process.env.BASE || 'http://127.0.0.1:3121').replace(/\/$/, '')
const BASE_JAVA = process.env.BASE_JAVA ? process.env.BASE_JAVA.replace(/\/$/, '') : null

let pass = 0
let fail = 0
function log(name, ok, extra = '') {
  if (ok) pass++
  else fail++
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`)
}

const grab = (html, re) => {
  const m = re.exec(html)
  return m ? m[1] : null
}

async function get(base, path) {
  const r = await fetch(base + path)
  return { status: r.status, text: await r.text(), type: r.headers.get('content-type') || '' }
}

/** 与镜像 lib/barcode.js 同源：69 + 8 位编号 + Luhn 校验位 */
function makeBarcode(id) {
  const base = '69' + String(Number(id) % 100000000).padStart(8, '0')
  let sum = 0
  let dbl = true
  for (let i = base.length - 1; i >= 0; i--) {
    let d = Number(base[i])
    if (dbl) {
      d *= 2
      if (d > 9) d -= 9
    }
    sum += d
    dbl = !dbl
  }
  return base + String((10 - (sum % 10)) % 10)
}

async function checkSide(base) {
  console.log(`\n# 基址 ${base}`)
  const GENERIC_SCAN = '扫码购 · 条码查商品'
  const GENERIC_BRAND = '品牌馆 · 认证入驻商家'

  // ---------- 1) robots.txt：指路 sitemap，挡 /api/ ----------
  const robots = await get(base, '/robots.txt')
  log('robots.txt 200 + text/plain', robots.status === 200 && robots.type.includes('text/plain'),
    `GET /robots.txt -> ${robots.status} ${robots.type}`)
  log('robots.txt Allow:/ + Disallow:/api/', robots.text.includes('User-agent: *') && robots.text.includes('Disallow: /api/'))
  log('robots.txt 指路 sitemap', /Sitemap: \S+\/sitemap\.xml/.test(robots.text), robots.text.trim())

  // ---------- 2) sitemap.xml：公开页 + 在售商品，绝对地址 ----------
  const sm = await get(base, '/sitemap.xml')
  const locs = [...sm.text.matchAll(/<loc>([^<]+)<\/loc>/g)].map((m) => m[1])
  log('sitemap.xml 200 + application/xml', sm.status === 200 && sm.type.includes('application/xml'),
    `GET /sitemap.xml -> ${sm.status} ${sm.type}`)
  log('sitemap 覆盖公开页', ['/products', '/promotion', '/brand-hall', '/scan'].every((p) => locs.some((l) => l.endsWith(p))))
  log('sitemap 覆盖在售商品', locs.some((l) => /\/product\/\d+$/.test(l)), `${locs.filter((l) => l.includes('/product/')).length} 条商品`)
  log('sitemap loc 是绝对地址', locs.length > 0 && locs.every((l) => /^https?:\/\//.test(l)))
  // 与 robots.txt 里的 Sitemap 指向一致（同一 origin 口径）
  const smUrl = /Sitemap: (\S+)/.exec(robots.text)
  log('robots 的 Sitemap 与站点同源', !!smUrl && locs.length > 0 && smUrl[1].startsWith(new URL(locs[0]).origin))

  // ---------- 3) /scan 参数化：合法条码 → 商品分享卡 ----------
  const r = await fetch(base + '/api/products?limit=60').then((x) => x.json()).catch(() => null)
  const list = (r && r.data && (r.data.records || r.data.list || r.data)) || []
  const arr = Array.isArray(list) ? list : []
  const p = arr.find((x) => x && x.name && x.id)
  if (!p) {
    log('取到在架商品（前置）', false, '接口没返回商品，/scan 判据无从验证')
    fail++
  } else {
    const bc = makeBarcode(p.id)
    const scan = await get(base, `/scan?barcode=${bc}`)
    const scanTitle = grab(scan.text, /<title>([^<]*)<\/title>/)
    log('/scan 合法条码 200', scan.status === 200, `GET /scan?barcode=${bc} -> ${scan.status}`)
    log('/scan og:type=product', grab(scan.text, /property="og:type" content="([^"]*)"/) === 'product')
    log('/scan 标题带商品名', !!scanTitle && scanTitle.includes(p.name), scanTitle)
    log('/scan og:url 保留 barcode 参数', (grab(scan.text, /property="og:url" content="([^"]*)"/) || '').includes(`barcode=${bc}`))
    const bad = await get(base, '/scan?barcode=abc')
    log('/scan 非法条码退通用文案', grab(bad.text, /<title>([^<]*)<\/title>/) === GENERIC_SCAN)
  }

  // ---------- 4) /brand-hall 深链：?shop=<id> → 店名上标题 ----------
  const ps = await fetch(base + '/api/public/promo-shops').then((x) => x.json()).catch(() => null)
  const shops = (ps && ps.data) || []
  const shop = Array.isArray(shops) ? shops.find((s) => s && s.shopName && s.id) : null
  if (!shop) {
    log('取到过审店铺（前置）', false, 'promo-shops 没返回店铺，brand 判据无从验证')
    fail++
  } else {
    const hall = await get(base, `/brand-hall?shop=${shop.id}`)
    const hallTitle = grab(hall.text, /<title>([^<]*)<\/title>/)
    log('/brand-hall?shop= 200', hall.status === 200)
    log('品牌深链标题带店名', !!hallTitle && hallTitle.includes(shop.shopName), hallTitle)
    log('品牌深链 og:url 保留 shop 参数', (grab(hall.text, /property="og:url" content="([^"]*)"/) || '').includes(`shop=${shop.id}`))
  }
  const miss = await get(base, '/brand-hall?shop=999999')
  log('品牌深链无此店退通用文案', grab(miss.text, /<title>([^<]*)<\/title>/) === GENERIC_BRAND)

  // ---------- 5) HEAD 语义：robots/sitemap 对 HEAD 同样可达 ----------
  const head = await fetch(base + '/robots.txt', { method: 'HEAD' })
  log('HEAD /robots.txt 200', head.status === 200, `HEAD -> ${head.status}`)
}

async function main() {
  await checkSide(BASE)
  if (BASE_JAVA) await checkSide(BASE_JAVA)

  console.log(`\n=== ${pass} PASS / ${fail} FAIL ===`)
  if (fail > 0) process.exitCode = 1
}

main().catch((e) => {
  console.error('check 崩溃：', e)
  process.exitCode = 1
})
