import request from './request'

/** 绿色账本：惜食减碳贡献汇总 + 最近记录 */
export function memberGreen() {
  return request.get('/member/green')
}
