/**
 * 分享出口公共件：拼深链 + 复制。
 *
 * 为什么必须有回退：`navigator.clipboard` 只在安全上下文（https/localhost）里存在，
 * 演示与答辩常走 http 内网 IP，直接调用会 undefined，「分享」就变成点了没反应的按钮。
 */

export function pageUrl(path) {
  return window.location.origin + path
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
