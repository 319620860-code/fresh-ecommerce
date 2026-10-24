import request from './request'

/** 智能活动推荐（系统基于库存/销量/临期/预测自动生成） */
export function activityRecommendations() {
  return request.get('/merchant/activity-recommendations')
}

/** 本店活动列表（秒杀 + 预售） */
export function merchantActivities() {
  return request.get('/merchant/activities')
}

/** 新建 / 采纳推荐 */
export function createActivity(data) {
  return request.post('/merchant/activities', data)
}

/** 编辑活动（改价 / 库存 / 排期） */
export function updateActivity(id, data) {
  return request.put(`/merchant/activities/${id}`, data)
}

/** 停用活动 */
export function deleteActivity(id, type) {
  return request.delete(`/merchant/activities/${id}`, { params: { type } })
}
