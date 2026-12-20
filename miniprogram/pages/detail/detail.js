const { get, post } = require('../../utils/request')
const { money, img, freshnessText } = require('../../utils/format')

Page({
  data: {
    id: null,
    product: null,
    quantity: 1,
    loading: true,
    adding: false
  },

  onLoad(query) {
    const id = query.id
    this.setData({ id })
    wx.setNavigationBarTitle({ title: '商品详情' })
    this.load(id)
  },

  async load(id) {
    this.setData({ loading: true })
    try {
      const p = await get(`/products/${id}`, {}, { auth: false })
      if (!p) {
        wx.showToast({ title: '商品不存在', icon: 'none' })
        return
      }
      this.setData({
        product: {
          id: p.id,
          name: p.name,
          image: img(p.mainImage || (p.images && p.images.length ? p.images[0] : '')),
          images: (p.images || []).map(img),
          price: money(p.price),
          originalPrice: p.originalPrice ? money(p.originalPrice) : '',
          unit: p.unit || '',
          stock: Number(p.stock) || 0,
          freshnessLevel: freshnessText(p.freshnessLevel),
          coldChainRequired: p.coldChainRequired,
          description: p.description || '',
          origin: p.originPlace || p.origin || '',
          shelfLife: p.expiryDate ? `保质至 ${p.expiryDate}` : (p.shelfLife || '')
        }
      })
      wx.setNavigationBarTitle({ title: p.name || '商品详情' })
    } catch (e) {
      // request 层已提示
    } finally {
      this.setData({ loading: false })
    }
  },

  onMinus() {
    if (this.data.quantity <= 1) return
    this.setData({ quantity: this.data.quantity - 1 })
  },

  onPlus() {
    const stock = (this.data.product && this.data.product.stock) || 0
    if (this.data.quantity >= stock) {
      wx.showToast({ title: '库存不足', icon: 'none' })
      return
    }
    this.setData({ quantity: this.data.quantity + 1 })
  },

  async onAddCart() {
    if (!getApp().requireLogin('/pages/cart/cart')) return
    if (this.data.adding) return
    this.setData({ adding: true })
    try {
      await post('/cart', { productId: this.data.id, quantity: this.data.quantity })
      wx.showToast({ title: '已加入购物车', icon: 'success' })
    } catch (e) {
      // request 层已提示
    } finally {
      this.setData({ adding: false })
    }
  },

  onBuyNow() {
    if (!getApp().requireLogin('/pages/cart/cart')) return
    wx.navigateTo({
      url: `/pages/checkout/checkout?productId=${this.data.id}&quantity=${this.data.quantity}`
    })
  }
})
