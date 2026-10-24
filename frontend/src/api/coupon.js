import request from './request'

/** 可领取的优惠券列表（含当前用户已领/可领情况） */
export function couponClaimable() {
  return request.get('/coupons/claimable')
}

/** 领取优惠券 */
export function couponClaim(templateId) {
  return request.post('/coupons/claim', { templateId })
}

/** 我的券包（status: UNUSED / USED / EXPIRED，为空返回全部） */
export function myCoupons(status) {
  return request.get('/coupons/my', { params: status ? { status } : {} })
}
