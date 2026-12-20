/**
 * 小程序入口。
 *
 * 设计取舍：不接 wx.login + code2session，改用平台既有的「账号 + 口令」登录。
 * 原因：code2session 需要真实 AppID 与后端 appid/secret 配置，而本项目主体资质尚未办理；
 * 用账号登录可以让小程序端在没有 AppID 的情况下（开发者工具「游客模式」）完整跑通全链路，
 * 后续拿到 AppID 后只需在本文件里补一次 wx.login 换绑即可。
 */
const { getToken, getUser } = require('./utils/request')

App({
  globalData: {
    // 与 Web 端共用同一套后端与同一份 JWT 语义
    baseUrl: 'https://www.xianda.me/api',
    token: '',
    user: null,
    cartCount: 0
  },

  onLaunch() {
    this.globalData.token = getToken()
    this.globalData.user = getUser()
  },

  /** 其它页面在登录成功后调用，同步全局登录态 */
  setLogin(token, user) {
    this.globalData.token = token || ''
    this.globalData.user = user || null
    if (token) {
      wx.setStorageSync('fresh_token', token)
    }
    if (user) {
      wx.setStorageSync('fresh_user', user)
    }
  },

  clearLogin() {
    this.globalData.token = ''
    this.globalData.user = null
    wx.removeStorageSync('fresh_token')
    wx.removeStorageSync('fresh_user')
  },

  /** 未登录时统一跳登录页，并带上来路以便登录后返回 */
  requireLogin(redirect) {
    if (this.globalData.token) return true
    const url = redirect ? `/pages/login/login?redirect=${encodeURIComponent(redirect)}` : '/pages/login/login'
    wx.navigateTo({ url })
    return false
  }
})
