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

/** 门店主数据质量校验（审核弹窗前预检；经纬度互换会在这里自动纠正） */
export function adminMerchantQuality(id) {
  return request.get(`/admin/merchants/${id}/quality`)
}

/** 手动触发门店主数据巡检 */
export function scanStoreDataQuality() {
  return request.post('/admin/store-data-quality/scan')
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

/** 配送区域列表（后台）：可按城市筛选；source=STRUCTURED/LEGACY 区分结构化与待迁移文本行 */
export function adminZoneList(params) {
  return request.get('/admin/delivery-zones', { params })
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

/** 批量导入配送区域（结构化区县） */
export function adminZoneBatchImport(data) {
  return request.post('/admin/delivery-zones/batch', data)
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

/** 全平台履约 SLA（近 30 天）：准时率、超时单量等；config 可传 { silent: true } */
export function adminFulfillmentSla(config = {}) {
  return request.get('/admin/fulfillment/sla', config)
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

// ==================== 竞品快照（P0-4） ====================

/** 竞品采集批次列表（含 diff / status / 空成功计数）；competitor 可选 */
export function adminCompetitorBatches(competitor) {
  return request.get('/admin/competitor/batches', { params: competitor ? { competitor } : {} })
}

/** 批次详情：批次头 + 城市×业态对账行 */
export function adminCompetitorBatchDetail(id) {
  return request.get(`/admin/competitor/batches/${id}`)
}

/** 幂等导入 2026-11-07 首批实测数据（已存在则原样返回） */
export function adminCompetitorSeed() {
  return request.post('/admin/competitor/batches/seed')
}

/** 门店快照分页（默认最新批次） */
export function adminCompetitorStores(params) {
  return request.get('/admin/competitor/stores', { params })
}

/** SKU 样本分页（默认最新批次） */
export function adminCompetitorSkus(params) {
  return request.get('/admin/competitor/skus', { params })
}

// ==================== 风控事件（P1-D3） ====================

/** 风控事件分页（scene / subjectType / subjectId / ruleCode / decision / days） */
export function adminRiskEvents(params) {
  return request.get('/admin/risk-events', { params })
}

/** 风控统计（days / scene）：总量、决策分布与按场景/规则分组；config 可传 { silent: true } */
export function adminRiskEventStats(params, config = {}) {
  return request.get('/admin/risk-events/stats', { ...config, params })
}

/** 标记风控事件已复核（仅 REVIEW 事件，写复核结论与复核人） */
export function adminRiskEventReview(id, conclusion) {
  return request.post(`/admin/risk-events/${id}/review`, { conclusion })
}

/** 高权限明文查看（仅 ADMIN）：scene=RISK_EVENT|ORDER；每次调用写审计日志 */
export function adminUnmask(payload) {
  return request.post('/admin/privacy/unmask', payload)
}

/** 明文查看审计日志分页 */
export function adminPrivacyAuditLogs(params) {
  return request.get('/admin/privacy/audit-logs', { params })
}

// ==================== 价格变更记录（管理端入口） ====================

/** 管理端商品搜索（价格记录页选品，含下架商品） */
export function adminProductSearch(params) {
  return request.get('/admin/products', { params })
}

/** 平台商品分页（管理端商品管理）：keyword / merchantId / categoryId / status / sort */
export function adminProductPage(params) {
  return request.get('/admin/products/page', { params })
}

/** 平台上下架：status 1-上架 0-下架，返回 { id, status, inTransitOrders } */
export function setAdminProductStatus(id, status) {
  return request.put(`/admin/products/${id}/status`, { status })
}

// ==================== 管理端订单管理 ====================

/** 全平台订单分页：status / orderNo / merchantId / startTime / endTime / page / size（默认创建时间倒序） */
export function adminOrderPage(params) {
  return request.get('/admin/orders', { params })
}

/** 订单详情：默认脱敏，附商品行与售后记录 */
export function adminOrderDetail(orderNo) {
  return request.get(`/admin/orders/${orderNo}`)
}

/** 查看收货人明文：reason 至少 2 字，每次调用写 ops_audit_log */
export function adminRevealOrderReceiver(orderNo, reason) {
  return request.post(`/admin/orders/${orderNo}/reveal-receiver`, { reason })
}

// ==================== 管理端库存总览 ====================

/** 商品级库存聚合：keyword / merchantId / lowOnly / page / size */
export function adminInventoryPage(params) {
  return request.get('/admin/inventory', { params })
}

/** 库存详情：批次明细（全状态）+ 库存流水（倒序分页） */
export function adminInventoryDetail(productId, params) {
  return request.get(`/admin/inventory/${productId}`, { params })
}

/** 平台操作审计日志分页（可选 scene 过滤） */
export function adminOpsAuditLogs(params) {
  return request.get('/admin/ops-audit-logs', { params })
}

/** 管理端：任意商品的改价历史（含毛利告警码回算） */
export function adminPriceLogs(productId, limit = 50) {
  return request.get(`/admin/products/${productId}/price-logs`, { params: { limit } })
}

/** 价格护栏告警汇总（平台总览卡片与侧栏徽标共用）：{ total, byCode:[{code,count}] } */
export function adminPriceWarnings(config = {}) {
  return request.get('/admin/price-logs/warnings', config)
}

// ==================== 数据质量事件（P1-D2） ====================

/** 数据质量事件分页（domain / ruleCode / severity / status / keyword） */
export function adminDataQualityEvents(params) {
  return request.get('/admin/data-quality/events', { params })
}

/** 数据质量统计：总量、待处理量（含 BLOCK/WARN 待处理）与按领域分布；config 可传 { silent: true } */
export function adminDataQualityStats(config = {}) {
  return request.get('/admin/data-quality/stats', config)
}

/** 处理数据质量事件：action=HANDLE（已处理）| IGNORE（忽略/误报），remark 为处置说明 */
export function adminDataQualityHandle(id, action = 'HANDLE', remark = '') {
  return request.post(`/admin/data-quality/events/${id}/handle`, { action, remark })
}

/** 立即重跑数据质量采集（门店 / 价格 / 秒杀库存），返回各来源新增条数 */
export function adminDataQualityScan(config = {}) {
  return request.post('/admin/data-quality/scan', null, config)
}

// ==================== 秒杀对账日报（P2） ====================

/** 实时计算当前对账报告（不写事件）；config 可传 { silent: true } */
export function adminSeckillReconcilePreview(config = {}) {
  return request.get('/admin/seckill-reconcile/preview', config)
}

/** 历史对账日报（days: 1~90；activityId 可选） */
export function adminSeckillReconcileHistory(params) {
  return request.get('/admin/seckill-reconcile/history', { params })
}

/** 手工执行一次对账（与每日 02:10 任务同一实现，同日同活动幂等） */
export function adminSeckillReconcileRun() {
  return request.post('/admin/seckill-reconcile/run')
}
