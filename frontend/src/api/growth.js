import request from './request'

/** 补货提醒：按购买节奏算出的待补货商品（P1-4） */
export function repurchaseReminders() {
  return request.get('/repurchase/reminders')
}

/** 推送补货提醒站内信（幂等，模拟定时任务一次扫描） */
export function pushRepurchaseReminders() {
  return request.post('/repurchase/reminders/notify')
}

/** 购物车搭配购：常一起买 Top-N（P1-5） */
export function cartCrossSell(limit = 4) {
  return request.get('/cart/recommend', { params: { limit } })
}

/** 推荐归因漏斗（管理端，P1-6） */
export function adminRecommendFunnel(days = 30) {
  return request.get('/admin/stats/recommend-funnel', { params: { days } })
}
