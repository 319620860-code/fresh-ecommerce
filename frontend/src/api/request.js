import axios from 'axios'
import { ElMessage } from 'element-plus'
import router from '@/router'
import { useUserStore } from '@/stores/user'
import { trafficSourceHeaders } from '@/utils/trafficSource'

// axios 实例：baseURL 走 /api，由 Vite 代理到后端 8081
const service = axios.create({
  baseURL: '/api',
  timeout: 15000
})

/* ---------------- 首屏接口预取消费 ----------------
   public/prefetch/home.js 以 async 方式随 index.html 加载，在 HTML 解析阶段就把首页几个
   公开 GET 发了出去，结果挂在 window.__HOME_PREFETCH__。这里把 config.adapter 换成
   直接返回该响应的函数，调用方完全无感知：api/category.js 的 in-flight 去重与 TTL 缓存、
   各页面的 catch 降级都照常生效。

   命中条件从严：仅 GET、完整 URL（含查询串）逐字匹配、同一 key 只消费一次。
   未命中或预取本身失败一律交回默认 adapter 链——预取只做加速，不引入新的失败点。 */
const PREFETCH_BAG = '__HOME_PREFETCH__'

function prefetchUrl(config) {
  if (!config.url) return null
  let url = config.url
  if (config.baseURL && url.indexOf(config.baseURL + '/') !== 0) {
    url = config.baseURL + url
  }
  const query = new URLSearchParams(config.params || {}).toString()
  if (query) url += (url.indexOf('?') >= 0 ? '&' : '?') + query
  return url
}

function shortenByPrefetch(config) {
  if (String(config.method || 'get').toLowerCase() !== 'get') return
  const bag = typeof window !== 'undefined' ? window[PREFETCH_BAG] : null
  if (!bag) return
  const url = prefetchUrl(config)
  const pending = url && bag[url]
  if (!pending) return
  // 一次性消费：同一 URL 的后续请求走真实网络，避免把旧响应反复喂给不同调用方
  delete bag[url]
  const fallback = axios.getAdapter(['xhr'])
  config.adapter = () =>
    pending.then(
      (data) => ({ data, status: 200, statusText: 'OK', headers: {}, config, request: {} }),
      () => fallback(config)
    )
}

// 同一时刻多个接口失败时，避免同样的错误提示层层堆叠遮挡页面。
// 只做 2.5 秒内的同文案去重，不改变错误传播与调用方的降级逻辑。
const shownErrors = new Map()
function notifyError(message) {
  const text = String(message || '')
  const now = Date.now()
  if (now - (shownErrors.get(text) || 0) < 2500) return
  shownErrors.set(text, now)
  ElMessage.error(text)
}

/**
 * 静态资源（<img src="/evidence/..."> / <a href="/products/...">）由浏览器直接发起，
 * 无法附加 Authorization 头；把 JWT 同步到同源 Cookie，供后端凭证拦截器识别登录态。
 * 这里与 localStorage 里的 token 同源同生命周期（后端 JWT 默认 24h）。
 */
function syncAuthCookie(token) {
  if (typeof document === 'undefined' || !token) return
  const secure = typeof location !== 'undefined' && location.protocol === 'https:' ? '; Secure' : ''
  document.cookie = `fresh_token=${encodeURIComponent(token)}; Path=/; Max-Age=86400; SameSite=Lax${secure}`
}

// 请求拦截：自动携带 JWT
service.interceptors.request.use(
  (config) => {
    const userStore = useUserStore()
    if (userStore.token) {
      config.headers.Authorization = `Bearer ${userStore.token}`
      // WorkBuddy 线上网关会丢弃 Authorization 头，只透传自定义头；
      // 两个都带上，本地直连与线上网关都能完成鉴权（后端三种来源等价）
      config.headers['X-Auth-Token'] = userStore.token
      syncAuthCookie(userStore.token)
    }
    // 站外渠道标记（?src=）随请求带回；只有建单落库消费，其他接口带着也不产生副作用
    Object.assign(config.headers, trafficSourceHeaders())
    // 与上面两步串行：预取脚本已带过同样的鉴权头，这里只做 URL 级复用
    shortenByPrefetch(config)
    return config
  },
  (error) => Promise.reject(error)
)

// 把后端技术性报错映射为面向用户的友好文案（避免把接口路径/堆栈类信息暴露给终端用户）
function sanitizeMessage(msg) {
  if (!msg) return ''
  if (msg.includes('接口不存在')) return '请求的资源不存在，请刷新页面后重试'
  if (msg.includes('系统繁忙')) return '服务暂时繁忙，请稍后重试'
  if (msg.includes('参数校验失败')) return '提交的信息有误，请检查后重试'
  return msg
}

