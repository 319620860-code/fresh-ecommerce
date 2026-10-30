import request from './request'

/** 高德地图配置（公开）：enabled=false 时前端使用内置矢量轨迹图 */
export function amapConfig() {
  return request.get('/config/amap', { silent: true })
}
