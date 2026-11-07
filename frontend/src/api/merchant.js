import request from './request'

/** 店铺审核状态（唯一不校验审核结果的商家接口，供入驻指引使用） */
export function merchantShopStatus() {
  return request.get('/merchant/shop/status')
}

/** 经营概览 */
export function merchantOverview() {
  return request.get('/merchant/overview')
}

/** 履约 SLA（近 30 天按时率 / 迟到 / 在途超时 / 冷链按时率） */
export function merchantFulfillmentSla() {
  return request.get('/merchant/fulfillment/sla')
}

/** 单均履约成本核算（配送/冷链/包装 + SLA 赔付，含近 7 天趋势） */
export function merchantFulfillmentCost() {
  return request.get('/merchant/fulfillment/cost-summary')
}

/** 商品图视觉一致性巡检（尺寸/比例/体积/可读性） */
export function merchantImageAudit() {
  return request.get('/merchant/images/audit')
}

/** 本店待处理 SLA 超时告警数 */
export function merchantSlaPendingCount() {
  return request.get('/merchant/sla-alerts/pending-count')
}

/** 本店 SLA 超时告警列表（status: PENDING / HANDLED） */
export function merchantSlaAlerts(status) {
  return request.get('/merchant/sla-alerts', { params: status ? { status } : {} })
}

/** 处理本店 SLA 超时告警（后端按归属校验，越权 id 按不存在拒绝） */
export function merchantHandleSlaAlert(id) {
  return request.put(`/merchant/sla-alerts/${id}/handle`)
}

/** 站内信通知列表（unreadOnly=true 仅未读） */
export function merchantNotifications(unreadOnly) {
  return request.get('/merchant/notifications', { params: unreadOnly ? { unreadOnly: true } : {} })
}

/** 标记通知已读 */
export function merchantReadNotification(id) {
  return request.put(`/merchant/notifications/${id}/read`)
}

/** 销售趋势（最近 days 天） */
export function merchantSalesTrend(days = 7) {
  return request.get('/merchant/sales-trend', { params: { days } })
}

/** 站外投放渠道读数（最近 days 天）：按渠道码分组的成交单数与实付金额 */
export function merchantTrafficSources(days = 30) {
  return request.get('/merchant/traffic-sources', { params: { days } })
}

/** 本店商品分页 */
export function merchantProducts(params) {
  return request.get('/merchant/products', { params })
}

/** 新建商品 */
export function createProduct(data) {
  return request.post('/merchant/products', data)
}

/** 编辑商品 */
export function updateProduct(id, data) {
  return request.put(`/merchant/products/${id}`, data)
}

/** 上架/下架 */
export function setProductStatus(id, status) {
  return request.put(`/merchant/products/${id}/status`, null, { params: { status } })
}

/** 删除商品 */
export function deleteProduct(id) {
  return request.delete(`/merchant/products/${id}`)
}

/** 商品规格列表（P2-C2 轻量规格，含停用） */
export function productSpecs(productId) {
  return request.get(`/merchant/products/${productId}/specs`)
}

/** 新建商品规格 */
export function createProductSpec(productId, data) {
  return request.post(`/merchant/products/${productId}/specs`, data)
}

/** 编辑商品规格 */
export function updateProductSpec(specId, data) {
  return request.put(`/merchant/specs/${specId}`, data)
}

/** 删除商品规格 */
export function deleteProductSpec(specId) {
  return request.delete(`/merchant/specs/${specId}`)
}

/** 库存流水分页（进销存账；productId/bizType 可选） */
export function stockLogList(params) {
  return request.get('/merchant/stock-logs', { params })
}

/** 登记损耗出库 / 过期报废 */
export function stockLossRegister(data) {
  return request.post('/merchant/stock-logs/loss', data)
}

/** 损耗结构表：按报损原因聚合数量/货值/占比，并给出占比最高者的改进动作 */
export function stockLossStructure(days = 30) {
  return request.get('/merchant/loss/structure', { params: { days } })
}

/** 库存健康度（损耗率 vs 缺货风险） */
export function stockHealth() {
  return request.get('/merchant/stock-logs/health')
}

/** 本店订单分页 */
export function merchantOrders(params) {
  return request.get('/merchant/orders', { params })
}

/**
 * 本店订单 CSV 导出：服务端稳定翻页 + 流式写出，最多 10 万行（超出在文件末尾标注截断）。
 * raw=true 保留响应头 X-Export-Rows / X-Export-Truncated 供页面提示。
 */
