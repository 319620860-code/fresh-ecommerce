<template>
  <el-container class="console-layout">
    <el-aside :width="isMobile ? '64px' : '220px'" class="console-aside">
      <div class="console-logo">
        <BrandLogo variant="light" :size="32" />
        <span class="console-role-badge">平台管理</span>
      </div>
      <el-menu
        ref="menuRef"
        :default-active="activeMenu"
        :collapse="isMobile"
        router
        class="console-menu"
      >
        <el-menu-item index="/admin/dashboard">
          <el-icon><DataLine /></el-icon><span>平台总览</span>
        </el-menu-item>
        <el-sub-menu index="g-user">
          <template #title>
            <el-icon><UserFilled /></el-icon><span>用户与商家</span>
          </template>
          <el-menu-item index="/admin/users">用户管理</el-menu-item>
          <el-menu-item index="/admin/merchants">商家审核</el-menu-item>
          <el-menu-item index="/admin/interventions">介入工单</el-menu-item>
        </el-sub-menu>
        <el-sub-menu index="g-ops">
          <template #title>
            <el-icon><Operation /></el-icon><span>运营与监控</span>
          </template>
          <el-menu-item index="/admin/delivery-zones">配送区域</el-menu-item>
          <el-menu-item index="/admin/stock-alerts">库存预警</el-menu-item>
          <el-menu-item index="/admin/image-audit">图片巡检</el-menu-item>
        </el-sub-menu>
        <el-sub-menu index="g-mkt">
          <template #title>
            <el-icon><Promotion /></el-icon><span>营销工具</span>
          </template>
          <el-menu-item index="/admin/coupons">优惠券</el-menu-item>
          <el-menu-item index="/admin/card-keys">卡密管理</el-menu-item>
        </el-sub-menu>
        <el-sub-menu index="g-fin">
          <template #title>
            <el-icon><TrendCharts /></el-icon><span>财务与数据</span>
          </template>
          <el-menu-item index="/admin/finance">资金与发票</el-menu-item>
          <el-menu-item index="/admin/analytics">数据分析</el-menu-item>
        </el-sub-menu>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header class="console-header">
        <div class="console-title-wrap">
          <span class="console-title-bar"></span>
          <span class="console-title">{{ title }}</span>
          <span class="console-crumb">鲜达生鲜 / 平台管理</span>
        </div>
        <div class="console-right">
          <NotificationBell />
          <span class="console-user">
            <span class="console-avatar">{{
              (userStore.userInfo?.nickname || userStore.userInfo?.username || 'U').charAt(0)
            }}</span>
            {{ userStore.userInfo?.nickname || userStore.userInfo?.username }}
          </span>
          <el-button text @click="$router.push('/home')">返回商城</el-button>
          <el-button type="primary" plain @click="logout">退出登录</el-button>
        </div>
      </el-header>
      <el-main ref="mainRef" class="console-main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import BrandLogo from '@/components/BrandLogo.vue'
import NotificationBell from '@/components/NotificationBell.vue'
import { useConsoleTableBars } from '@/composables/useConsoleTableBars'

// 控制台宽表统一补顶部横向拖动条，并让带分页器的表格内部滚动
useConsoleTableBars()

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

// 主内容区是内部滚动容器（height:100vh + overflow-y:auto），路由级 scrollBehavior 管不到；
// 切换菜单页时手动归零，避免上一页的滚动位置带到新页面（与商家中心一致）
const mainRef = ref(null)
watch(
  () => route.path,
  () => {
    const el = mainRef.value?.$el || mainRef.value
    if (el) el.scrollTop = 0
  }
)

const activeMenu = computed(() => route.path)
const title = computed(() => route.meta.title || '平台管理')

/* ---------- 菜单分层：分组 + 当前路由所在组自动展开 ---------- */
const menuRef = ref(null)
const GROUP_PREFIXES = {
  'g-user': ['/admin/users', '/admin/merchants', '/admin/interventions'],
  'g-ops': ['/admin/delivery-zones', '/admin/stock-alerts', '/admin/image-audit'],
  'g-mkt': ['/admin/coupons', '/admin/card-keys'],
  'g-fin': ['/admin/finance', '/admin/analytics']
}
const activeGroup = computed(() => {
  const p = route.path
  for (const [g, prefixes] of Object.entries(GROUP_PREFIXES)) {
    if (prefixes.some((pre) => p === pre || p.startsWith(pre + '/'))) return g
  }
  return ''
})
watch(activeGroup, (g) => {
  if (!g) return
  try {
    menuRef.value?.open(g)
  } catch (e) {
    // 菜单尚未注册完成时忽略，挂载时 EP 会自动展开
  }
})

/* ---------- 移动端：侧边栏折叠为图标栏（子菜单变浮层） ---------- */
const isMobile = ref(false)
let mq = null
function syncViewport() {
  isMobile.value = window.innerWidth <= 768
}
onMounted(() => {
  syncViewport()
  mq = window.matchMedia('(max-width: 768px)')
  mq.addEventListener('change', syncViewport)
})
onBeforeUnmount(() => {
  mq?.removeEventListener('change', syncViewport)
})

async function logout() {
  await userStore.logout()
  router.push('/login')
}
</script>

<style scoped>
.console-layout {
  /* 限高为视口：侧边栏/头部固定，仅主内容区内部滚动，避免整页被长内容撑长 */
  height: 100vh;
  overflow: hidden;
}