/**
 * 业务错误对象：后端 Result {code, message} 在 HTTP 200 下返回失败时使用。
 * 必须把 code 挂到 Error 上，否则页面只看到「没有 response」，
 * 会把 404/409 这类明确业务错误误判成网络异常。
 */
function businessError(data) {
  const message = (data && data.message) || 'Error'
  const err = new Error(message)
  err.business = true
  err.bizMessage = message
  err.businessCode = data && data.code
  err.code = data && data.code
  return err
}

// ---------------- 幂等 GET 的轻量重试 ----------------
// 仅对 GET/HEAD 自动重试一次：网络抖动、502/503/504 时提升成功率；
// 断网（navigator.onLine=false）、401/403/业务错误、主动取消、下载类请求一律不重试。
const RETRY_STATUS = new Set([502, 503, 504])
const RETRY_DELAY = 400

function shouldRetry(error) {
  const cfg = error.config || {}
  const method = String(cfg.method || 'get').toLowerCase()
  if (method !== 'get' && method !== 'head') return false
  if (cfg.silent || cfg.raw) return false
  if (error.code === 'ERR_CANCELED') return false
  if (typeof navigator !== 'undefined' && navigator.onLine === false) return false
  const max = cfg.retry == null ? 1 : Number(cfg.retry)
  if (!Number.isFinite(max) || max <= 0) return false
  if ((cfg.__retryCount || 0) >= max) return false
  if (!error.response) return true
  return RETRY_STATUS.has(Number(error.response.status))
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

// 越权统一兜底（M6）：不再只是弹一个后端报错，而是落到 403 页说明原因。
// 并发多个请求同时 403 时只跳一次，避免 router 重复导航报错。
let redirectingTo403 = false
function handleForbidden(config) {
  if (config?.silent || redirectingTo403) return
  if (router.currentRoute.value.path === '/403') return
  redirectingTo403 = true
  ElMessage.warning('您没有访问该资源的权限')
  router
    .push({ path: '/403', query: { from: router.currentRoute.value.fullPath } })
    .finally(() => {
      redirectingTo403 = false
    })
}

// 响应拦截：统一解包 Result {code, message, data}
// config.silent=true 的请求（旧后端可能没有该路由）失败时不弹错误提示，由调用方自行降级
service.interceptors.response.use(
  (response) => {
    // raw=true：下载类接口需要读取响应头（如导出条数/截断标记）与二进制体，直接返回完整响应
    if (response.config?.raw) {
      return response
    }
    const data = response.data
    if (data && typeof data === 'object' && 'code' in data) {
      if (data.code === 200) {
        return data
      }
      if (data.code === 403) {
        handleForbidden(response.config)
        return Promise.reject(businessError(data))
      }
      if (!response.config?.silent) {
        notifyError(sanitizeMessage(data.message) || '请求失败')
      }
      return Promise.reject(businessError(data))
    }
    return data
  },
  async (error) => {
    // 幂等 GET 遇到网络抖动 / 502-504 时先自动重试一次，重试期间不弹提示
    if (shouldRetry(error)) {
      const cfg = error.config
      cfg.__retryCount = (cfg.__retryCount || 0) + 1
      await delay(RETRY_DELAY * cfg.__retryCount)
      return service(cfg)
    }
    if (error.response) {
      const { status, data } = error.response
      if (status === 401) {
        // 可选接口（silent）：后端没有该路由时返回 401，属正常降级，
        // 不能清会话、也不能把访客踢到登录页；真正的登录过期会由后续非 silent 请求触发。
        if (error.config?.silent) {
          return Promise.reject(error)
        }
        const userStore = useUserStore()
        const wasLoggedIn = !!userStore.token
        // 透传后端真实文案（如「账号不存在或已被禁用」），不再一律显示「登录已过期」
        const msg = (data && data.message) || (wasLoggedIn ? '登录已过期，请重新登录' : '请先登录后再操作')
        userStore.clearLocal()
        ElMessage.warning(msg)
        if (router.currentRoute.value.path !== '/login') router.push('/login')
      } else if (status === 403) {
        // 网关/代理层直接返回 403（无 Result 包装）时同样落到 403 页
        handleForbidden(error.config)
      } else if (status === 503) {
        // 薄代理镜像连不上 Java 后端时的统一返回：给用户明确提示，不白屏、不静默失败
        if (!error.config?.silent) notifyError('演示后端暂不可用，请稍后重试')
      } else if (!error.config?.silent) {
        notifyError(sanitizeMessage(data?.message) || `请求错误（${status}）`)
      }
    } else {
      console.error('[request] 网络异常:', error?.message, '（后端 8081 是否启动）')
      if (!error.config?.silent) notifyError('网络异常，演示后端可能未启动，请稍后重试')
    }
    return Promise.reject(error)
  }
)

export default service
