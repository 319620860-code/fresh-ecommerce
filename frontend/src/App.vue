<template>
  <el-config-provider :locale="zhCn">
    <!-- 全局错误兜底：路由懒加载失败（断网/资源 404）或页面渲染异常时，
         用可读的提示页替代空白的 router-view，并提供重试入口 -->
    <div v-if="errorState" class="page-error" role="alert" aria-live="assertive">
      <div class="pe-card">
        <div class="pe-icon" aria-hidden="true">!</div>
        <h1 class="pe-title">{{ errorState.title }}</h1>
        <p class="pe-desc">{{ errorState.message }}</p>
        <p v-if="errorState.hint" class="pe-hint">{{ errorState.hint }}</p>
        <div class="pe-actions">
          <button type="button" class="pe-btn pe-btn-primary" @click="onRetry">
            {{ errorState.retryText }}
          </button>
          <button type="button" class="pe-btn" @click="onHome">返回首页</button>
        </div>
        <details v-if="errorState.detail" class="pe-detail">
          <summary>技术详情</summary>
          <code>{{ errorState.detail }}</code>
        </details>
      </div>
    </div>
    <router-view v-else />
  </el-config-provider>
</template>

<script setup>
import { computed, onErrorCaptured, ref } from 'vue'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import router, { routeLoadError, retryRouteLoad, dismissRouteLoadError } from '@/router'
// 根组件：路由出口 + 全局错误边界。
// ElConfigProvider 提供中文语言包（按需引入模式下替代 app.use(ElementPlus, { locale })），
// 保证 MessageBox 按钮、分页、日期选择器等组件默认文案中文化。

// 渲染期异常的兜底（Vue 3 没有内置 ErrorBoundary，用 onErrorCaptured 实现）
const renderError = ref('')
onErrorCaptured((err) => {
  // Element Plus 的表单校验失败（validate() reject 的字段对象 {username:[...]}）与确认框
  // 取消（ElMessageBox reject 的 'cancel'/'close' 字符串）都不是渲染异常，
  // 绝不能把它们当致命错误把整页顶成「页面出现异常」。这里兜底拦截一切非 Error 值。
  if (!(err instanceof Error)) {
    return false
  }
  console.error('[App] 页面渲染异常:', err)
  renderError.value = (err && (err.message || String(err))) || '页面渲染异常'
  return false
})

const errorState = computed(() => {
  if (routeLoadError.active) {
    return {
      title: routeLoadError.offline ? '网络连接已断开' : '页面暂时加载失败',
      message: routeLoadError.message,
      hint: routeLoadError.offline
        ? '本次只是页面资源没有下载成功；网络恢复后点击重试即可，登录状态与购物车不会丢失。'
        : '可先点击重试；若多次失败，请确认网络恢复或后端服务已启动。',
      retryText: routeLoadError.offline ? '重试（请先恢复网络）' : '重新加载页面',
      detail: routeLoadError.detail
    }
  }
  if (renderError.value) {
    return {
      title: '页面出现异常',
      message: '页面渲染时遇到问题，已为你安全兜底。',
      hint: '重新加载页面通常即可恢复；若持续出现，请记录下方技术详情。',
      retryText: '重新加载页面',
      detail: renderError.value
    }
  }
  return null
})

function onRetry() {
  if (routeLoadError.active) {
    retryRouteLoad()
    return
  }
  window.location.reload()
}

function onHome() {
  dismissRouteLoadError()
  renderError.value = ''
  router.replace('/home').catch(() => {})
}
</script>

<style>
/* 全局基础样式（配色与排版变量统一由 styles/index.css 提供） */
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}

html,
body,
#app {
  height: 100%;
}

body {
  font-family: var(--font-sans);
  background-color: var(--bg-page);
  color: var(--text-2);
}

a {
  text-decoration: none;
  color: inherit;
}

/* 错误兜底页使用纯 CSS 固定配色：即使路由 chunk 的样式没加载，也能保证可读 */
.page-error {
  min-height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px 20px;
  background: #f5f8f6;
  color: #26332d;
}

.pe-card {
  width: 100%;
  max-width: 520px;
  padding: 32px 28px;
  border-radius: 16px;
  background: #ffffff;
  border: 1px solid #e2ebe5;
  box-shadow: 0 10px 30px rgba(28, 60, 43, 0.08);
  text-align: center;
}

.pe-icon {
  width: 52px;
  height: 52px;
  margin: 0 auto 16px;
  border-radius: 50%;
  background: #fdf0e6;
  color: #d97706;
  font-size: 26px;
  font-weight: 700;
  line-height: 52px;
}

.pe-title {
  margin-bottom: 10px;
  font-size: 22px;
  font-weight: 700;
  color: #1f2d26;
}

.pe-desc {
  font-size: 15px;
  line-height: 1.7;
  color: #4b5a52;
}

.pe-hint {
  margin-top: 10px;
  font-size: 13px;
  line-height: 1.7;
  color: #7a8a80;
}

.pe-actions {
  display: flex;
  gap: 12px;
  justify-content: center;
  flex-wrap: wrap;
  margin-top: 22px;
}

.pe-btn {
  min-width: 120px;
  padding: 10px 20px;
  border-radius: 999px;
  border: 1px solid #cfdcd4;
  background: #ffffff;
  color: #2f4a3b;
  font-size: 14px;
  font-family: inherit;
  cursor: pointer;
  transition: all 0.2s ease;
}

.pe-btn:hover {
  border-color: #7fb99a;
  color: #1c7c4a;
}

.pe-btn-primary {
  border-color: #0e9f6e;
  background: #0e9f6e;
  color: #ffffff;
  font-weight: 600;
}

.pe-btn-primary:hover {
  border-color: #0b8a5f;
  background: #0b8a5f;
  color: #ffffff;
}

.pe-detail {
  margin-top: 20px;
  text-align: left;
  font-size: 12px;
  color: #7a8a80;
}

.pe-detail summary {
  cursor: pointer;
  outline: none;
}

.pe-detail code {
  display: block;
  margin-top: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  background: #f4f7f5;
  color: #5c6b62;
  word-break: break-all;
  white-space: pre-wrap;
}
</style>
