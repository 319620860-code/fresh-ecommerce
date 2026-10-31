<template>
  <el-container class="console-layout">
    <el-aside :width="isMobile ? '64px' : '220px'" class="console-aside">
      <div class="console-logo">
        <BrandLogo variant="light" :size="32" />
        <span class="console-role-badge">商家中心</span>
      </div>
      <el-menu
        ref="menuRef"
        :default-active="activeMenu"
        :collapse="isMobile"
        router
        class="console-menu"
      >
        <el-menu-item index="/merchant/dashboard">
          <el-icon><DataLine /></el-icon><span>经营概览</span>
        </el-menu-item>
        <el-sub-menu index="g-goods">
          <template #title>
            <el-icon><Goods /></el-icon><span>商品供应</span>
          </template>
          <el-menu-item index="/merchant/products">商品管理</el-menu-item>
          <el-menu-item index="/merchant/purchases">采购入库</el-menu-item>
          <el-menu-item index="/merchant/suppliers">供应商档案</el-menu-item>
        </el-sub-menu>
        <el-sub-menu index="g-order">
          <template #title>
            <el-icon><Van /></el-icon><span>订单履约</span>
          </template>
          <el-menu-item index="/merchant/orders">订单管理</el-menu-item>
          <el-menu-item index="/merchant/funds">资金中心</el-menu-item>
          <el-menu-item index="/merchant/cold-chain">冷链监控</el-menu-item>
          <el-menu-item index="/merchant/stock-alerts">库存预警</el-menu-item>
          <el-menu-item index="/merchant/sla-alerts">履约告警</el-menu-item>
          <el-menu-item index="/merchant/stock-logs">库存流水</el-menu-item>
        </el-sub-menu>
        <el-sub-menu index="g-marketing">
          <template #title>
            <el-icon><Promotion /></el-icon><span>营销运营</span>
          </template>
          <el-menu-item index="/merchant/marketing-templates">营销模板</el-menu-item>
          <el-menu-item index="/merchant/promo">店铺宣传页</el-menu-item>
          <el-menu-item index="/merchant/activity-recommend">活动推荐</el-menu-item>
          <el-menu-item index="/merchant/activity-mine">我的活动</el-menu-item>
          <el-menu-item index="/merchant/activity-mine?tab=blind-box">惜食盲盒</el-menu-item>
          <el-menu-item index="/merchant/reviews">评价管理</el-menu-item>
        </el-sub-menu>
        <el-sub-menu index="g-intel">
          <template #title>
            <el-icon><MagicStick /></el-icon><span>智能决策</span>
          </template>
          <el-menu-item index="/merchant/sales-forecast">销量预测</el-menu-item>
          <el-menu-item index="/merchant/dynamic-pricing">智能定价</el-menu-item>
        </el-sub-menu>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header class="console-header">
        <div class="console-title-wrap">
          <span class="console-title-bar"></span>
          <span class="console-title">{{ title }}</span>
          <span class="console-crumb">鲜达生鲜 / 商家中心</span>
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
        <!-- 审核状态守卫：店铺未通过平台审核 / 未入驻 / 状态校验失败时，用引导卡替换功能页 -->
        <div v-if="guardKind === 'PENDING' || guardKind === 'REJECTED' || guardKind === 'NONE'" class="audit-guard">
          <div class="audit-card">
            <div class="audit-badge" :class="isRejected ? 'is-rejected' : (isNone ? 'is-none' : 'is-pending')">
              {{ isRejected ? '未通过' : (isNone ? '未入驻' : '审核中') }}
            </div>
            <h2 class="audit-title">
              {{ isRejected ? '入驻申请未通过平台审核' : (isNone ? '您尚未提交商家入驻' : '店铺正在等待平台审核') }}
            </h2>
            <p class="audit-shop" v-if="shopAudit?.shopName">{{ isNone ? '账号：' : '店铺：' }}{{ shopAudit.shopName }}</p>
            <p class="audit-desc" v-if="isRejected && shopAudit?.auditRemark">驳回原因：{{ shopAudit.auditRemark }}</p>
            <p class="audit-desc" v-else-if="isNone">您的账号具备商家角色，但还没有提交店铺入驻申请。请先完成入驻，平台审核通过后即可使用商家中心。</p>
            <p class="audit-desc" v-else>您的入驻申请已提交，平台会尽快完成资质审核；审核通过前商家中心功能暂不可用。</p>
            <div class="audit-steps" v-if="!isNone">
              <div class="audit-step">
                <span class="step-no">1</span>
                <span>审核由平台管理员在「平台管理后台 → 商家审核」中完成</span>
              </div>
              <div class="audit-step">
                <span class="step-no">2</span>
                <span>演示环境：用管理员账号 <b>admin</b> 登录后台，在「商家审核」页一键通过</span>
              </div>
              <div class="audit-step">
                <span class="step-no">3</span>
                <span>通过后回到本页点击「刷新状态」，即可使用商家中心全部功能</span>
              </div>
            </div>
            <div class="audit-actions">
              <el-button v-if="!isNone" type="primary" :loading="statusLoading" @click="loadShopStatus">刷新状态</el-button>
              <el-button @click="$router.push('/home')">返回商城</el-button>
              <el-button text @click="logout">切换账号</el-button>
            </div>
          </div>
        </div>
        <div v-else-if="statusChecking" class="audit-guard">
          <div class="audit-card audit-loading">正在加载商家中心…</div>
        </div>
        <div v-else-if="guardKind === 'ERROR'" class="audit-guard">
          <div class="audit-card">
            <div class="audit-badge is-pending">校验中</div>
            <h2 class="audit-title">店铺状态校验失败</h2>
            <p class="audit-desc">未能获取到店铺审核状态（可能是网络波动或后端繁忙）。请稍后点击下方按钮重试，或返回商城。</p>
            <div class="audit-actions">
              <el-button type="primary" :loading="statusLoading" @click="loadShopStatus">重新校验</el-button>
              <el-button @click="$router.push('/home')">返回商城</el-button>
            </div>
          </div>
        </div>
        <router-view v-else />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { merchantShopStatus } from '@/api/merchant'
