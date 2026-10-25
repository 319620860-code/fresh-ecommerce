/* 今日新功能全方位测试：认证全链路 + 业务 e2e + 安全越权 + 导出/告警 + 持久化探测
 * 运行前提：本地已起 web-online 实例（PORT=4599，STATE_DIR 指向隔离目录）
 * 判定口径：成功 = HTTP<400 且 code∈{200,0}；预期失败 = 非成功（且非 HTTP 500 崩溃）
 */
  const fs = require('fs')
  const path = require('path')
  const BASE = 'http://127.0.0.1:4599'
const STATE_DIR = process.env.STATE_DIR || '/tmp/fresh_v'
const PWD = '123456'

let pass = 0, fail = 0, warn = 0
const failures = []
function check(name, ok, extra) {
  if (ok) { pass++; console.log(`  [PASS] ${name}${extra ? '  (' + extra + ')' : ''}`) }
  else { fail++; failures.push(name + (extra ? '  (' + extra + ')' : '')); console.log(`  [FAIL] ${name}${extra ? '  (' + extra + ')' : ''}`) }
}
function warnOnly(name, extra) { warn++; console.log(`  [WARN] ${name}${extra ? '  (' + extra + ')' : ''}`) }
function skip(name, extra) { console.log(`  [SKIP] ${name}${extra ? '  (' + extra + ')' : ''}`) }

async function req(method, path, body, token) {
  const h = { 'Content-Type': 'application/json' }
  if (token) h['Authorization'] = 'Bearer ' + token
  const res = await fetch(BASE + path, { method, headers: h, body: body ? JSON.stringify(body) : null })
  let json = null
  const txt = await res.text()
  try { json = JSON.parse(txt) } catch (e) {}
  return { status: res.status, json, txt }
}
function ok(r) { return r.status < 400 && r.json && (r.json.code === 200 || r.json.code === 0) }
function data(r) { return r.json && r.json.data }
function isCrash(r) { return r.status >= 500 }

const rnd = Math.random().toString(36).slice(2, 8)
const UA = 'utest_' + rnd
const PA = 'pw_' + rnd
const phoneA = '139' + String(Math.floor(Math.random() * 1e8)).padStart(8, '0')
const phoneNew = '137' + String(Math.floor(Math.random() * 1e8)).padStart(8, '0')

