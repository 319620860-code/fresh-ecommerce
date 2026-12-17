// 深链分享文案（可分享性）判据：直出 HTML 里必须带这一页自己的 title/description/og:*，
// 而不是全站那一条通用标题——链接粘进聊天工具时靠的就是这几个标签。
//
// 用法：
//   node tests/spa_share_meta_check.cjs [BASE]            只验一侧（默认镜像 http://127.0.0.1:3121）
//   BASE_JAVA=http://127.0.0.1:8081 node tests/spa_share_meta_check.cjs   再验「两侧同口径」
//
// 期望串与 Java 侧 SpaMetaControllerTest 逐字相同：同一份期望写两侧，才是双侧同构的证据。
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
  return { status: r.status, html: await r.text() }
}

/** 需要伪造 Host 头时用原生 http：undici/fetch 会忽略调用方设置的 Host（一律按 URL 生成） */
const http = require('http')
function getWithHost(url, headers) {
  return new Promise((resolve, reject) => {
    const u = new URL(url)
    const req = http.request({
      hostname: u.hostname, port: u.port, path: u.pathname + u.search, method: 'GET',
      headers, setHost: false
    }, (res) => {
      let body = ''
      res.setEncoding('utf8')
      res.on('data', (c) => { body += c })
      res.on('end', () => resolve({ status: res.statusCode, html: body }))
    })
    req.on('error', reject)
    req.end()
  })
}

/** 从商品接口取一个真实在架商品，判据不依赖硬编码商品名 */
async function pickProduct(base) {
  const r = await fetch(base + '/api/products?limit=60').then((x) => x.json()).catch(() => null)
  const list = (r && r.data && (r.data.records || r.data.list || r.data)) || []
  const arr = Array.isArray(list) ? list : []
  return arr.find((p) => p && p.name && p.id) || null
}

