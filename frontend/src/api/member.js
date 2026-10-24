import request from './request'

/** 会员中心信息：等级 / 折扣率 / 积分 / 成长值 / 升级进度 */
export function memberInfo() {
  return request.get('/member/info')
}
