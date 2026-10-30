import request from './request'

/** 地址地理编码（服务端调用高德 Web 服务，返回经纬度；Key 不下发前端） */
export function geoGeocode(address) {
  return request.get('/geo/geocode', { params: { address } })
}