export function merchantOrdersExport(status) {
  return request.get('/merchant/orders/export', {
    params: { status },
    responseType: 'blob',
    raw: true,
    timeout: 120000
  })
}

/** 本店订单详情 */
export function merchantOrderDetail(orderNo) {
  return request.get(`/merchant/orders/${orderNo}`)
}

/** 审核退款申请（approve=true 同意并原子退款；false 驳回） */
export function merchantRefundAudit(orderNo, approve, remark) {
  return request.post(`/merchant/orders/${orderNo}/refund/audit`, { approve, remark })
}

/**
 * 商家主动取消订单（缺货/无法履约关单）
 * - 待支付：直接取消并释放库存；
 * - 已支付未发货：取消即原路退款；
 * - 已发货：后端会拒绝，需走退款审核。
 */
export function merchantCancelOrder(orderNo, reason) {
  return request.post(`/merchant/orders/${orderNo}/cancel`, { reason })
}

/** 重新派单：自有渠道订单下单时未挂上骑手，商家手动重试调度引擎（成功返回更新后的订单） */
export function merchantRedispatch(orderNo) {
  return request.post(`/merchant/orders/${orderNo}/redispatch`)
}

/** 转平台运力：超服务半径等结构性不可派单，改由平台骑手配送（成功返回更新后的订单） */
export function merchantFallbackToPlatform(orderNo) {
  return request.post(`/merchant/orders/${orderNo}/fallback-platform`)
}

/** 拣货称重录入实重（D2 规格透明：克），用于缺重公示与售后自动补差比对 */
export function merchantRecordWeight(orderItemId, actualWeight) {
  return request.post(`/merchant/order-items/${orderItemId}/weight`, { actualWeight })
}

/** 商家处理售后工单（D1：action=APPROVE 同意退款 / REJECT 拒绝） */
export function merchantHandleAftersale(ticketNo, action, remark) {
  return request.post(`/merchant/aftersale/${ticketNo}/handle`, { action, remark })
}

/** 发货（商家/管理员：已支付订单 → 已发货） */
export function merchantShip(orderNo) {
  return request.post(`/orders/${orderNo}/ship`)
}

/** 模拟配送推进一步（商家/管理员，演示用） */
export function merchantSimulate(orderNo) {
  return request.post(`/orders/${orderNo}/simulate-delivery`)
}

/** 开始拣货（写入「拣货中」轨迹） */
export function merchantStartPicking(orderNo) {
  return request.post(`/orders/${orderNo}/picking`)
}

/** 拣货完成（写入「已打包」轨迹） */export function merchantPickingDone(orderNo) {
  return request.post(`/orders/${orderNo}/picking-done`)
}

/** 店铺资料（名称/简介/联系方式/门店地址与坐标/配送半径） */
export function merchantShopProfile() {
  return request.get('/merchant/shop')
}

/** 更新店铺资料：没填坐标时后端按地址解析 */
export function merchantShopProfileUpdate(data) {
  return request.put('/merchant/shop', data)
}

/** 查询半小时达设置 */
export function deliverySettings() {
  return request.get('/merchant/delivery-settings')
}

/** 更新半小时达设置 */
export function updateDeliverySettings(data) {
  return request.put('/merchant/delivery-settings', data)
}

/** 本店骑手运力（空闲/占用 + 每人在途单数） */
export function riderCapacity() {
  return request.get('/merchant/riders/capacity')
}

/** 本店评价分页（params: rating, hasReply, page, size） */
export function merchantReviews(params) {
  return request.get('/merchant/reviews', { params })
}

/** 回复评价 */
export function replyReview(id, content) {
  return request.post(`/merchant/reviews/${id}/reply`, { content })
}

/** 采购入库：分页 */
export function purchaseList(params) {
  return request.get('/merchant/purchases', { params })
}

/** 采购入库：新建采购单（待入库） */
export function purchaseCreate(data) {
  return request.post('/merchant/purchases', data)
}

/** 采购入库：入库（库存 += 数量，联动解除预警） */
export function purchaseReceive(id) {
  return request.post(`/merchant/purchases/${id}/receive`)
}

/** 采购入库：作废（仅待入库） */
export function purchaseCancel(id) {
  return request.post(`/merchant/purchases/${id}/cancel`)
}

