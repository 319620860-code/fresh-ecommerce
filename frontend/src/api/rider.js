import request from './request'

/** 骑手端：我的资料（状态、并单容量、在途单量、服务半径、坐标） */
export function riderProfile() {
  return request.get('/rider/profile')
}

/** 骑手端：上线 / 下线（status = IDLE | OFFLINE） */
export function riderSetStatus(status) {
  return request.post('/rider/status', { status })
}

/** 骑手端：我的配送任务（todo 待取货 / doing 配送中 / done 待用户确认） */
export function riderOrders() {
  return request.get('/rider/orders')
}

/** 骑手端：接单（只留痕，不推进状态） */
export function riderAccept(orderNo) {
  return request.post(`/rider/orders/${encodeURIComponent(orderNo)}/accept`)
}

/** 骑手端：取货（等价于商家发货） */
export function riderPickup(orderNo) {
  return request.post(`/rider/orders/${encodeURIComponent(orderNo)}/pickup`)
}

/** 骑手端：送达（推进到已送达，等待用户确认收货） */
export function riderDeliver(orderNo) {
  return request.post(`/rider/orders/${encodeURIComponent(orderNo)}/deliver`)
}

/** 骑手端：上报当前位置（参与下一次派单的就近与服务半径判定） */
export function riderLocation(latitude, longitude) {
  return request.post('/rider/location', { latitude, longitude })
}
