const { get, post, put } = require('../../utils/request')

Page({
  data: {
    pickMode: false,
    list: [],
    loading: true,
    showForm: false,
    form: {
      receiver: '',
      phone: '',
      region: [],
      detail: '',
      isDefault: true
    }
  },

  onLoad(query) {
    wx.setNavigationBarTitle({ title: '收货地址' })
    this.setData({ pickMode: query.pick === '1' })
    this.load()
  },

  async load() {
    this.setData({ loading: true })
    try {
      const list = await get('/addresses', {}, { silent: true })
      this.setData({ list: Array.isArray(list) ? list : [] })
    } catch (e) {
      this.setData({ list: [] })
    } finally {
      this.setData({ loading: false })
    }
  },

  onToggleForm() {
    this.setData({ showForm: !this.data.showForm })
  },

  onInput(e) {
    const field = e.currentTarget.dataset.field
    const form = Object.assign({}, this.data.form)
    form[field] = e.detail.value
    this.setData({ form })
  },

  onRegionChange(e) {
    const form = Object.assign({}, this.data.form)
    form.region = e.detail.value
    this.setData({ form })
  },

  onDefaultChange(e) {
    const form = Object.assign({}, this.data.form)
    form.isDefault = e.detail.value
    this.setData({ form })
  },

  async onSubmit() {
    const { receiver, phone, region, detail, isDefault } = this.data.form
    if (!receiver || receiver.length < 2) {
      wx.showToast({ title: '请填写收货人', icon: 'none' })
      return
    }
    // 手机号规则与后端保持一致：11 位、1 开头
    if (!/^1[3-9]\d{9}$/.test(phone)) {
      wx.showToast({ title: '手机号格式不正确', icon: 'none' })
      return
    }
    if (!region || region.length !== 3) {
      wx.showToast({ title: '请选择省市区', icon: 'none' })
      return
    }
    if (!detail || detail.length < 5) {
      wx.showToast({ title: '详细地址不少于 5 个字', icon: 'none' })
      return
    }
    wx.showLoading({ title: '保存中…', mask: true })
    try {
      await post('/addresses', {
        receiver,
        phone,
        province: region[0],
        city: region[1],
        district: region[2],
        detail,
        isDefault: isDefault ? 1 : 0
      })
      wx.hideLoading()
      wx.showToast({ title: '已保存', icon: 'success' })
      this.setData({
        showForm: false,
        form: { receiver: '', phone: '', region: [], detail: '', isDefault: true }
      })
      this.load()
    } catch (err) {
      wx.hideLoading()
      wx.showModal({ title: '保存失败', content: (err && err.message) || '请稍后重试', showCancel: false })
    }
  },

  async onPick(e) {
    const item = this.data.list[e.currentTarget.dataset.index]
    if (!item) return
    if (this.data.pickMode) {
      // 选中即回传：确认订单页在 onShow 里读取该全局值，避免用 URL 传复杂对象
      getApp().globalData.pickedAddress = item
      wx.navigateBack()
      return
    }
    try {
      await put(`/addresses/${item.id}/default`)
      wx.showToast({ title: '已设为默认', icon: 'success' })
      this.load()
    } catch (err) {
      // request 层已提示
    }
  }
})
