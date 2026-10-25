import request from './request'

/** 平台运营总览 */
export function adminOverview() {
  return request.get('/admin/overview')
}

/** 用户分页 */
export function adminUsers(params) {
  return request.get('/admin/users', { params })
}

/** 启用/禁用用户 */
export function setUserStatus(userId, status) {
  return request.put(`/admin/users/${userId}/status`, null, { params: { status } })
}

/** 商家分页（审核） */
export function adminMerchants(params) {
  return request.get('/admin/merchants', { params })
}

/** 商家审核：action=approve|reject */
export function auditMerchant(id, action, remark) {
  return request.put(`/admin/merchants/${id}/audit`, null, { params: { action, remark } })
}

/** 平台运营数据分析（多表关联查询：销量排行/分类占比/商家排行/用户排行/趋势/评价统计） */
export function adminAnalytics() {
  return request.get('/admin/stats/analytics')
}

// ==================== 提现审核与发票（P3-2 / P3-3） ====================

export function adminWithdrawals(status) {
  return request.get('/admin/withdrawals', { params: { status } })
}

export function auditWithdrawal(id, approve, remark) {
  return request.post(`/admin/withdrawals/${id}/audit`, { approve, remark })
}

export function adminInvoices(status) {
  return request.get('/admin/invoices', { params: { status } })
}

export function issueInvoice(id) {
  return request.post(`/admin/invoices/${id}/issue`)
}

export function cancelInvoice(id, reason) {
  return request.post(`/admin/invoices/${id}/cancel`, { reason })
}

/** 优惠券模板列表（平台级会员定向发券） */
export function adminCouponList() {
  return request.get('/admin/coupons')
}

/** 新建优惠券模板（memberLevelId: 0 全员 / 2 银卡及以上 / 3 金卡及以上） */
export function adminCouponCreate(data) {
  return request.post('/admin/coupons', data)
}

/** 复购率对比（会员 vs 普通用户，近 windowDays 天人均月均复购） */
export function adminRepurchaseCompare(windowDays = 90) {
  return request.get('/admin/stats/repurchase-compare', { params: { windowDays } })
}
