/**
 * wx.request 封装：与 Web 端 axios 实例保持同一套语义。
 *
 * 统一处理的三件事：
 *   1. 鉴权头：同时带 Authorization 与 X-Auth-Token。线上网关会丢弃 Authorization，
 *      后端对三种来源等价识别，双头齐发在「本地直连 / 网关转发 / 小程序」下都能通过。
 *   2. 业务信封：后端统一返回 { code, message, data }，HTTP 200 也可能是业务失败，
 *      不能只看 statusCode，否则「库存不足」会被当成成功。
 *   3. 401 兜底：令牌过期就地清态并跳登录，避免后续请求连环报错。
 */
const app = () => getApp()

const TOKEN_KEY = 'fresh_token'
const USER_KEY = 'fresh_user'

function baseUrl() {
  const instance = app()
  return (instance && instance.globalData && instance.globalData.baseUrl) || 'https://www.xianda.me/api'
}

function getToken() {
  try {
    return wx.getStorageSync(TOKEN_KEY) || ''
  } catch (e) {
    return ''
  }
}

function getUser() {
  try {
    return wx.getStorageSync(USER_KEY) || null
  } catch (e) {
    return null
  }
}

function buildHeader(auth) {
  const header = { 'Content-Type': 'application/json' }
  const token = getToken()
  if (auth && token) {
    header.Authorization = `Bearer ${token}`
    header['X-Auth-Token'] = token
  }
  return header
}

/**
 * @param {Object} options
 * @param {string} options.url      以 / 开头的相对路径，如 /products
 * @param {string} [options.method] GET / POST / PUT / DELETE
 * @param {Object} [options.data]   GET 会自动拼成 query
 * @param {boolean} [options.auth]  是否携带令牌，默认 true
 * @param {boolean} [options.silent] 失败时不弹 toast，由调用方自己处理
 */
function request(options = {}) {
  const { url, method = 'GET', data = {}, auth = true, silent = false } = options
  return new Promise((resolve, reject) => {
    wx.request({
      url: baseUrl() + url,
      method,
      data,
      header: buildHeader(auth),
      timeout: 15000,
      success(res) {
        const status = res.statusCode
        // 401：令牌过期或被吊销，就地清态并引导重新登录
        if (status === 401) {
          const instance = app()
          if (instance && instance.clearLogin) instance.clearLogin()
          wx.showToast({ title: '登录已失效，请重新登录', icon: 'none' })
          setTimeout(() => wx.navigateTo({ url: '/pages/login/login' }), 600)
          reject(new Error('UNAUTHORIZED'))
          return
        }
        const body = res.data
        if (body && typeof body === 'object' && 'code' in body) {
          if (body.code === 200) {
            resolve(body.data)
            return
          }
          const message = body.message || '请求失败'
          if (!silent) wx.showToast({ title: message, icon: 'none' })
          const err = new Error(message)
          err.bizCode = body.code
          reject(err)
          return
        }
        // 非信封响应（如支付宝回跳页、静态文件）按原始数据返回
        if (status >= 200 && status < 300) {
          resolve(body)
          return
        }
        reject(new Error(`HTTP ${status}`))
      },
      fail(err) {
        if (!silent) {
          wx.showToast({ title: '网络异常，请检查网络后重试', icon: 'none' })
        }
        reject(new Error(err && err.errMsg ? err.errMsg : 'NETWORK_ERROR'))
      }
    })
  })
}

const get = (url, data, options) => request(Object.assign({ url, method: 'GET', data }, options))
const post = (url, data, options) => request(Object.assign({ url, method: 'POST', data }, options))
const put = (url, data, options) => request(Object.assign({ url, method: 'PUT', data }, options))
const del = (url, data, options) => request(Object.assign({ url, method: 'DELETE', data }, options))

module.exports = { request, get, post, put, del, getToken, getUser, TOKEN_KEY, USER_KEY }
