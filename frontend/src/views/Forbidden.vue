<template>
  <div class="forbidden">
    <div class="fb-card">
      <div class="fb-code">403</div>
      <h1 class="fb-title">无权访问该页面</h1>
      <p class="fb-desc">
        当前账号（{{ roleName }}）没有访问
        <span v-if="fromPath" class="fb-path">{{ fromPath }}</span>
        <span v-else>此页面</span>
        的权限。
      </p>
      <p class="fb-hint">如需开通，请联系平台管理员调整账号角色后重试。</p>
      <div class="fb-actions">
        <el-button type="primary" @click="$router.replace(homePath)">回到{{ roleName }}首页</el-button>
        <el-button @click="$router.replace('/home')">返回商城</el-button>
        <el-button text @click="$router.back()">返回上一页</el-button>
      </div>
    </div>
  </div>
</template>

<script setup>
// 403 兜底页：路由守卫判定角色越权、或接口返回 code=403 时统一落到这里，
// 给出「为什么被拦 + 下一步怎么办」，而不是只弹一个后端报错提示后跳回首页。
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { roleHome } from '@/utils/safeRedirect'

const route = useRoute()
const userStore = useUserStore()

const ROLE_NAMES = { USER: '消费者', MERCHANT: '商家', ADMIN: '平台管理员', RIDER: '骑手' }

const roleName = computed(() => ROLE_NAMES[userStore.role] || '未登录')
const homePath = computed(() => roleHome(userStore.role) || '/home')
const fromPath = computed(() => {
  const from = route.query.from
  return typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') ? from : ''
})
</script>

<style scoped>
.forbidden {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--bg-page, #f5f7f6);
  padding: 24px;
}
.fb-card {
  text-align: center;
  max-width: 520px;
  padding: 48px 56px;
  background: var(--bg-card, #fff);
  border-radius: 16px;
  box-shadow: var(--shadow-md);
}
.fb-code {
  font-size: 72px;
  font-weight: 800;
  color: #d97706;
  line-height: 1;
}
.fb-title {
  margin: 12px 0 8px;
  color: var(--text-1, #1f2a24);
}
.fb-desc {
  color: var(--text-2, #4a5560);
  margin: 0 0 6px;
  line-height: 1.7;
}
.fb-path {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  background: #f1f5f4;
  padding: 1px 6px;
  border-radius: 4px;
  word-break: break-all;
}
.fb-hint {
  color: var(--text-3, #6b7785);
  font-size: 13px;
  margin: 0 0 24px;
}
.fb-actions {
  display: flex;
  gap: 10px;
  justify-content: center;
  flex-wrap: wrap;
}
</style>
