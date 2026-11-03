import { createApp } from 'vue'
import { createPinia } from 'pinia'
// 组件样式由 unplugin-vue-components 按需注入；函数式 API 不经过模板解析，需显式引入
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'

import App from './App.vue'
import router from './router'
import './styles/index.css'

const app = createApp(App)

// 全局注册 Element Plus 图标（模板中 <Clock/>、<Van/> 等直接使用）
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.use(createPinia())
app.use(router)
// Element Plus 组件已由 unplugin-vue-components 按需自动注册（见 vite.config.js）；
// 中文语言包改由 App.vue 的 <el-config-provider :locale="zhCn"> 提供，
// 因此这里不再 app.use(ElementPlus)。

// 用户点击「取消/关闭」确认框时，ElMessageBox 会以 'cancel' / 'close' 拒绝 Promise。
// 这属于正常交互而非异常，若各调用点未 catch，浏览器会打印 "Uncaught (in promise) cancel"，
// 污染控制台并干扰错误监控。这里统一吞掉这两个预期内的拒绝。
window.addEventListener('unhandledrejection', (e) => {
  const reason = e.reason
  const text = typeof reason === 'string' ? reason : reason && reason.message
  if (text === 'cancel' || text === 'close') {
    e.preventDefault()
  }
})

// Vue 会把「事件处理器内的异步拒绝」先行捕获并统一 console.error —— 此时上面的
// unhandledrejection 根本不会触发。因此还需在 Vue 层过滤同样的取消信号，
// 其余错误照常输出，保证真实异常仍然可观测。
app.config.errorHandler = (err, instance, info) => {
  const text = typeof err === 'string' ? err : err && err.message
  if (text === 'cancel' || text === 'close') return
  console.error(err, info)
}

// WorkBuddy 云登录回调必须在路由守卫与首屏渲染前处理（code 单次有效）。
// 普通访问（无回调参数）此步直接返回，不影响启动速度。
import { processCloudAuthCallback } from './lib/cloudAuthBoot'
import { captureTrafficSource } from './utils/trafficSource'
import { captureShareCode } from './utils/shareLink'

async function bootstrap() {
  // 站外渠道标记（?src=）只在进店这一次捕获，存进会话后随请求头带回建单
  captureTrafficSource()
  // 网关凭据（?sharecode=）进店即记忆，供「复制链接」给别人的新 URL 补码（否则被网关 403）
  captureShareCode()
  try {
    await processCloudAuthCallback()
  } catch (e) {
    console.error('[cloud-auth] 回调处理异常', e)
  }
  app.mount('#app')
}

bootstrap()
