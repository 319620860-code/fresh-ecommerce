import request from './request'

/** 申请开票（P3-3）：{ orderNo, type, title, taxNo, content } */
export function invoiceApply(data) {
  return request.post('/invoices', data)
}

/** 我的发票列表 */
export function invoiceMine() {
  return request.get('/invoices/my')
}

/** 查某订单的有效发票（无则 data 为 null） */
export function invoiceOfOrder(orderNo) {
  return request.get(`/invoices/order/${orderNo}`)
}
