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
export function setMerchantColdChain(id, certified) {
  return request.put(`/admin/merchants/${id}/cold-chain`, null, { params: { certified } })
}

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

/** 提现打款模式：transferOnline=true 才走支付宝实时转账，否则线下打款登记流水号 */
export function adminWithdrawMode() {
  return request.get('/admin/withdraw-mode')
}

export function auditWithdrawal(id, approve, remark, extra) {
  return request.post(`/admin/withdrawals/${id}/audit`, {
    approve,
    remark,
    bankSerialNo: (extra && extra.bankSerialNo) || undefined,
    receiptUrl: (extra && extra.receiptUrl) || undefined
  })
}

/** 主动查询线上转账结果：受理中 → 即时查单确认，返回最新提现单 */
export function queryWithdrawalTransfer(id) {
  return request.get(`/admin/withdrawals/${id}/transfer-status`)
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

/** 配送区域列表（后台） */
export function adminZoneList() {
  return request.get('/admin/delivery-zones')
}

/** 新增配送区域 */
export function adminZoneCreate(data) {
  return request.post('/admin/delivery-zones', data)
}

/** 编辑配送区域 */
export function adminZoneUpdate(id, data) {
  return request.put(`/admin/delivery-zones/${id}`, data)
}

/** 删除配送区域 */
export function adminZoneRemove(id) {
  return request.delete(`/admin/delivery-zones/${id}`)
}

/** 覆盖检查：城市 + 区县 → 是否可下单/是否支持冷链 */
export function adminZoneCheck(city, district) {
  return request.get('/admin/delivery-zones/check', { params: { city, district } })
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

/** 平台介入工单列表（status=ACTIVE 取处理中） */
export function adminPlatformTickets(params) {
  return request.get('/admin/platform-tickets', { params })
}

/** 平台处理介入工单：action=REFUND|URGE|REJECT */
export function adminPlatformHandle(ticketNo, data) {
  return request.post(`/admin/platform-tickets/${ticketNo}/handle`, data)
}

/** 全平台 SLA 履约告警 */
export function adminSlaAlerts(params) {
  return request.get('/admin/sla-alerts', { params })
}

/** 全平台商品图质量巡检 */
export function adminImageAudit() {
  return request.get('/admin/images/audit')
}

/** 向不合规商品所属商家下发整改提醒；不传 productIds = 全部 */
export function adminImageAuditNotify(productIds) {
  return request.post('/admin/images/audit/notify', productIds ? { productIds } : {})
}

/**
 * 处理 SLA 告警（闭环，对齐平台介入工单）：
 * action: URGE-责令商家限时处理（→已责令）| COMPENSATE-平台主动赔付（幂等）| CLOSE-关闭告警
 * 返回处理结果摘要（如赔付了什么）
 */
export function adminHandleSlaAlert(id, data) {
  return request.put(`/admin/sla-alerts/${id}/handle`, data)
}

/** 转化率漏斗（P1-3 访问→加购→下单，含样本量披露） */
export function adminConversionFunnel(windowDays = 30) {
  return request.get('/admin/stats/conversion-funnel', { params: { windowDays } })
}

/** 手动触发复购提醒扫描（P0-2），返回触达用户数 */
export function adminRunRepurchaseReminder() {
  return request.post('/admin/tasks/repurchase-reminder')
}

/** 品类履约时效承诺配置（P1-2 分层） */
export function adminPromisedConfig() {
  return request.get('/admin/fulfillment/promised-config')
}

/** 手动触发到期批次报废扫描（定时任务每 5 分钟自动执行），返回本轮报废批次数 */
export function adminScanExpiryWriteOff() {
  return request.post('/admin/expiry-writeoff/scan')
}

/** 手动触发一轮冷链探针采样（定时任务每 5 分钟自动执行），返回本轮写入采样条数 */
export function adminSampleColdChain() {
  return request.post('/admin/cold-chain/sample')
}

/** 手动触发 SLA 超时扫描（定时任务每 5 分钟自动执行），返回本轮新增告警数 */
export function adminRunSlaScan() {
  return request.post('/admin/sla/scan')
}

/** 手动触发一轮库存巡检（低库存 / 临期 / 紧急临期三档；定时任务每 5 分钟自动执行） */
export function adminRunStockScan() {
  return request.post('/admin/stock-scan/run')
}

/** 手动触发待支付超时扫描（定时任务每 60 秒自动执行），返回本轮取消订单数 */
export function adminScanOrderTimeout() {
  return request.post('/admin/order-timeout/scan')
}

/**
 * 手动触发一轮支付宝待支付单对账（真实通道逐笔查网关，已支付即入账）。
 * 线上收不到异步通知时，这是「付款后没回跳」的兜底通道。返回 {enabled, checked, settled}
 */
export function adminScanPaymentReconcile() {
  return request.post('/admin/payment-reconcile/scan')
}
