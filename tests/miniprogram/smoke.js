/**
 * 小程序端冒烟验证：驱动真实页面代码，打线上真实接口。
 *
 * 运行：node tests/miniprogram/smoke.js
 * 退出码：0 = 全部通过；1 = 有断言失败
 */
const h = require('./harness')

let pass = 0
let fail = 0
const failures = []

function ok(name, cond, detail) {
  if (cond) {
    pass += 1
    console.log(`  [PASS] ${name}`)
  } else {
    fail += 1
    failures.push(name + (detail ? ` — ${detail}` : ''))
    console.log(`  [FAIL] ${name}${detail ? ' — ' + detail : ''}`)
  }
}

function section(title) {
  console.log(`\n=== ${title} ===`)
}

async function main() {
  /* ---------------- 1. 应用启动 ---------------- */
  section('1. 应用启动')
  const app = h.bootApp()
  ok('App 注册并执行 onLaunch', !!app && !!app.globalData)
  ok('baseUrl 指向线上后端', /^https:\/\/.+?\/api$/.test(app.globalData.baseUrl), app.globalData.baseUrl)

  /* ---------------- 2. 首页 ---------------- */
  section('2. 首页（匿名）')
  h.resetLog()
  const index = h.loadPage('pages/index/index.js')
  index.onLoad()
  await h.sleep(2500)

  ok('商品列表有数据', index.data.products.length > 0, `products=${index.data.products.length}`)
  ok('分页 total 有值', Number(index.data.total) > 0, `total=${index.data.total}`)
  const first = index.data.products[0] || {}
  ok('商品字段完整（id/name/price）', !!first.id && !!first.name && /\d+\.\d{2}/.test(String(first.price)), JSON.stringify(first).slice(0, 120))
  ok('图片路径已补全为绝对地址', /^https:\/\/.+/.test(String(first.mainImage)), first.mainImage)
  ok('分类已加载', index.data.categories.length > 0, `categories=${index.data.categories.length}`)
  ok('分类有 name 字段', !!(index.data.categories[0] || {}).name, JSON.stringify(index.data.categories[0] || {}).slice(0, 80))
  const indexReq = h.getRequests().filter((r) => !r.auth)
  ok('匿名接口未携带令牌', indexReq.every((r) => r.auth === false))
  ok('请求命中 /products 与 /categories',
    indexReq.some((r) => /\/products\?/.test(r.url)) && indexReq.some((r) => /\/categories/.test(r.url)))

  // 分类筛选
  h.resetLog()
  index.onSelectCategory({ currentTarget: { dataset: { id: index.data.categories[0].id } } })
  await h.sleep(1800)
  ok('按分类筛选后仍有数据或空集且无异常', Array.isArray(index.data.products), `products=${index.data.products.length}`)

  // 搜索
  h.resetLog()
  index.onSearchInput({ detail: { value: '鸡蛋' } })
  index.onSearch()
  await h.sleep(1800)
  ok('搜索「鸡蛋」返回结果', index.data.products.length > 0, `products=${index.data.products.length}`)
  ok('搜索结果请求带 keyword', h.getRequests().some((r) => /keyword=/.test(decodeURIComponent(r.url))))

  /* ---------------- 3. 商品详情 ---------------- */
  section('3. 商品详情（匿名）')
  h.resetLog()
  const detail = h.loadPage('pages/detail/detail.js')
  const pid = first.id
  detail.onLoad({ id: String(pid) })
  await h.sleep(2000)

  ok('详情加载成功', !!detail.data.product, 'product=null')
  const p = detail.data.product || {}
  ok('详情价格是两位小数字符串', /\d+\.\d{2}/.test(String(p.price)), p.price)
  ok('详情图片为绝对地址', /^https:\/\/.+/.test(String(p.image)), p.image)
  ok('库存为数字', typeof p.stock === 'number', String(p.stock))
  ok('标题已设置', h.log.titles.length > 0, JSON.stringify(h.log.titles))

  // 数量步进
  detail.onPlus()
  ok('加数量生效', detail.data.quantity === 2, String(detail.data.quantity))
  detail.onMinus()
  ok('减数量生效', detail.data.quantity === 1, String(detail.data.quantity))

  /* ---------------- 4. 未登录态的拦截 ---------------- */
  section('4. 未登录态拦截')
  h.resetLog()
  h.setToken('') // 明确清空
  const app2 = h.getAppRef()
  app2.globalData.token = ''
  detail.onBuyNow()
  await h.sleep(300)
  ok('未登录点「立即购买」跳登录页',
    h.log.nav.some((n) => n.url.indexOf('/pages/login/login') >= 0),
    JSON.stringify(h.log.nav))

  h.resetLog()
  const cart = h.loadPage('pages/cart/cart.js')
  cart.onShow()
  await h.sleep(400)
  ok('未登录购物车不请求接口', h.getRequests().length === 0, `requests=${h.getRequests().length}`)
  ok('未登录购物车为空列表', cart.data.items.length === 0)

  /* ---------------- 5. 登录态：请求头构造 ---------------- */
  section('5. 登录态（令牌注入）')
  h.resetLog()
  // 用假令牌验证「请求头怎么带」与「401 怎么兜底」，不去猜测真实账号口令
  h.setToken('fake-token-for-header-check')
  const app3 = h.getAppRef()
  app3.globalData.token = 'fake-token-for-header-check'
  const cart2 = h.loadPage('pages/cart/cart.js')
  cart2.onShow()
  await h.sleep(2000)

  const authed = h.getRequests().filter((r) => r.auth)
  ok('携带令牌的请求已发出', authed.length > 0, `authed=${authed.length}`)
  ok('请求打到 /cart', authed.some((r) => /\/cart$/.test(r.url)), JSON.stringify(authed.map((r) => r.url)))
  ok('401 后清空本地令牌', !h.storage.get('fresh_token') || h.storage.get('fresh_token') === '',
    String(h.storage.get('fresh_token')))
  ok('401 后跳转登录页', h.log.nav.some((n) => n.url.indexOf('/pages/login/login') >= 0),
    JSON.stringify(h.log.nav))

  /* ---------------- 6. 登录页表单校验 ---------------- */
  section('6. 登录页表单校验')
  h.resetLog()
  const login = h.loadPage('pages/login/login.js')
  login.onLoad({})
  login.onSubmit()
  await h.sleep(200)
  ok('空账号密码被前端拦下', h.log.toasts.some((t) => /账号|密码/.test(t)), JSON.stringify(h.log.toasts))
  ok('空提交不发请求', h.getRequests().length === 0, `requests=${h.getRequests().length}`)

  // 错误口令：验证业务错误能被解包成 toast，而不是被当成 HTTP 失败吞掉
  h.resetLog()
  login.onInput({ currentTarget: { dataset: { field: 'username' } }, detail: { value: 'no_such_user_xyz' } })
  login.onInput({ currentTarget: { dataset: { field: 'password' } }, detail: { value: 'wrong-pass' } })
  login.onSubmit()
  await h.sleep(3000)
  ok('错误账号返回业务提示', h.log.toasts.length > 0, JSON.stringify(h.log.toasts))
  ok('错误账号未写入令牌', !h.storage.get('fresh_token'))

  /* ---------------- 7. 订单页未登录 ---------------- */
  section('7. 订单页未登录')
  h.resetLog()
  const orders = h.loadPage('pages/orders/orders.js')
  orders.onLoad({})
  orders.onShow()
  await h.sleep(400)
  ok('未登录不请求订单接口', h.getRequests().length === 0, `requests=${h.getRequests().length}`)
  ok('未登录展示空列表', orders.data.list.length === 0 && orders.data.logged === false)

  /* ---------------- 汇总 ---------------- */
  console.log(`\n${'='.repeat(52)}`)
  console.log(`结果：${pass} 通过 / ${fail} 失败`)
  if (fail) {
    console.log('失败项：')
    failures.forEach((f) => console.log('  - ' + f))
    process.exit(1)
  }
  console.log('全部通过')
}

main().catch((e) => {
  console.error('运行异常：', e)
  process.exit(2)
})
