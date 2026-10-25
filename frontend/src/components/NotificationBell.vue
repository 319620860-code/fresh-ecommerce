<template>
  <el-popover
    v-model:visible="visible"
    placement="bottom-end"
    :width="360"
    trigger="click"
    popper-class="noti-popover"
    @show="onShow"
  >
    <template #reference>
      <button class="bell-btn" type="button" :aria-label="`通知，${unread} 条未读`">
        <el-badge :value="unread" :max="99" :hidden="unread === 0" :offset="[-2, 2]">
          <el-icon :size="19"><Bell /></el-icon>
        </el-badge>
      </button>
    </template>

    <div class="noti-head">
      <span class="noti-head-title">通知{{ unread ? `（${unread}）` : '' }}</span>
      <el-tooltip :disabled="!!unread" content="暂无未读消息" placement="top">
        <el-button link size="small" :disabled="!unread" @click="onReadAll">全部已读</el-button>
      </el-tooltip>
    </div>

    <div v-if="loading" class="noti-tip">加载中…</div>
    <div v-else-if="!list.length" class="noti-tip">暂无新通知</div>
    <ul v-else class="noti-list">
      <li
        v-for="n in list"
        :key="n.id"
        class="noti-item"
        :class="{ 'is-unread': n.readFlag === 0 }"
        @click="onClick(n)"
      >
        <span class="noti-dot" :class="{ on: n.readFlag === 0 }"></span>
        <div class="noti-body">
          <div class="noti-item-title">{{ n.title }}</div>
          <div class="noti-item-content">{{ n.content }}</div>
          <div class="noti-item-time">{{ relTime(n.createdAt) }}</div>
        </div>
      </li>
    </ul>
  </el-popover>
</template>

<script setup>
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { isSafeInternalPath } from '@/utils/nav'
import {
  notificationList,
  notificationRead,
  notificationReadAll,
  notificationUnreadCount
} from '@/api/notification'

const POLL_MS = 30000
const MAX_FAIL = 3

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const visible = ref(false)
const unread = ref(0)
const list = ref([])
const loading = ref(false)
let timer = null
let failCount = 0

/** 轮询未读数：只在已登录且页面可见时请求，连续失败则停止轮询避免刷屏报错 */
async function refreshCount() {
  if (!userStore.isLoggedIn || document.visibilityState === 'hidden') return
  try {
    const res = await notificationUnreadCount()
    unread.value = Number(res.data || 0)
    failCount = 0
  } catch (e) {
    failCount += 1
    if (failCount >= MAX_FAIL) stopPolling()
  }
}

async function loadList() {
  if (!userStore.isLoggedIn) return
  loading.value = true
  try {
    const res = await notificationList({ limit: 10 })
    list.value = res.data || []
  } catch (e) {
    list.value = []
  } finally {
    loading.value = false
  }
}

function onShow() {
  loadList()
  refreshCount()
}

async function onClick(n) {
  if (n.readFlag === 0) {
    try {
      await notificationRead(n.id)
      n.readFlag = 1
      await refreshCount()
    } catch (e) {
      // 已读失败不阻断跳转
    }
  }
  if (n.link) {
    visible.value = false
    if (isSafeInternalPath(n.link)) {
      const target = router.resolve(n.link)
      // 已在目标页时重复点同一条通知：路由不变、页面不会重新挂载，
      // 追加一次性参数让页面重新执行定位/高亮，而不是看起来“没反应”
      if (target.fullPath === route.fullPath) {
        router.push({ path: target.path, query: { ...target.query, _locate: Date.now() }, hash: target.hash })
      } else {
        router.push(n.link)
      }
    }
  }
}

async function onReadAll() {
  try {
    await notificationReadAll()
    list.value = list.value.map((i) => ({ ...i, readFlag: 1 }))
    unread.value = 0
  } catch (e) {
    // 静默
  }
}

function startPolling() {
  stopPolling()
  if (!userStore.isLoggedIn) return
  failCount = 0
  refreshCount()
  timer = setInterval(refreshCount, POLL_MS)
}

function stopPolling() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

function onVisibilityChange() {
  if (document.visibilityState === 'visible') {
    if (!timer) startPolling()
    else refreshCount()
  }
}

onMounted(() => {
  startPolling()
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onUnmounted(() => {
  stopPolling()
  document.removeEventListener('visibilitychange', onVisibilityChange)
})

// 登录 / 退出即时切换轮询状态
watch(
  () => userStore.isLoggedIn,
  (loggedIn) => {
    if (loggedIn) {
      startPolling()
    } else {
      stopPolling()
      unread.value = 0
      list.value = []
      visible.value = false
    }
  }
)

function relTime(t) {
  if (!t) return ''
  const d = new Date(String(t).replace(' ', 'T'))
  const diff = Date.now() - d.getTime()
  if (Number.isNaN(diff)) return ''
  if (diff < 60000) return '刚刚'
  if (diff < 3600000) return `${Math.floor(diff / 60000)} 分钟前`
  if (diff < 86400000) return `${Math.floor(diff / 3600000)} 小时前`
  const mm = String(d.getMonth() + 1).padStart(2, '0')
  const dd = String(d.getDate()).padStart(2, '0')
  return `${mm}-${dd}`
}
</script>

<style scoped>
.bell-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  margin-right: 12px;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: var(--text-3);
  cursor: pointer;
  transition: background var(--transition-fast), color var(--transition-fast);
  flex: none;
}

.bell-btn:hover {
  background: var(--brand-green-tint);
  color: var(--brand-green);
}

.noti-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border-1);
}

.noti-head-title {
  font-size: var(--fs-sm);
  font-weight: 700;
  color: var(--text-1);
}

.noti-tip {
  padding: 24px 0;
  text-align: center;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.noti-list {
  list-style: none;
  max-height: 320px;
  overflow-y: auto;
  margin: 0 -12px;
}

.noti-item {
  display: flex;
  gap: 8px;
  padding: 10px 12px;
  cursor: pointer;
  border-bottom: 1px solid var(--border-1);
  transition: background var(--transition-fast);
}

.noti-item:last-child {
  border-bottom: none;
}

.noti-item:hover {
  background: var(--brand-green-tint);
}

.noti-item.is-unread .noti-item-title {
  color: var(--text-1);
  font-weight: 600;
}

.noti-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  margin-top: 7px;
  flex: none;
  background: transparent;
}

.noti-dot.on {
  background: var(--el-color-danger);
}

.noti-body {
  min-width: 0;
  flex: 1;
}

.noti-item-title {
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 1.5;
}

.noti-item-content {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
  word-break: break-all;
}

.noti-item-time {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
</style>