/* —— 侧边栏：品牌深绿渐变（管理端以墨绿沉淀权威感） —— */
.console-aside {
  /* 宽表会把侧栏当弹性项挤压，导致菜单文字被裁；侧栏宽度固定不参与收缩 */
  flex: none;
  background: linear-gradient(180deg, var(--el-color-primary-dark-2) 0%, var(--brand-green-deep) 50%, var(--brand-green-dark) 100%);
  color: var(--text-invert);
  position: relative;
  overflow: hidden;
}
.console-aside::after {
  content: "";
  position: absolute;
  left: -60px;
  bottom: -60px;
  width: 200px;
  height: 200px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.07), transparent 70%);
  pointer-events: none;
}

.console-logo {
  height: var(--header-h);
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  border-bottom: 1px solid var(--overlay-soft);
  position: relative;
  z-index: 1;
}

.console-role-badge {
  font-size: var(--fs-xs);
  font-weight: 600;
  letter-spacing: 1px;
  color: var(--mint-border);
  border: 1px solid rgba(167, 227, 192, 0.4);
  border-radius: var(--radius-full);
  padding: 1px 10px;
  white-space: nowrap;
}

.console-menu {
  border-right: none;
  background: transparent;
  padding: 8px;
  position: relative;
  z-index: 1;
  /* 菜单项过多时侧栏内部滚动，保证每一项都可触达（与商家中心一致） */
  max-height: calc(100vh - var(--header-h));
  overflow-y: auto;
  overscroll-behavior: contain;
}
.console-menu::-webkit-scrollbar {
  width: 6px;
}
.console-menu::-webkit-scrollbar-thumb {
  background: rgba(255, 255, 255, 0.22);
  border-radius: 3px;
}
.console-menu::-webkit-scrollbar-track {
  background: transparent;
}
/* 子菜单内联容器默认白底（Element Plus --el-menu-bg-color），必须透明化，否则深绿侧栏露出白框 */
.console-menu :deep(.el-menu--inline) {
  background: transparent;
}
.console-menu :deep(.el-menu-item) {
  color: rgba(255, 255, 255, 0.78);
  border-radius: var(--radius-sm);
  margin-bottom: 2px;
  height: 44px;
}
.console-menu :deep(.el-menu-item:hover) {
  background: rgba(255, 255, 255, 0.1);
  color: var(--text-invert);
}
.console-menu :deep(.el-menu-item.is-active) {
  color: var(--text-invert);
  font-weight: 600;
  background: linear-gradient(90deg, var(--green-mid), var(--brand-green));
  box-shadow: var(--shadow-brand);
}
.console-menu :deep(.el-sub-menu__title) {
  height: 44px;
  line-height: 44px;
  color: rgba(255, 255, 255, 0.82);
  border-radius: var(--radius-sm);
  margin-bottom: 2px;
  font-size: var(--fs-base);
}
.console-menu :deep(.el-sub-menu__title:hover) {
  background: rgba(255, 255, 255, 0.1);
  color: var(--text-invert);
}
.console-menu :deep(.el-sub-menu .el-menu-item) {
  height: 40px;
  line-height: 40px;
  min-width: auto;
  font-size: var(--fs-sm);
  color: rgba(255, 255, 255, 0.66);
  padding-left: 46px !important;
  margin: 1px 0;
  position: relative;
}
.console-menu :deep(.el-sub-menu .el-menu-item:hover) {
  color: var(--text-invert);
  background: rgba(255, 255, 255, 0.08);
}
.console-menu :deep(.el-sub-menu .el-menu-item.is-active) {
  color: var(--text-invert);
  font-weight: 600;
  background: var(--overlay-soft);
}
.console-menu :deep(.el-sub-menu .el-menu-item.is-active)::before {
  content: "";
  position: absolute;
  left: 26px;
  top: 50%;
  transform: translateY(-50%);
  width: 4px;
  height: 16px;
  border-radius: 2px;
  background: var(--mint-border);
}

/* —— 头部 —— */
.console-header {
  background: var(--bg-card);
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--border-1);
  box-shadow: var(--shadow-sm);
  padding: 0 24px;
  height: var(--header-h);
}

.console-title-wrap {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.console-title-bar {
  width: 4px;
  height: 20px;
  border-radius: 2px;
  background: linear-gradient(180deg, var(--green-mid), var(--el-color-primary-dark-2));
  flex: none;
}

.console-title {
  font-size: var(--fs-lg);
  font-weight: 700;
  color: var(--text-1);
  white-space: nowrap;
}

.console-crumb {
  font-size: var(--fs-xs);
  color: var(--text-4);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.console-right {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-shrink: 0;
}

.console-user {
  font-size: var(--fs-base);
  color: var(--text-2);
  white-space: nowrap;
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.console-avatar {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: linear-gradient(135deg, var(--green-mid), var(--brand-green-deep));
  color: var(--text-invert);
  font-size: var(--fs-sm);
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
}

.console-main {
  background: var(--bg-page);
  padding: 20px;
  /* 主内容区独立滚动：撑满剩余高度，内部溢出时滚动 */
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

/* —— 移动端：侧边栏折叠为图标栏（64px），子菜单浮层展开 —— */
@media (max-width: 768px) {
  .console-aside {
    overflow: visible;
    width: 64px;
  }
  .console-aside::after {
    display: none;
  }
  .console-logo {
    flex-direction: column;
    justify-content: center;
    padding: 0 6px;
    gap: 4px;
  }
  .console-role-badge {
    display: none;
  }
  .console-crumb {
    display: none;
  }
  .console-right {
    gap: 8px;
  }
  .console-user {
    display: none;
  }
  .console-main {
    padding: 12px;
  }
}
</style>
