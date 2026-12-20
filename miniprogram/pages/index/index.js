const { get } = require('../../utils/request')
const { money, img, freshnessText } = require('../../utils/format')

Page({
  data: {
    keyword: '',
    categories: [],
    activeCategoryId: null,
    products: [],
    page: 1,
    size: 10,
    total: 0,
    loading: false,
    finished: false
  },

  onLoad() {
    wx.setNavigationBarTitle({ title: '鲜达生鲜' })
    this.loadCategories()
    this.loadProducts(true)
  },

  onShow() {
    this.refreshCartBadge()
  },

  onPullDownRefresh() {
    Promise.all([this.loadCategories(), this.loadProducts(true)]).finally(() => {
      wx.stopPullDownRefresh()
    })
  },

  onReachBottom() {
    if (this.data.finished || this.data.loading) return
    this.loadProducts(false)
  },

  async loadCategories() {
    try {
      // 分类为公开接口，失败不影响商品列表展示，这里静默降级
      const list = await get('/categories', {}, { auth: false, silent: true })
      this.setData({ categories: Array.isArray(list) ? list : [] })
    } catch (e) {
      this.setData({ categories: [] })
    }
  },

  async loadProducts(reset) {
    if (this.data.loading) return
    const page = reset ? 1 : this.data.page + 1
    this.setData({ loading: true })
    try {
      const params = { page, size: this.data.size }
      if (this.data.keyword) params.keyword = this.data.keyword
      if (this.data.activeCategoryId) params.categoryId = this.data.activeCategoryId

      const res = await get('/products', params, { auth: false })
      const list = (res && res.records) || []
      const mapped = list.map((p) => ({
        id: p.id,
        name: p.name,
        mainImage: img(p.mainImage),
        price: money(p.price),
        originalPrice: p.originalPrice ? money(p.originalPrice) : '',
        unit: p.unit || '',
        freshnessLevel: freshnessText(p.freshnessLevel),
        stock: p.stock,
        soldOut: Number(p.stock) <= 0
      }))
      this.setData({
        products: reset ? mapped : this.data.products.concat(mapped),
        page,
        total: (res && res.total) || 0,
        finished: list.length < this.data.size
      })
    } catch (e) {
      // 已在 request 层提示过，这里只需要把加载态收回
    } finally {
      this.setData({ loading: false })
    }
  },

  async refreshCartBadge() {
    const token = wx.getStorageSync('fresh_token')
    if (!token) {
      this.setData({ cartCount: 0 })
      return
    }
    try {
      const list = await get('/cart', {}, { silent: true })
      const count = (list || []).reduce((sum, it) => sum + (Number(it.quantity) || 0), 0)
      this.setData({ cartCount: count })
    } catch (e) {
      this.setData({ cartCount: 0 })
    }
  },

  onSearchInput(e) {
    this.setData({ keyword: e.detail.value })
  },

  onSearch() {
    // 搜索是全局动作：先清掉分类筛选再查。
    // 否则「选了时令水果 → 搜鸡蛋」会得到 0 条，用户只会以为没货，而不会想到是分类在过滤。
    this.setData({ activeCategoryId: null })
    this.loadProducts(true)
  },

  onClearSearch() {
    this.setData({ keyword: '' })
    this.loadProducts(true)
  },

  onSelectCategory(e) {
    const id = e.currentTarget.dataset.id
    this.setData({ activeCategoryId: this.data.activeCategoryId === id ? null : id })
    this.loadProducts(true)
  },

  onTapProduct(e) {
    wx.navigateTo({ url: `/pages/detail/detail?id=${e.currentTarget.dataset.id}` })
  },

  onTapMine() {
    wx.navigateTo({ url: '/pages/login/login' })
  }
})