import BrandLogo from '@/components/BrandLogo.vue'
import NotificationBell from '@/components/NotificationBell.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

// 主内容区是内部滚动容器（height:100vh + overflow-y:auto），路由级 scrollBehavior 管不到；
// 切换菜单页时手动归零，避免上一页的滚动位置带到新页面
const mainRef = ref(null)
watch(
  () => route.path,
  () => {
    const el = mainRef.value?.$el || mainRef.value
    if (el) el.scrollTop = 0
  }
)

// 「惜食盲盒」菜单项深链到我的活动的盲盒页签，高亮键需带 query 才能对上菜单 index
const activeMenu = computed(() =>
  route.path === '/merchant/activity-mine' && route.query.tab === 'blind-box'
    ? '/merchant/activity-mine?tab=blind-box'
    : route.path
)
const title = computed(() => route.meta.title || '商家中心')

/* ---------- 审核状态守卫 ----------
 * 店铺审核通过前，后端所有商家接口都会拒绝；这里统一在布局层拦截，
 * 展示「如何完成审核」的指引，避免每个页面各自报错。
 * 状态分支：
 *   statusChecking=true → 查询中（暂不渲染子页，防报错闪现）
 *   guardKind=PENDING/REJECTED → 审核中/未通过引导卡
 *   guardKind=NONE → 角色是商家但无店铺记录，提示先提交入驻
 *   guardKind=ERROR → 状态接口失败，展示「重新校验」而非放行到原始报错
 *   guardKind='' → 已通过，正常渲染子页面
 */
const shopAudit = ref(undefined)
const statusLoading = ref(false)
const statusError = ref(false)
const statusChecking = computed(() => shopAudit.value === undefined)
const guardKind = computed(() => {
  if (statusError.value) return 'ERROR'
  if (!shopAudit.value) return '' // 查询中（undefined）
  const s = shopAudit.value.auditStatus
  if (s === 'APPROVED') return ''
  if (s === 'REJECTED') return 'REJECTED'
  if (s === 'NONE') return 'NONE'
  return 'PENDING'
})
const isRejected = computed(() => guardKind.value === 'REJECTED')
const isNone = computed(() => guardKind.value === 'NONE')
async function loadShopStatus() {
  statusLoading.value = true
  statusError.value = false
  try {
    const res = await merchantShopStatus()
    shopAudit.value = res.data
  } catch (e) {
    // 状态接口失败：不放行到子页面（否则会撞上后端原始报错），
    // 而是停在「重新校验」引导态
    statusError.value = true
    shopAudit.value = null
  } finally {
    statusLoading.value = false
  }
}
onMounted(loadShopStatus)

