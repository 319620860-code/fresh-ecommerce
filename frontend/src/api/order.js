import request from './request'

/** 创建订单（购物车结算或直接购买）；config 可传 { silent: true } 由页面自行呈现错误 */
export function orderCreate(data, config) {
  return request.post('/orders', data, config)
}

/** 我的订单分页 */
export function orderList(params) {
  return request.get('/orders', { params })
}

/**
 * 订单详情。
 * silent：订单不存在 / 不属于当前账号是归属校验的预期结果（换号后回到上一账号的详情链接、
 * 或订单被删除都会命中），由详情页自行安静退回「我的订单」，不再弹「订单不存在」这类
 * 内部校验文案的红色错误弹窗。
 */
export function orderDetail(orderNo) {
  return request.get(`/orders/${orderNo}`, { silent: true })
}

/** 组账单详情（跨店合单：一笔账单 + 多张店铺订单，仅账单本人） */
export function orderGroupDetail(groupNo) {
  // silent：老后端没有该路由时，详情页降级为单订单展示，不弹错误
  return request.get(`/orders/group/${encodeURIComponent(groupNo)}`, { silent: true })
}

/** 保鲜与食用建议（订单本人，只读）：按保质期/温层排先吃顺序 */
export function orderStorageAdvice(orderNo) {
  return request.get(`/orders/${orderNo}/storage-advice`)
}

/** 保鲜提醒（订单本人，幂等）：先吃建议 + 菜谱推荐推送为站内信 */
export function orderStorageReminder(orderNo) {
  return request.post(`/orders/${orderNo}/storage-reminder`)
}

/** 退款进度时间线（订单本人） */
export function orderRefundProgress(orderNo) {
  return request.get(`/orders/${orderNo}/refund/progress`)
}

/** 配送地图数据（门店坐标+半径、收货地址、骑手；坐标缺失项为 null） */
export function orderDispatchMap(orderNo) {
  return request.get(`/orders/${orderNo}/dispatch-map`)
}

/** 取消订单 */
export function orderCancel(orderNo, reason) {
  return request.post(`/orders/${orderNo}/cancel`, null, { params: { reason } })
}

/** 取消整单（跨店合单待支付）：组内全部子单一次性取消并回补，组置 CLOSED */
export function orderGroupCancel(groupNo, reason) {
  return request.post(`/orders/group/${encodeURIComponent(groupNo)}/cancel`, null, { params: { reason } })
}

/** 确认收货 */
export function orderReceive(orderNo) {
  return request.post(`/orders/${orderNo}/receive`)
}

/** 申请退款（仅 PAID/SHIPPED/DELIVERED；被驳回后可再次申请） */
export function orderRefundApply(orderNo, reason, lines) {
  // P3-1：lines 非空 = 按行部分退款；为空 = 整单全额
  const body = { reason }
  if (Array.isArray(lines) && lines.length) {
    body.lines = lines
  }
  return request.post(`/orders/${orderNo}/refund/apply`, body)
}

/** 物流轨迹 */
export function orderTraces(orderNo) {
  return request.get(`/orders/${orderNo}/traces`)
}

/** 冷链全程温度（订单维度：发货后按订单/运单绑定的探针记录） */
export function orderColdChain(orderNo) {
  // silent：后端未升级到含该路由的版本时，页面降级为「暂无在途温度记录」空态而非报错弹窗
  return request.get(`/orders/${orderNo}/cold-chain`, { silent: true })
}

/** 公开配置：满额免运费门槛（驱动购物车/结算页凑单提示） */
export function configFreight() {
  return request.get('/config/freight')
}

/**
 * 配送资格预检（结算页）：返回 mode(HALF_HOUR/STANDARD)、reasonCode、distanceKm、orderable 等。
 * silent：接口不可用（旧后端/网络异常）时由页面按标准配送降级，不弹通用报错。
 */
export function orderEligibility(params) {
  return request.get('/orders/eligibility', { params, silent: true })
}
