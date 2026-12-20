const { get, post } = require('../../utils/request')
const { money, datetime, statusText, payable } = require('../../utils/format')

Page({
  data: {
    list: [],
    page: 1,
    size: 10,
    loading: false,
    finished: false,
    logged: false,
    highlight: ''
  },

  onLoad(query) {
    wx.setNavigationBarTitle({ title: '我的订单' })
    this.setData({ highlight: query.orderNo || '' })
  },

  onShow() {
    const logged = !!getApp().globalData.token
    this.setData({ logged })
    if (logged) this.load(true)
    else this.setData({ list: [], finished: true })
  },

  onReachBottom() {
    if (!this.data.logged || this.data.finished || this.data.loading) return
    this.load(false)
  },

  async load(reset) {
    if (this.data.loading) return
    const page = reset ? 1 : this.data.page + 1
    this.setData({ loading: true })
    try {
      const res = await get('/orders', { page, size: this.data.size })
      const records = (res && res.records) || []
      const mapped = records.map((o) => ({
        orderNo: o.orderNo,
        merchantName: o.merchantName || '',
        status: o.status,
        statusText: statusText(o.status, o.statusText),
        payable: payable(o.status),
        amount: money(o.payAmount != null ? o.payAmount : o.totalAmount),
        createdAt: datetime(o.createdAt || o.createTime),
        itemSummary: this.summaryOf(o),
        orderTypeText: o.orderTypeText || ''
      }))
      this.setData({
        list: reset ? mapped : this.data.list.concat(mapped),
        page,
        finished: records.length < this.data.size
      })
    } catch (e) {
      // request 层已提示
    } finally {
      this.setData({ loading: false })
    }
  },

  /** 后端订单列表可能带 items 也可能只带条目摘要，这里做兼容拼接 */
  summaryOf(order) {
    const items = order.items || order.orderItems || []
    if (!items.length) return order.itemSummary || ''
    const names = items.map((it) => it.productName || it.name).filter(Boolean)
    if (!names.length) return ''
    return names.length > 2 ? `${names.slice(0, 2).join('、')} 等 ${names.length} 件` : names.join('、')
  },

  onTapOrder(e) {
    const orderNo = e.currentTarget.dataset.no
    wx.setClipboardData({
      data: orderNo,
      success: () => wx.showToast({ title: '订单号已复制', icon: 'none' })
    })
  },

  async onPay(e) {
    const orderNo = e.currentTarget.dataset.no
    wx.showModal({
      title: '去支付',
      content: '小程序内暂未接入微信支付（需商户号与营业执照）。可复制订单号到网页端完成支付，或联系商家改用其他方式。',
      confirmText: '复制订单号',
      success: (res) => {
        if (res.confirm) {
          wx.setClipboardData({ data: orderNo })
        }
      }
    })
  },

  async onCancel(e) {
    const orderNo = e.currentTarget.dataset.no
    wx.showModal({
      title: '取消订单',
      content: '取消后库存会释放，确定取消吗？',
      success: async (res) => {
        if (!res.confirm) return
        try {
          await post(`/orders/${orderNo}/cancel`, {})
          wx.showToast({ title: '已取消', icon: 'success' })
          this.load(true)
        } catch (err) {
          // request 层已提示
        }
      }
    })
  },

  onLoginTap() {
    wx.navigateTo({ url: '/pages/login/login?redirect=/pages/orders/orders' })
  },

  onGoShopping() {
    wx.switchTab({ url: '/pages/index/index' })
  }
})
