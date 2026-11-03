/**
 * 分享出口公共件：拼深链 + 复制。
 *
 * 为什么必须有回退：`navigator.clipboard` 只在安全上下文（https/localhost）里存在，
 * 演示与答辩常走 http 内网 IP，直接调用会 undefined，「分享」就变成点了没反应的按钮。
 */

const SHARECODE_KEY = 'fresh_share_code'
const SHARECODE_VALID = /^[A-Za-z0-9]{4,64}$/

/**
 * 记住进站时的 sharecode（WorkBuddy 托管域名的网关凭据）。
 * 首次带码进站后网关会种 cookie 放行本浏览器，但「复制链接」给别人的是
 * 一条全新 URL——不带码就会被网关 403「链接不完整」，所以分享链接必须补码。
 * localStorage 而非 sessionStorage：分享是跨天行为，本次进站记住长期有效。
 */
export function captureShareCode(search = window.location.search) {
  const raw = new URLSearchParams(search).get('sharecode')
  if (raw && SHARECODE_VALID.test(raw)) {
    try { localStorage.setItem(SHARECODE_KEY, raw) } catch (e) { /* 隐私模式等存储不可用时静默 */ }
  }
}

/** 当前应附着在分享链接上的 sharecode：URL 现有优先，回退首次进站的记忆 */
function shareCodeValue() {
  const fromUrl = new URLSearchParams(window.location.search).get('sharecode')
  if (fromUrl && SHARECODE_VALID.test(fromUrl)) return fromUrl
  try {
    const v = localStorage.getItem(SHARECODE_KEY)
    return v && SHARECODE_VALID.test(v) ? v : null
  } catch (e) {
    return null
  }
}

export function withShareCode(url) {
  const code = shareCodeValue()
  if (!code) return url
  // localhost/内网演示等无码环境原样返回，不污染链接
  return url + (url.includes('?') ? '&' : '?') + 'sharecode=' + encodeURIComponent(code)
}

export function pageUrl(path) {
  return withShareCode(window.location.origin + path)
}

export async function copyToClipboard(text) {
  const value = String(text ?? '')
  if (!value) return false
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(value)
      return true
    }
  } catch (e) {
    // 权限被拒或通道不可用，继续走回退
  }
  try {
    const ta = document.createElement('textarea')
    ta.value = value
    ta.setAttribute('readonly', '')
    ta.style.position = 'fixed'
    ta.style.left = '-9999px'
    document.body.appendChild(ta)
    ta.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  } catch (e) {
    return false
  }
}

/** 复制并给反馈；失败时把链接原文显示出来，用户至少能手选复制 */
export async function shareLink(ElMessage, href, okPrefix) {
  const ok = await copyToClipboard(href)
  if (ok) ElMessage.success(`${okPrefix}已复制：${href}`)
  else ElMessage.warning(`浏览器不允许自动复制，请手动复制：${href}`)
  return ok
}
