/**
 * 登录回跳：把「本来要去哪」带过登录页，并在回来时重新判一次权限。
 *
 * 为什么必须自己判：`?redirect=` 是外部可改的入参，直接 `router.push(redirect)` 就等于
 * 开放重定向——`https://本站/login?redirect=//evil.com` 会被浏览器当绝对地址跳出站外，
 * 本站从此变成钓鱼跳转的合法中继。所以只认「以单个斜杠开头的站内路径」。
 */

const ROLE_PREFIX = { '/merchant': 'MERCHANT', '/admin': 'ADMIN', '/rider': 'RIDER' }

/** 只接受站内绝对路径；拒绝 //host、协议头、反斜杠与指向登录页自身的值 */
export function safeInternalPath(p) {
  if (typeof p !== 'string' || !p) return null
  if (!p.startsWith('/') || p.startsWith('//')) return null
  if (p.includes('\\') || p.includes('://')) return null
  if (p === '/login' || p.startsWith('/login?') || p.startsWith('/login/')) return null
  return p
}

/** 该角色是否有权落在这一页：只有明确的三个角色前缀参与判定，其余（用户页）不拦 */
export function roleAllows(role, path) {
  const hit = Object.keys(ROLE_PREFIX).find((p) => path === p || path.startsWith(`${p}/`) || path.startsWith(`${p}?`))
  return !hit || ROLE_PREFIX[hit] === role
}

export function roleHome(role) {
  if (role === 'MERCHANT') return '/merchant/dashboard'
  if (role === 'ADMIN') return '/admin/dashboard'
  if (role === 'RIDER') return '/rider'
  return '/home'
}

/** 登录成功后的落点：回跳目标合法且角色匹配才用它，否则回该角色首页 */
export function postLoginPath(role, redirect) {
  const back = safeInternalPath(redirect)
  if (back && roleAllows(role, back)) return back
  return roleHome(role)
}