/* ---------- 菜单分层：分组 + 当前路由所在组自动展开 ---------- */
// EP 的路由切换不会自动展开子菜单，挂载时由 initMenu 展开一次；
// 之后跨组导航用暴露的 open(index) 命令式补齐，无需重挂载菜单
const menuRef = ref(null)
const GROUP_PREFIXES = {
  'g-goods': ['/merchant/products', '/merchant/purchases', '/merchant/suppliers'],
  'g-order': ['/merchant/orders', '/merchant/cold-chain', '/merchant/stock-alerts', '/merchant/stock-logs'],
  'g-marketing': ['/merchant/marketing-templates', '/merchant/activity-recommend', '/merchant/activity-mine', '/merchant/reviews'],
  'g-intel': ['/merchant/sales-forecast', '/merchant/dynamic-pricing']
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

/* —— 侧边栏：品牌深绿渐变 —— */
.console-aside {
  background: linear-gradient(180deg, var(--brand-green) 0%, var(--brand-green-deep) 55%, var(--brand-green-dark) 100%);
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
  /* 菜单项过多时侧栏内部滚动，保证每一项都可触达（不再被裁掉/空白） */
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

/* —— 子菜单：与主菜单形成清晰层级（高度对齐 44px + 子项缩进/弱化/选中指示条） —— */
/* 内联子菜单容器默认白底（Element Plus --el-menu-bg-color），必须透明化，否则深绿侧栏露出白框 */
.console-menu :deep(.el-menu--inline) {
  background: transparent;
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

/* —— 审核状态守卫：未通过审核时的入驻指引 —— */
.audit-guard {
  min-height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}
.audit-card {
  background: var(--bg-card);
  border: 1px solid var(--border-1);
  border-radius: var(--radius-lg, 12px);
  box-shadow: var(--shadow-card, 0 6px 24px rgba(16, 24, 20, 0.06));
  padding: 40px 48px;
  max-width: 560px;
  width: 100%;
  text-align: center;
}
.audit-badge {
  display: inline-block;
  font-size: var(--fs-xs);
  font-weight: 700;
  letter-spacing: 2px;
  padding: 4px 14px;
  border-radius: var(--radius-full);
  margin-bottom: 16px;
}
.audit-badge.is-pending {
  color: var(--el-color-warning);
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
}
.audit-badge.is-rejected {
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
  border: 1px solid var(--el-color-danger-light-5);
}
.audit-badge.is-none {
  color: var(--el-color-info);
  background: var(--el-color-info-light-9);
  border: 1px solid var(--el-color-info-light-5);
}
.audit-title {
  font-size: var(--fs-xl, 20px);
  font-weight: 700;
  color: var(--text-1);
  margin: 0 0 6px;
}
.audit-shop {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin: 0 0 6px;
}
.audit-desc {
  font-size: var(--fs-sm);
  color: var(--text-3, var(--text-2));
  margin: 0 0 22px;
  line-height: 1.7;
}
.audit-steps {
  text-align: left;
  background: var(--bg-page);
  border-radius: var(--radius-sm);
  padding: 16px 18px;
  margin-bottom: 24px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.audit-step {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 1.6;
}
.step-no {
  flex: none;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: var(--green-mid);
  color: var(--text-invert);
  font-size: var(--fs-xs);
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-top: 2px;
}
.audit-actions {
  display: flex;
  justify-content: center;
  gap: 8px;
}
.audit-loading {
  color: var(--text-3);
  font-size: var(--fs-sm);
}

/* —— 移动端：侧边栏折叠为图标栏（64px），子菜单浮层展开，保证内容区不被挤出视口 —— */
@media (max-width: 768px) {
  /* 折叠态由 :collapse 控制，EP 自动收起身宽；此处放开溢出让子菜单浮层可逃逸 */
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
    display: none; /* 移动端收起用户名区，保住头部不溢出 */
  }
  .console-main {
    padding: 12px;
  }
}
</style>
