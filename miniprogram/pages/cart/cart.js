const { get, put, del } = require('../../utils/request')
const { money, img } = require('../../utils/format')

Page({
  data: {
    items: [],
    selected: {},
    totalQty: 0,
    totalAmount: '0.00',
    loading: true,
    allSelected: false
  },

  onShow() {
    wx.setNavigationBarTitle({ title: '购物车' })
    this.load()
  },

  async load() {
    if (!getApp().globalData.token) {
      this.setData({ items: [], loading: false, selected: {} })
      return
    }
    this.setData({ loading: true })
    try {
      const list = await get('/cart')
      // 默认全选「有效且未售罄」的条目；失效条目仍展示但不可勾选
      const items = (list || []).map((it) => ({
        id: it.id,
        productId: it.productId,
        name: it.name,
        image: img(it.mainImage),
        price: money(it.price),
        quantity: Number(it.quantity) || 1,
        stock: Number(it.stock) || 0,
        unit: it.unit || '',
        merchantName: it.merchantName || '',
        invalid: !!it.invalid,
        invalidReason: it.invalidReason || '',
        soldOut: Number(it.stock) <= 0
      }))
      const selected = {}
      items.forEach((it) => {
        if (!it.invalid && !it.soldOut) selected[it.id] = true
      })
      this.setData({ items, selected, loading: false })
      this.recalc()
    } catch (e) {
      this.setData({ loading: false })
    }
  },

  recalc() {
    const { items, selected } = this.data
    let totalQty = 0
    let cents = 0
    items.forEach((it) => {
      if (selected[it.id]) {
        totalQty += it.quantity
        cents += Math.round(Number(it.price) * 100) * it.quantity
      }
    })
    const selectable = items.filter((it) => !it.invalid && !it.soldOut)
    this.setData({
      totalQty,
      totalAmount: (cents / 100).toFixed(2),
      allSelected: selectable.length > 0 && selectable.every((it) => selected[it.id])
    })
  },

  onToggle(e) {
    const id = e.currentTarget.dataset.id
    const item = this.data.items.find((it) => it.id === id)
    if (!item || item.invalid || item.soldOut) return
    const selected = Object.assign({}, this.data.selected)
    selected[id] = !selected[id]
    this.setData({ selected })
    this.recalc()
  },

  onToggleAll() {
    const selected = {}
    if (!this.data.allSelected) {
      this.data.items.forEach((it) => {
        if (!it.invalid && !it.soldOut) selected[it.id] = true
      })
    }
    this.setData({ selected })
    this.recalc()
  },

  async onStep(e) {
    const { id, delta } = e.currentTarget.dataset
    const item = this.data.items.find((it) => it.id === id)
    if (!item) return
    const next = item.quantity + Number(delta)
    if (next < 1) {
      this.onRemove({ currentTarget: { dataset: { id } } })
      return
    }
    if (next > item.stock) {
      wx.showToast({ title: '库存不足', icon: 'none' })
      return
    }
    // 先落本地保证交互跟手，再同步服务端；失败则回滚并提示
    const items = this.data.items.map((it) => (it.id === id ? Object.assign({}, it, { quantity: next }) : it))
    this.setData({ items })
    this.recalc()
    try {
      await put(`/cart/${id}`, { quantity: next }, { silent: true })
    } catch (err) {
      const rolled = this.data.items.map((it) => (it.id === id ? Object.assign({}, it, { quantity: item.quantity }) : it))
      this.setData({ items: rolled })
      this.recalc()
      wx.showToast({ title: (err && err.message) || '修改失败', icon: 'none' })
    }
  },

  onRemove(e) {
    const id = e.currentTarget.dataset.id
    wx.showModal({
      title: '移出购物车',
      content: '确定要删除这件商品吗？',
      success: async (res) => {
        if (!res.confirm) return
        try {
          await del(`/cart/${id}`)
          const items = this.data.items.filter((it) => it.id !== id)
          const selected = Object.assign({}, this.data.selected)
          delete selected[id]
          this.setData({ items, selected })
          this.recalc()
        } catch (err) {
          // request 层已提示
        }
      }
    })
  },

  onCheckout() {
    const ids = this.data.items.filter((it) => this.data.selected[it.id]).map((it) => it.id)
    if (!ids.length) {
      wx.showToast({ title: '请先选择商品', icon: 'none' })
      return
    }
    wx.navigateTo({ url: `/pages/checkout/checkout?cartItemIds=${ids.join(',')}` })
  },

  onGoShopping() {
    wx.switchTab({ url: '/pages/index/index' })
  },

  onTapLogin() {
    wx.navigateTo({ url: '/pages/login/login?redirect=/pages/cart/cart' })
  }
})
