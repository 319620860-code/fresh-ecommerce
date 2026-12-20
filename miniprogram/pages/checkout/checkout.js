const { get, post } = require('../../utils/request')
const { money, img } = require('../../utils/format')

Page({
  data: {
    mode: 'cart',      // cart=购物车结算 | buy=直接购买
    productId: null,
    quantity: 1,
    cartItemIds: [],
    address: null,
    items: [],
    totalAmount: '0.00',
    remark: '',
    submitting: false
  },

  onLoad(query) {
    wx.setNavigationBarTitle({ title: '确认订单' })
    if (query.productId) {
      this.setData({ mode: 'buy', productId: query.productId, quantity: Number(query.quantity) || 1 })
      this.loadBuyNowPreview()
    } else {
      const ids = (query.cartItemIds || '').split(',').filter(Boolean).map(Number)
      this.setData({ mode: 'cart', cartItemIds: ids })
      this.loadCartPreview(ids)
    }
    this.loadAddress()
  },

  onShow() {
    // 从地址页选完返回：优先用刚选中的地址，其次再按默认地址读一次
    const picked = getApp().globalData.pickedAddress
    if (picked) {
      getApp().globalData.pickedAddress = null
      this.setData({ address: picked })
      return
    }
    if (this.data._addressDirty) {
      this.setData({ _addressDirty: false })
      this.loadAddress()
    }
  },

  async loadBuyNowPreview() {
    try {
      const p = await get(`/products/${this.data.productId}`, {}, { auth: false })
      const price = money(p.price)
      const cents = Math.round(Number(price) * 100) * this.data.quantity
      this.setData({
        items: [{ id: p.id, name: p.name, image: img(p.mainImage), price, quantity: this.data.quantity }],
        totalAmount: (cents / 100).toFixed(2)
      })
    } catch (e) {
      // request 层已提示
    }
  },

  async loadCartPreview(ids) {
    try {
      const list = await get('/cart')
      const picked = (list || []).filter((it) => ids.indexOf(it.id) >= 0)
      let cents = 0
      const items = picked.map((it) => {
        const price = money(it.price)
        cents += Math.round(Number(price) * 100) * Number(it.quantity)
        return {
          id: it.id,
          name: it.name,
          image: img(it.mainImage),
          price,
          quantity: Number(it.quantity) || 1
        }
      })
      this.setData({ items, totalAmount: (cents / 100).toFixed(2) })
    } catch (e) {
      // request 层已提示
    }
  },

  async loadAddress() {
    try {
      const list = await get('/addresses', {}, { silent: true })
      const arr = Array.isArray(list) ? list : []
      const picked = arr.find((a) => Number(a.isDefault) === 1) || arr[0] || null
      this.setData({ address: picked })
    } catch (e) {
      this.setData({ address: null })
    }
  },

  onChooseAddress() {
    this.setData({ _addressDirty: true })
    wx.navigateTo({ url: '/pages/address/address?pick=1' })
  },

  onRemarkInput(e) {
    this.setData({ remark: e.detail.value })
  },

  async onSubmit() {
    if (this.data.submitting) return
    if (!this.data.address) {
      wx.showToast({ title: '请先选择收货地址', icon: 'none' })
      return
    }
    if (!this.data.items.length) {
      wx.showToast({ title: '没有可结算的商品', icon: 'none' })
      return
    }
    this.setData({ submitting: true })
    wx.showLoading({ title: '提交中…', mask: true })

    const payload = {
      addressId: this.data.address.id,
      remark: this.data.remark || undefined
    }
    if (this.data.mode === 'buy') {
      payload.productId = this.data.productId
      payload.quantity = this.data.quantity
    } else {
      payload.cartItemIds = this.data.cartItemIds
    }

    try {
      const res = await post('/orders', payload, { silent: true })
      wx.hideLoading()
      const groupNo = res && res.groupNo
      const orderNos = (res && res.orderNos) || (res && res.orders ? res.orders.map((o) => o.orderNo) : []) || []
      wx.showToast({ title: '下单成功', icon: 'success' })
      setTimeout(() => {
        // 跨店合单会返回 groupNo；单店返回 orderNo。统一回订单列表，由列表决定去支付
        if (groupNo) {
          wx.redirectTo({ url: `/pages/orders/orders?groupNo=${encodeURIComponent(groupNo)}` })
        } else if (orderNos.length === 1) {
          wx.redirectTo({ url: `/pages/orders/orders?orderNo=${orderNos[0]}` })
        } else {
          wx.redirectTo({ url: '/pages/orders/orders' })
        }
      }, 700)
    } catch (err) {
      wx.hideLoading()
      // 下单失败必须把后端的业务原因原样告诉用户（库存不足 / 不在配送范围 / 超频控 等），
      // 这类信息是用户唯一能自我纠正的线索，不能吞掉换成「提交失败」。
      wx.showModal({
        title: '下单未成功',
        content: (err && err.message) || '请稍后重试',
        showCancel: false
      })
    } finally {
      this.setData({ submitting: false })
    }
  }
})