/** 采购入库：修改待入库单的供应商 / 采购单价（supplierId 传 null 表示清空为待选） */
export function purchaseUpdate(id, data) {
  return request.put(`/merchant/purchases/${id}`, data)
}

/** 采购入库：退货（已入库单按量退货，库存 -= 数量） */
export function purchaseReturn(id, data) {
  return request.post(`/merchant/purchases/${id}/return`, data)
}

/** 采购统计：金额汇总 / 各状态单数 / 供应商排行 / 30 天趋势 */
export function purchaseStats() {
  return request.get('/merchant/purchases/stats')
}

/** 批次级视图：已入库批次按到期日升序（FIFO / 临期精度） */
export function purchaseBatches(params) {
  return request.get('/merchant/purchases/batches', { params })
}

/** 批量建单：一次提交多行明细（≤20 行），供应商/备注批内共享 */
export function purchaseBatchCreate(data) {
  return request.post('/merchant/purchases/batch', data)
}

/** 供应商服务端分页（keyword 模糊匹配名称/联系人） */
export function supplierPage(params) {
  return request.get('/merchant/suppliers/page', { params })
}

/** 供应商档案：列表 */
export function supplierList() {
  return request.get('/merchant/suppliers')
}

/** 供应商档案：新建 */
export function supplierCreate(data) {
  return request.post('/merchant/suppliers', data)
}

/** 供应商档案：编辑 */
export function supplierUpdate(id, data) {
  return request.put(`/merchant/suppliers/${id}`, data)
}

/** 供应商档案：删除 */
export function supplierDelete(id) {
  return request.delete(`/merchant/suppliers/${id}`)
}

// ==================== 资金：结算与提现（P3-2） ====================

/** 资金账户概览 */
export function merchantFunds() {
  return request.get('/merchant/funds')
}

/** 结算流水 */
export function merchantSettlements(limit = 50) {
  return request.get('/merchant/funds/settlements', { params: { limit } })
}

/** 我的提现记录 */
export function merchantWithdrawals() {
  return request.get('/merchant/funds/withdrawals')
}

/** 申请提现 */
export function merchantWithdraw(data) {
  return request.post('/merchant/funds/withdraw', data)
}

/** 设置提现收款支付宝账号（空串清除） */
export function setWithdrawAccount(account) {
  return request.put('/merchant/funds/withdraw-account', { account })
}


/* ================= 店铺宣传页 ================= */
/** 读取宣传页配置（进店链接 / 页尾二维码） */
export function merchantPromoSettings() {
  return request.get('/merchant/promo-settings', { silent: true })
}

/** 保存进店链接（http/https/weixin 链接，保存后宣传页页尾立即生效） */
export function merchantPromoSaveLink(link) {
  return request.put('/merchant/promo-settings', { link }, { silent: true })
}

/** 上传页尾二维码（PNG/JPG/WebP，≤2MB，建议白底方形码） */
export function merchantPromoUploadQr(file) {
  const form = new FormData()
  form.append('file', file)
  return request.post('/merchant/promo-settings/qr', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000,
    silent: true
  })
}

/** 清除页尾二维码（恢复"二维码待替换"占位） */
export function merchantPromoClearQr() {
  return request.delete('/merchant/promo-settings/qr', { silent: true })
}

/** 上传宣传页图片（slot：hero 主视觉 / cat-* 品类格，PNG/JPG/WebP ≤2MB，≥300×300） */
export function merchantPromoUploadImg(file, slot) {
  const form = new FormData()
  form.append('file', file)
  return request.post(`/merchant/promo-settings/img?slot=${slot}`, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 30000,
    silent: true
  })
}

/** 清除宣传页某个图片位（恢复默认图） */
export function merchantPromoClearImg(slot) {
  return request.delete(`/merchant/promo-settings/img?slot=${slot}`, { silent: true })
}

/** 设置商品履约模式（P0-1 零库存现采现发）：mode = HOLD | DROPSHIP */
export function merchantSetFulfillmentMode(id, mode) {
  return request.put(`/merchant/products/${id}/fulfillment-mode?mode=${mode}`)
}

/** 产地直发订单列表（P0-1 直发履约看板） */
export function merchantDropshipOrders() {
  return request.get('/merchant/fulfillment/dropship-orders')
}

/** 损耗顾问简报：临期风险聚合（在险货值 / 预计回收 / 优先动作） */
export function merchantLossBrief() {
  return request.get('/merchant/loss-advisor/brief', { silent: true })
}
