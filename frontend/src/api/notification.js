import request from './request'

/** 我的通知列表 @param {Object} params { unreadOnly, type, limit } */
export function notificationList(params = {}) {
  return request.get('/notifications', { params })
}

/** 未读数（铃铛红点，轻量轮询） */
export function notificationUnreadCount() {
  return request.get('/notifications/unread-count')
}

/** 单条已读 */
export function notificationRead(id) {
  return request.put(`/notifications/${id}/read`)
}

/** 全部已读 @returns 受影响条数 */
export function notificationReadAll() {
  return request.put('/notifications/read-all')
}