;(async () => {
  // ================= A. 认证全链路 =================
  console.log('\n===== A. 认证全链路（今日改 password.js/auth.js/jwt.js/Login.vue）=====')
  // A1 注册
  let r = await req('POST', '/api/auth/register', { username: UA, password: PA, nickname: '测试用户甲', phone: phoneA })
  check('A1 用户名注册新用户', ok(r), r.json && r.json.message)
  const uaId = data(r)

  // A2 正确密码登录
  r = await req('POST', '/api/auth/login', { username: UA, password: PA })
  check('A2 注册后正确密码登录', ok(r) && data(r) && data(r).token, r.json && r.json.message)
  let tokA = data(r) && data(r).token
  const roleA = data(r) && data(r).user && data(r).user.role
  check('A2b 登录返回 role=USER', roleA === 'USER', String(roleA))

  // A3 错误密码
  r = await req('POST', '/api/auth/login', { username: UA, password: 'wrongpwd' })
  check('A3 错误密码登录被拒', !ok(r) && !isCrash(r), `status=${r.status} code=${r.json && r.json.code}`)

  // A4 哈希落库（用 diag 返回的真实数据目录读 state.json）
  try {
    const diag = await req('GET', '/api/system/diag')
    const dir = (data(diag) && data(diag).dir) || STATE_DIR
    const st = JSON.parse(fs.readFileSync(path.join(dir, 'state.json'), 'utf8'))
    const me = st.users.find((u) => u.username === UA)
    check('A4 密码以 scrypt 哈希落库(非明文)', !!me && typeof me.password === 'string' && me.password.startsWith('scrypt$') && me.password !== PA, me ? me.password.slice(0, 20) + '…' : 'user-not-found')
    // 全库无该明文
    const leak = st.users.some((u) => u.password === PA)
    check('A4b 全库无该用户明文密码', !leak)
  } catch (e) { check('A4 读取 state.json 验证哈希', false, e.message) }

  // A5 手机号+密码登录
  r = await req('POST', '/api/auth/login', { username: phoneA, password: PA })
  check('A5 手机号+密码登录', ok(r) && data(r) && data(r).token, r.json && r.json.message)

  // A6 短信登录（未注册手机号 → 自动注册）
  r = await req('POST', '/api/auth/sms/send', { phone: phoneNew, scene: 'LOGIN' })
  const otp = data(r) && data(r).code
  check('A6a 短信验证码发送(mock回显)', ok(r) && !!otp, r.json && r.json.message)
  if (otp) {
    r = await req('POST', '/api/auth/sms/login', { phone: phoneNew, code: otp })
    check('A6b 未注册手机号验证码登录自动建号', ok(r) && data(r) && data(r).registered === true && data(r).token, r.json && r.json.message)
  }

  // A7 未登录访问受保护接口
  r = await req('GET', '/api/auth/profile')
  check('A7 未登录访问 profile → 401', !ok(r), `status=${r.status}`)

  // A8 登录态 profile
  r = await req('GET', '/api/auth/profile', null, tokA)
  check('A8 登录态 profile 返回本人', ok(r) && data(r) && data(r).username === UA, r.json && r.json.message)

  // A9 伪造/旧密钥令牌
  const crypto = require('crypto')
  function forge(secret, role) {
    const b64 = (x) => Buffer.from(JSON.stringify(x)).toString('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_')
    const hd = b64({ alg: 'HS256', typ: 'JWT' })
    const pl = b64({ sub: 'hacker', role, username: 'hacker', userId: 1, iat: Math.floor(Date.now() / 1000), exp: Math.floor(Date.now() / 1000) + 86400 })
    const sig = crypto.createHmac('sha256', secret).update(hd + '.' + pl).digest('base64').replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_')
    return hd + '.' + pl + '.' + sig
  }
  r = await req('GET', '/api/auth/profile', null, forge('totally-wrong-secret', 'ADMIN'))
  check('A9a 随机密钥伪造令牌 → 401', !ok(r) && !isCrash(r), `status=${r.status}`)
  r = await req('GET', '/api/admin/overview', null, forge('fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod', 'ADMIN'))
  check('A9b 旧硬编码密钥伪造ADMIN → 401', !ok(r) && !isCrash(r), `status=${r.status}`)

  // A10 找回密码 reset
  r = await req('POST', '/api/auth/sms/send', { phone: phoneA, scene: 'RESET' })
  const otpR = data(r) && data(r).code
  if (otpR) {
    const newP = PA + 'x'
    r = await req('POST', '/api/auth/sms/reset', { phone: phoneA, code: otpR, newPassword: newP })
    check('A10a 验证码找回密码', ok(r), r.json && r.json.message)
    r = await req('POST', '/api/auth/login', { username: UA, password: newP })
    check('A10b 新密码可登录', ok(r) && data(r) && data(r).token, r.json && r.json.message)
    r = await req('POST', '/api/auth/login', { username: UA, password: PA })
    check('A10c 旧密码失效', !ok(r) && !isCrash(r), `status=${r.status}`)
    var curPwdA = newP
  } else { skip('A10 找回密码', '未拿到验证码') }

  // A11 登录态改密 change（reset 已吊销旧令牌，先用最新密码重登换新令牌）
  tokA = await (async () => { const rr = await req('POST', '/api/auth/login', { username: UA, password: curPwdA || PA }); return data(rr) && data(rr).token })()
  r = await req('POST', '/api/auth/sms/send', { phone: phoneA, scene: 'CHANGE' }, tokA)
  const otpC = data(r) && data(r).code
  if (otpC) {
    const newP2 = (curPwdA || PA) + 'y'
    r = await req('POST', '/api/auth/sms/change', { code: otpC, newPassword: newP2 }, tokA)
    check('A11a 登录态修改密码', ok(r), r.json && r.json.message)
    r = await req('POST', '/api/auth/login', { username: UA, password: newP2 })
    check('A11b 改密后新密码登录', ok(r), r.json && r.json.message)
    var finalPwdA = newP2
  } else { skip('A11 改密', '未拿到验证码') }

  // A12 注销（造无订单账号）
  const UD = 'utest_del_' + rnd
  await req('POST', '/api/auth/register', { username: UD, password: PA, nickname: '待注销', phone: phoneNew })
  r = await req('POST', '/api/auth/login', { username: UD, password: PA })
  const tokD = data(r) && data(r).token
  r = await req('POST', '/api/auth/deactivate', { password: PA }, tokD)
  check('A12a 正确密码注销账号', ok(r), r.json && r.json.message)
  r = await req('POST', '/api/auth/login', { username: UD, password: PA })
  check('A12b 注销后无法登录', !ok(r) && !isCrash(r), `status=${r.status}`)

  // ================= B. 业务 e2e 回归 =================
  console.log('\n===== B. 业务 e2e 回归（今日改 store.js 密码迁移，需确认不破坏业务）=====')
  // 用最新密码重新登录，规避改密造成的令牌吊销
  let tok = await (async () => { const rr = await req('POST', '/api/auth/login', { username: UA, password: (typeof finalPwdA !== 'undefined' ? finalPwdA : (typeof curPwdA !== 'undefined' ? curPwdA : PA)) }); return data(rr) && data(rr).token })()
  check('B0 用最新密码重新登录(换有效令牌)', !!tok)
  // B1 商品列表
  r = await req('GET', '/api/products?page=1&size=50')
  const prods = data(r) && data(r).records
  check('B1 商品列表非空', ok(r) && Array.isArray(prods) && prods.length > 0, `n=${prods && prods.length}`)
  // 选一个在架、单价>=50(过起送价)、非冷链商品
  let pick = (prods || []).find((p) => p.status === 1 && Number(p.price) >= 50 && p.coldChainRequired !== 1)
  if (!pick) pick = (prods || []).filter((p) => p.status === 1 && p.coldChainRequired !== 1).sort((a, b) => b.price - a.price)[0]
  check('B1b 选到在架非冷链商品', !!pick, pick ? `${pick.id} ¥${pick.price}` : 'none')
  // B2 详情
  r = await req('GET', '/api/products/' + pick.id)
  check('B2 商品详情', ok(r) && data(r) && data(r).id === pick.id, r.json && r.json.message)
  // B3 分类
  r = await req('GET', '/api/categories')
  check('B3 分类列表', ok(r), r.json && r.json.message)
  // B4 建地址
  r = await req('POST', '/api/addresses', { receiver: '测试甲', phone: phoneA, province: '四川省', city: '成都市', district: '双流区', detail: '航空港南路88号', inColdZone: true }, tok)
  const addrId = data(r)
  check('B4 创建收货地址', ok(r) && !!addrId, r.json && r.json.message)
  // B5 加购
  r = await req('POST', '/api/cart', { productId: pick.id, quantity: 2 }, tok)
  check('B5 加入购物车', ok(r), r.json && r.json.message)
  // B6 购物车列表
  r = await req('GET', '/api/cart', null, tok)
  check('B6 购物车含商品', ok(r) && Array.isArray(data(r)) && data(r).some((c) => c.productId === pick.id), r.json && r.json.message)
  // B7 下单（直购，避开10秒频控：此时距上次下单>10s）
  r = await req('POST', '/api/orders', { addressId: addrId, productId: pick.id, quantity: 1 }, tok)
  const order = data(r)
  check('B7 创建订单', ok(r) && order && order.orderNo, r.json && r.json.message)
  const orderNo = order && order.orderNo
  const orderId = order && order.id
  // B8 创建支付
  r = await req('POST', '/api/payments/create', { orderId: orderId }, tok)
  const pay = data(r)
  check('B8 创建支付单', ok(r) && pay && pay.payNo, r.json && r.json.message)
  const payNo = pay && pay.payNo
  // B9 确认支付
  r = await req('POST', '/api/payments/' + payNo + '/confirm', {}, tok)
  check('B9 确认支付', ok(r), r.json && r.json.message)
  // B10 订单状态
  r = await req('GET', '/api/orders/' + orderNo, null, tok)
  const st10 = data(r) && data(r).status
  check('B10 订单详情状态=PAID/SHIPPED', ok(r) && ['PAID', 'SHIPPED'].includes(st10), 'status=' + st10)
  // B11 通知含支付成功
  r = await req('GET', '/api/notifications', null, tok)
  const notis = data(r)
  check('B11 收到支付成功通知', ok(r) && Array.isArray(notis) && notis.some((n) => n.title && n.title.includes('支付成功')), `n=${notis && notis.length}`)
  // B12 退款申请（尽力，不因状态拒绝而 fail）
  r = await req('POST', '/api/orders/' + orderNo + '/refund/apply', { reason: '测试退款', kind: 'FULL' }, tok)
  if (ok(r)) check('B12 退款申请提交', true, '已受理')
  else if (isCrash(r)) check('B12 退款申请(服务异常)', false, `status=${r.status}`)
  else skip('B12 退款申请', `业务拒绝: ${r.json && r.json.message}`)

  // ================= C. 安全越权 =================
  console.log('\n===== C. 安全越权 / 对抗 =====')
  // 第二个用户 user_b
  const UB = 'utest_b_' + rnd
  await req('POST', '/api/auth/register', { username: UB, password: PA, nickname: '测试用户乙', phone: '135' + String(Math.floor(Math.random() * 1e8)).padStart(8, '0') })
  r = await req('POST', '/api/auth/login', { username: UB, password: PA })
  const tokB = data(r) && data(r).token
  check('C0 第二用户登录', !!tokB)
  // C1 未登录访问 orders
  r = await req('GET', '/api/orders')
  check('C1 未登录访问我的订单 → 401', !ok(r), `status=${r.status}`)
  // C2 user_b 访问 user_a 的订单
  r = await req('GET', '/api/orders/' + orderNo, null, tokB)
  check('C2 越权查看他人订单 → 拒绝', !ok(r) && !isCrash(r), `status=${r.status} code=${r.json && r.json.code}`)
  // C3 user_b 改他人地址
  r = await req('PUT', '/api/addresses/' + addrId, { receiver: '黑客' }, tokB)
  check('C3 越权改他人地址 → 拒绝', !ok(r) && !isCrash(r), `status=${r.status}`)
  // C4 USER 访问 admin 接口
  r = await req('GET', '/api/admin/overview', null, tok)
  check('C4 普通用户访问管理后台 → 拒绝', !ok(r) && !isCrash(r), `status=${r.status}`)
  // C5 伪造 ADMIN 访问 admin overview（旧密钥）
  r = await req('GET', '/api/admin/overview', null, forge('fresh-ecommerce-mock-jwt-secret-2026-do-not-use-in-prod', 'ADMIN'))
  check('C5 伪造ADMIN访问后台 → 401', !ok(r) && !isCrash(r), `status=${r.status}`)
  // C6 XSS 昵称（API 层记录是否原样；前端转义在 UI 脚本验）
  const xssName = '<img src=x onerror=alert(1)>'
  const UX = 'utest_x_' + rnd
  await req('POST', '/api/auth/register', { username: UX, password: PA, nickname: xssName })
  r = await req('POST', '/api/auth/login', { username: UX, password: PA })
  const tokX = data(r) && data(r).token
  r = await req('GET', '/api/auth/profile', null, tokX)
  const backName = data(r) && data(r).nickname
  console.log(`  [INFO] XSS昵称 API 原文返回: ${JSON.stringify(backName)}（前端需转义，见 UI 脚本）`)
  // C7 非法用户名
  r = await req('POST', '/api/auth/register', { username: 'ab', password: PA })
  check('C7 过短用户名注册被拒', !ok(r) && !isCrash(r), `status=${r.status}`)
  r = await req('POST', '/api/auth/register', { username: UA })
  check('C7b 缺密码注册被拒', !ok(r) && !isCrash(r), `status=${r.status}`)

  // ================= E. 导出脱敏 + 告警（管理员） =================
  console.log('\n===== E. 导出脱敏 / 告警端点 =====')
  r = await req('POST', '/api/auth/login', { username: 'admin', password: PWD })
  const tokAdmin = data(r) && data(r).token
  check('E0 管理员登录', !!tokAdmin, r.json && r.json.message)
  r = await req('GET', '/api/system/export', null, tokAdmin)
  const users = data(r) && data(r).users
  check('E1 导出用户表', ok(r) && Array.isArray(users) && users.length > 0, `n=${users && users.length}`)
  const leakPwd = (users || []).filter((u) => u.password)
  check('E1b 导出密码全部脱敏(null)', leakPwd.length === 0, `泄漏数=${leakPwd.length}`)
  r = await req('GET', '/api/system/diag')
  check('E2 健康诊断公开可达', ok(r), r.json && r.json.message)
  // F 告警端点未配置即禁用
  r = await req('POST', '/api/internal/alerts/dispatch', { title: 'x', content: 'y' })
  check('F1 内部告警端点(未配置令牌) → 禁用', !ok(r) && !isCrash(r), `status=${r.status}`)

  console.log(`\n==== 汇总: PASS=${pass} FAIL=${fail} WARN=${warn} ====`)
  if (failures.length) { console.log('失败项:'); failures.forEach((f) => console.log('  ✗ ' + f)) }
  process.exit(fail > 0 ? 1 : 0)
})().catch((e) => { console.error('SCRIPT_ERROR', e); process.exit(2) })
