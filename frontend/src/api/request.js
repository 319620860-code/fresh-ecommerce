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

// 请求拦截：自动携带 JWT
service.interceptors.request.use(
  (config) => {
    const userStore = useUserStore()
    if (userStore.token) {
      config.headers.Authorization = `Bearer ${userStore.token}`
    }
    // 站外渠道标记（?src=）随请求带回；只有建单落库消费，其他接口带着也不产生副作用
    Object.assign(config.headers, trafficSourceHeaders())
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
        return Promise.reject(new Error(data.message || 'Forbidden'))
      }
      if (!response.config?.silent) {
        ElMessage.error(sanitizeMessage(data.message) || '请求失败')
      }
      return Promise.reject(new Error(data.message || 'Error'))
    }
    return data
  },
  (error) => {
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
        if (!error.config?.silent) ElMessage.error('演示后端暂不可用，请稍后重试')
      } else if (!error.config?.silent) {
        ElMessage.error(sanitizeMessage(data?.message) || `请求错误（${status}）`)
      }
    } else {
      console.error('[request] 网络异常:', error?.message, '（后端 8081 是否启动）')
      if (!error.config?.silent) ElMessage.error('网络异常，演示后端可能未启动，请稍后重试')
    }
    return Promise.reject(error)
  }
)

export default service