async function main() {
  console.log(`# 基址 ${BASE}`)

  // ---------- 1) 商品详情：标题=商品名，描述含价格，图片是绝对地址 ----------
  const p = await pickProduct(BASE)
  if (!p) {
    log('取到在架商品（前置）', false, '接口没返回商品，后面判据无从验证')
    process.exitCode = 1
    return
  }
  const prod = await get(BASE, `/product/${p.id}`)
  const pTitle = grab(prod.html, /<title>([^<]*)<\/title>/)
  log('商品深链直出 200', prod.status === 200, `GET /product/${p.id} -> ${prod.status}`)
  log('商品标题=商品名 + 站点后缀', pTitle === `${p.name} · 鲜达生鲜`, pTitle)
  const ogType = grab(prod.html, /<meta property="og:type" content="([^"]*)"/)
  log('og:type=product', ogType === 'product', ogType)
  const ogDesc = grab(prod.html, /<meta property="og:description" content="([^"]*)"/)
  log('og:description 带实付价（两侧同形：镜像 JS number 与 Java 脱零后的字符串一致）',
    !!ogDesc && /现价 ¥[\d.]+/.test(ogDesc), ogDesc)
  const ogImg = grab(prod.html, /<meta property="og:image" content="([^"]*)"/)
  log('og:image 是绝对地址（相对地址在聊天卡片里读不到）', !!ogImg && ogImg.startsWith(BASE), ogImg)
  const metaDesc = grab(prod.html, /name="description"\s+content="([^"]*)"/)
  log('原通用 description 被换成本页描述（不是再补一条）', metaDesc === ogDesc, metaDesc && metaDesc.slice(0, 40))
  log('全站通用标题已从这一页消失', !prod.html.includes('产地直采 · 冷链直达 · 新鲜不隔夜'))

  // ---------- 2) 场次深链：令牌 → 人读文案，且 og:url 带查询串 ----------
  const promo = await get(BASE, '/promotion?session=20261103-14')
  const promoTitle = grab(promo.html, /<title>([^<]*)<\/title>/)
  log('场次深链标题落到那一天那一场', promoTitle === '活动 · 11月3日 14点场', promoTitle)
  const promoUrl = grab(promo.html, /<meta property="og:url" content="([^"]*)"/)
  log('og:url 保留 session 查询串（否则分享出去落到别的场）',
    promoUrl === `${BASE}/promotion?session=20261103-14`, promoUrl)
  const noImg = !/<meta property="og:image"/.test(promo.html)
  log('活动页没有真图就不硬塞占位图', noImg)

  // 非法令牌不得硬凑文案
  const bad = await get(BASE, '/promotion?session=2026-11-03-14')
  const badTitle = grab(bad.html, /<title>([^<]*)<\/title>/)
  log('非法场次令牌回通用会场标题', badTitle === '活动 · 限时秒杀与产地预售', badTitle)

  // ---------- 3) 不认识的深链不得被改写（兜底不能坏） ----------
  const orders = await get(BASE, '/orders')
  const oTitle = grab(orders.html, /<title>([^<]*)<\/title>/)
  // 通用标题随站点升级补了「半小时达」（frontend/index.html），期望串同步更新
  log('未覆盖路径保持通用标题', oTitle === '鲜达生鲜 - 半小时达 · 产地直采 · 冷链直达 · 新鲜不隔夜', oTitle)
  log('未覆盖路径也是 200（SPA 兜底仍在）', orders.status === 200)

  // ---------- 4) 注入面：可变内容进属性必须转义 ----------
  const xss = encodeURIComponent('"><script>alert(1)</script>')
  const inj = await get(BASE, `/products?keyword=${xss}`)
  const injTitle = grab(inj.html, /<title>([^<]*)<\/title>/)
  log('搜索词里的标签被转义，没有裸 <script> 落到 head',
    !!injTitle && !injTitle.includes('<script>') && injTitle.includes('&lt;script&gt;'), injTitle)
  log('整段 HTML 里不存在未转义的注入片段',
    !/<title>[^<]*<script>/i.test(inj.html) && !/og:title" content="[^"]*"><script>/i.test(inj.html))

  // ---------- 5) 绝对地址基座：网关把 Host 换成沙箱名时，按 X-Forwarded-Host 拼 ----------
  const FWD = { 'X-Forwarded-Host': 'public.example.com', 'X-Forwarded-Proto': 'https', Host: '3000-abcd.sandbox.internal' }
  const fwd = await fetch(`${BASE}/product/${p.id}`, { headers: FWD }).then((r) => r.text())
  const fwdImg = (/og:image" content="([^"]*)"/.exec(fwd) || [])[1] || ''
  log('转发头生效：og:image 用公网域名而不是沙箱内网名（外部爬虫抓得到图）',
    fwdImg.startsWith('https://public.example.com/'), fwdImg)
  const poison = (await getWithHost(`${BASE}/product/${p.id}`, {
    'X-Forwarded-Host': 'evil.com/steal', Host: '127.0.0.1:3121'
  })).html
  const poisonUrl = (/og:url" content="([^"]*)"/.exec(poison) || [])[1] || ''
  log('投毒的转发头被整段弃用（退回 Host，绝不拼出可控绝对地址）',
    poisonUrl.startsWith('http://127.0.0.1:3121/'), poisonUrl)

  // ---------- 6) 盲盒深链的规范地址要带 ?box= ----------
  const boxes = await fetch(`${BASE}/api/blind-boxes`).then((r) => r.json()).catch(() => ({ data: [] }))
  const firstBox = (boxes.data || [])[0]
  if (firstBox) {
    const bb = await get(BASE, `/blind-box?box=${firstBox.id}`)
    const bbUrl = (/og:url" content="([^"]*)"/.exec(bb.html) || [])[1] || ''
    log('盲盒 og:url 保留 box 参数（规范地址指向那一盒，不是会场列表）',
      bbUrl.endsWith(`/blind-box?box=${firstBox.id}`), bbUrl)
  }

  // ---------- 7) 两侧同口径（给了 BASE_JAVA 才跑这一条腿） ----------
  if (BASE_JAVA) {
    console.log(`# 对照基址 ${BASE_JAVA}`)
    const pairs = ['/promotion?session=20261103-14', '/solar-term', '/blind-box', '/brand-hall', `/product/${p.id}`]
    for (const path of pairs) {
      const a = await get(BASE, path)
      const b = await get(BASE_JAVA, path)
      const ta = grab(a.html, /<meta property="og:title" content="([^"]*)"/)
      const tb = grab(b.html, /<meta property="og:title" content="([^"]*)"/)
      const da = grab(a.html, /<meta property="og:description" content="([^"]*)"/)
      const db = grab(b.html, /<meta property="og:description" content="([^"]*)"/)
      log(`两侧 og:title 逐字相等 ${path}`, ta === tb, `${ta} | ${tb}`)
      log(`两侧 og:description 逐字相等 ${path}`, da === db, `${(da || '').slice(0, 28)} | ${(db || '').slice(0, 28)}`)
    }
  } else {
    console.log('SKIP  两侧同口径对照腿（未给 BASE_JAVA；给了真后端基址才会跑）')
  }

  console.log(`\nPASS=${pass} FAIL=${fail}`)
  process.exitCode = fail ? 1 : 0
}

main().catch((e) => {
  console.error('判据脚本异常：', e && e.message)
  process.exitCode = 1
})
