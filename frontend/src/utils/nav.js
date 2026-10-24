/**
 * 仅允许站内绝对路径（/x）：拒绝 //evil.com、/\evil.com、http(s)://、javascript: 等
 * 开放重定向载荷。通知链接与登录回跳地址都可能来自可被构造的输入，跳转前必须过闸。
 */
export function isSafeInternalPath(v) {
  return typeof v === 'string' && v.startsWith('/') && !v.startsWith('//') && !v.startsWith('/\\')
}
