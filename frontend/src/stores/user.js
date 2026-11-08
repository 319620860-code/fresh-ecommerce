import { defineStore } from 'pinia'
import { login as loginApi, register as registerApi, profile as profileApi, logout as logoutApi } from '@/api/auth'

const TOKEN_KEY = 'fresh_token'
const USER_KEY = 'fresh_user'

/**
 * 清除与 token 同步的鉴权 Cookie（request.js 会为静态资源访问写入 `fresh_token`）。
 * 登出/401 时不清会把已吊销的令牌继续带给 /evidence/** 等静态请求。
 */
function clearTokenCookie() {
  if (typeof document === 'undefined') return
  document.cookie = 'fresh_token=; Path=/; Max-Age=0; SameSite=Lax'
}

/**
 * 读取持久化用户信息：localStorage 可能被手工改坏或被旧版本写入非法 JSON，
 * 解析失败按未登录处理并清掉脏值，避免整个应用在初始化阶段白屏。
 */
function readStoredUser() {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? JSON.parse(raw) : null
  } catch (e) {
    console.warn('[user] 本地用户信息损坏，已清除', e)
    localStorage.removeItem(USER_KEY)
    localStorage.removeItem(TOKEN_KEY)
    return null
  }
}

/**
 * 用户登录态：token 与用户信息持久化到 localStorage，
 * 刷新页面不丢登录状态。
 */
export const useUserStore = defineStore('user', {
  state: () => ({
    token: localStorage.getItem(TOKEN_KEY) || '',
    userInfo: readStoredUser()
  }),

  getters: {
    isLoggedIn: (state) => !!state.token,
    role: (state) => state.userInfo?.role || ''
  },

  actions: {
    async login(form) {
      const res = await loginApi(form)
      this.setAuth(res.data.token, res.data.user)
      return res
    },

    async register(form) {
      return await registerApi(form)
    },

    async loadProfile() {
      const res = await profileApi()
      this.setAuth(this.token, res.data)
      return res
    },

    setAuth(token, user) {
      this.token = token
      this.userInfo = user
      localStorage.setItem(TOKEN_KEY, token)
      localStorage.setItem(USER_KEY, JSON.stringify(user))
    },

    async logout() {
      // 主动登出：带当前令牌通知服务端吊销（加入黑名单），再清本地。
      // 防重入：401 拦截器等场景重复触发时直接走本地清理，
      // 避免「请求 → 401 → 再请求 → 401」的循环。
      if (this._loggingOut) {
        this.clearLocal()
        return
      }
      this._loggingOut = true
      try {
        if (this.token) {
          await logoutApi()
        }
      } catch (e) {
        // 忽略：服务端不可达或令牌已失效，本地照常清理
      } finally {
        this._loggingOut = false
        this.clearLocal()
      }
    },

    /** 仅清理本地登录态（不调用服务端）：供 401 拦截器、改密后等「服务端已吊销」场景使用 */
    clearLocal() {
      this.token = ''
      this.userInfo = null
      localStorage.removeItem(TOKEN_KEY)
      localStorage.removeItem(USER_KEY)
      clearTokenCookie()
    }
  }
})
