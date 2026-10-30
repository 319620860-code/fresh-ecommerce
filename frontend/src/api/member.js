import request from './request'

/** 会员中心信息：等级 / 折扣率 / 积分 / 成长值 / 升级进度 */
export function memberInfo() {
  return request.get('/member/info')
}

/** 积分流水（按时间倒序分页） */
export function memberPointsLedger(params) {
  return request.get('/member/points/ledger', { params })
}

/** 每日签到状态 */
export function memberCheckinStatus() {
  return request.get('/member/checkin')
}

/** 每日签到（+5 积分） */
export function memberCheckin() {
  return request.post('/member/checkin')
}

/** 电子会员卡（会员号 + 条码 + 权益） */
export function memberCard() {
  return request.get('/member/card')
}
