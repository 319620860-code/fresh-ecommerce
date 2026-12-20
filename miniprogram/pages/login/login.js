const { post, get } = require('../../utils/request')

Page({
  data: {
    username: '',
    password: '',
    submitting: false,
    redirect: '',
    user: null
  },

  onLoad(query) {
    wx.setNavigationBarTitle({ title: '登录' })
    this.setData({
      redirect: query.redirect ? decodeURIComponent(query.redirect) : '',
      user: getApp().globalData.user
    })
  },

  onInput(e) {
    this.setData({ [e.currentTarget.dataset.field]: e.detail.value })
  },

  async onSubmit() {
    const { username, password } = this.data
    if (!username || !password) {
      wx.showToast({ title: '请输入账号与密码', icon: 'none' })
      return
    }
    if (this.data.submitting) return
    this.setData({ submitting: true })
    try {
      const res = await post('/auth/login', { username: username.trim(), password }, { auth: false })
      // 后端返回 { token, user }；token 可能在 data 里也可能在 data.token
      const token = (res && (res.token || (res.data && res.data.token))) || ''
      const user = (res && (res.user || (res.data && res.data.user))) || null
      if (!token) {
        throw new Error('登录响应缺少令牌')
      }
      getApp().setLogin(token, user)
      this.setData({ user })
      wx.showToast({ title: '登录成功', icon: 'success' })
      setTimeout(() => this.goNext(), 500)
    } catch (err) {
      // request 层已提示具体原因（账号或密码错误 / 已锁定 / 需要图形码）
    } finally {
      this.setData({ submitting: false })
    }
  },

  goNext() {
    const redirect = this.data.redirect
    if (redirect) {
      // tab 页只能用 switchTab，其余用 redirectTo
      const tabs = ['/pages/index/index', '/pages/cart/cart', '/pages/orders/orders']
      if (tabs.indexOf(redirect) >= 0) {
        wx.switchTab({ url: redirect })
      } else {
        wx.redirectTo({ url: redirect })
      }
      return
    }
    const pages = getCurrentPages()
    if (pages.length > 1) {
      wx.navigateBack()
    } else {
      wx.switchTab({ url: '/pages/index/index' })
    }
  },

  async onLogout() {
    wx.showModal({
      title: '退出登录',
      content: '退出后需要重新输入账号密码',
      success: async (res) => {
        if (!res.confirm) return
        try {
          // 通知服务端把当前令牌加入黑名单，避免退出后旧令牌仍可用
          await post('/auth/logout', {}, { silent: true })
        } catch (e) {
          // 网络失败也要清本地态，否则用户被"锁"在登录态里
        }
        getApp().clearLogin()
        this.setData({ user: null })
        wx.showToast({ title: '已退出', icon: 'success' })
      }
    })
  },

  async onRefreshProfile() {
    try {
      const profile = await get('/auth/profile', {}, { silent: true })
      if (profile) {
        getApp().setLogin(getApp().globalData.token, profile)
        this.setData({ user: profile })
      }
    } catch (e) {
      // 令牌失效时 request 层已跳转登录
    }
  }
})
