/**
 * 小程序页面逻辑验证器（无开发者工具）。
 *
 * 为什么这样做：
 *   微信开发者工具首次启动必须扫码登录，CI/无图形环境下打不开；
 *   而小程序端最容易出错的恰恰不是渲染，是「接口路径 / 字段名 / 图片地址 / 登录态处理」——
 *   这些都能在 Node 里用真实 HTTP 请求跑出来。
 *
 * 做法：
 *   1. 用桩实现 global.wx / global.Page / global.App / global.getApp；
 *   2. 直接 require 小程序目录下的页面 JS（不改一行源码）；
 *   3. 调用页面生命周期与事件处理函数，断言 setData 后的数据形态；
 *   4. wx.request 桩走真实 https 请求，打到线上后端。
 *
 * 覆盖不到的部分（如实声明）：WXML 渲染、wxss 样式、真机手势、真机图片加载。
 */
const https = require('https')
const path = require('path')
const Module = require('module')

const MP_ROOT = path.resolve(__dirname, '../../miniprogram')

/* ---------------- 运行期桩 ---------------- */
const storage = new Map()
const log = { toasts: [], nav: [], modal: [], clipboard: [], titles: [] }
let requestLog = []
let autoConfirmModal = true
let modalReply = null

function resetLog() {
  requestLog = []
  log.toasts.length = 0
  log.nav.length = 0
  log.modal.length = 0
}

global.wx = {
  getStorageSync: (k) => (storage.has(k) ? storage.get(k) : ''),
  setStorageSync: (k, v) => storage.set(k, v),
  removeStorageSync: (k) => storage.delete(k),
  showToast: (o) => log.toasts.push(o.title),
  showLoading: () => {},
  hideLoading: () => {},
  navigateTo: (o) => log.nav.push({ type: 'navigateTo', url: o.url }),
  redirectTo: (o) => log.nav.push({ type: 'redirectTo', url: o.url }),
  switchTab: (o) => log.nav.push({ type: 'switchTab', url: o.url }),
  navigateBack: () => log.nav.push({ type: 'navigateBack' }),
  reLaunch: (o) => log.nav.push({ type: 'reLaunch', url: o.url }),
  setNavigationBarTitle: (o) => log.titles.push(o.title),
  stopPullDownRefresh: () => {},
  setClipboardData: (o) => log.clipboard.push(o.data),
  showModal: (o) => {
    log.modal.push(o.title || '')
    const reply = modalReply || { confirm: autoConfirmModal, cancel: !autoConfirmModal }
    if (typeof o.success === 'function') setTimeout(() => o.success(reply), 0)
  },
  getSystemInfoSync: () => ({ platform: 'devtools', windowWidth: 375 }),
  request: (opts) => httpRequest(opts)
}

global.getCurrentPages = () => [{}, {}]

/** 真发 https 请求：把小程序侧的 url/header/data 原样带到线上后端 */
function httpRequest(opts) {
  let url = opts.url
  const method = (opts.method || 'GET').toUpperCase()
  let body = null
  const headers = Object.assign({}, opts.header || {})
  if (method === 'GET') {
    const qs = opts.data && Object.keys(opts.data).length
      ? Object.keys(opts.data)
          .filter((k) => opts.data[k] !== undefined && opts.data[k] !== null)
          .map((k) => `${encodeURIComponent(k)}=${encodeURIComponent(opts.data[k])}`)
          .join('&')
      : ''
    if (qs) url += (url.indexOf('?') >= 0 ? '&' : '?') + qs
  } else if (opts.data && Object.keys(opts.data).length) {
    body = JSON.stringify(opts.data)
    headers['Content-Length'] = Buffer.byteLength(body)
  }

  requestLog.push({ method, url, auth: !!headers['X-Auth-Token'] })

  return new Promise((resolve) => {
    const req = https.request(url, { method, headers, timeout: 20000 }, (res) => {
      const chunks = []
      res.on('data', (c) => chunks.push(c))
      res.on('end', () => {
        const raw = Buffer.concat(chunks).toString('utf8')
        let parsed = raw
        try {
          parsed = JSON.parse(raw)
        } catch (e) {
          // 保留原始文本（例如 HTML）
        }
        const out = { statusCode: res.statusCode, data: parsed, header: res.headers }
        if (opts.success) opts.success(out)
        resolve(out)
      })
    })
    req.on('error', (err) => {
      const out = { statusCode: 0, data: null, errMsg: 'request:fail ' + err.message }
      if (opts.fail) opts.fail(out)
      resolve(out)
    })
    req.on('timeout', () => req.destroy(new Error('timeout')))
    if (body) req.write(body)
    req.end()
  })
}

/* ---------------- App / Page 注册桩 ---------------- */
let appConfig = null
let appInstance = null
let lastPageConfig = null

global.App = (cfg) => {
  appConfig = cfg
  return cfg
}
global.Page = (cfg) => {
  lastPageConfig = cfg
  return cfg
}
global.getApp = () => appInstance

function bootApp() {
  // 清掉 require 缓存，保证每次都是干净的模块状态
  Object.keys(require.cache).forEach((k) => {
    if (k.startsWith(MP_ROOT)) delete require.cache[k]
  })
  appConfig = null
  require(path.join(MP_ROOT, 'app.js'))
  if (!appConfig) throw new Error('app.js 没有调用 App()')
  appInstance = Object.assign({}, appConfig)
  appInstance.globalData = Object.assign({}, appConfig.globalData)
  if (typeof appInstance.onLaunch === 'function') appInstance.onLaunch.call(appInstance)
  return appInstance
}

/** 加载一个页面，返回带 setData 的实例 */
function loadPage(relPath) {
  lastPageConfig = null
  const abs = path.join(MP_ROOT, relPath)
  // 必须清掉该模块的 require 缓存：否则第二次加载同一页面时模块被复用，
  // Page() 不会再执行，lastPageConfig 仍是上一次的 null
  delete require.cache[require.resolve(abs)]
  require(abs)
  if (!lastPageConfig) throw new Error(`${relPath} 没有调用 Page()`)
  const cfg = lastPageConfig
  const page = Object.assign({}, cfg)
  page.data = JSON.parse(JSON.stringify(cfg.data || {}))
  page.__setDataCount = 0
  page.setData = function (patch) {
    this.__setDataCount += 1
    Object.keys(patch).forEach((k) => {
      this.data[k] = patch[k]
    })
  }
  return page
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

module.exports = {
  MP_ROOT,
  storage,
  log,
  resetLog,
  bootApp,
  loadPage,
  getAppRef: () => appInstance,
  getRequests: () => requestLog,
  sleep,
  setToken: (t) => storage.set('fresh_token', t),
  setUser: (u) => storage.set('fresh_user', u),
  setModalReply: (r) => {
    modalReply = r
  }
}
