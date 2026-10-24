import request from './request'

/** 销量预测（未来 days 天，基于历史销量 + 多模型择优） */
export function salesForecast(params) {
  return request.get('/merchant/sales-forecast', { params })
}
