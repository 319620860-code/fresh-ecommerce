<template>
  <div class="user-layout">
    <!-- 顶部导航 -->
    <el-header class="layout-header" :class="{ 'is-scrolled': scrolled }">
      <div class="header-inner">
        <div class="logo" @click="$router.push('/home')">
          <BrandLogo :size="32" />
        </div>

        <el-menu
          mode="horizontal"
          :default-active="activeMenu"
          :ellipsis="false"
          router
          class="header-menu"
        >
          <el-menu-item index="/home">
            <el-icon><HomeFilled /></el-icon><span>首页</span>
          </el-menu-item>
          <!-- 一级「活动」：聚合页内含场次时间轴与频道区（秒杀/预售/节气专场/惜食盲盒）。
               节气专场不再单列一级——它是活动域的子会场，与父级并列会让用户判断不出主入口。 -->
          <el-menu-item index="/promotion?type=seckill">
            <el-icon><Timer /></el-icon><span>活动</span>
          </el-menu-item>
          <el-menu-item index="/products">
            <el-icon><Goods /></el-icon><span>全部商品</span>
          </el-menu-item>
          <!-- 惜食盲盒不再单列一级：它是活动域的子会场，入口统一在「活动」聚合页频道区与页脚 -->
          <el-menu-item index="/cart">
            <el-icon><ShoppingTrolley /></el-icon><span>购物车</span>
          </el-menu-item>
          <el-menu-item index="/orders">
            <el-icon><List /></el-icon><span>我的订单</span>
          </el-menu-item>
        </el-menu>

        <div class="header-search">
          <el-input
            v-model="searchKeyword"
            placeholder="搜索生鲜好物"
            size="default"
            clearable
            class="search-input"
            @keyup.enter="onSearch"
          >
            <template #prefix
              ><el-icon><Search /></el-icon
            ></template>
          </el-input>
          <el-button type="primary" round @click="onSearch">搜索</el-button>
        </div>

        <div class="header-right">
          <!-- D6 银发适配：大字版切换，html.large-font 放大全局基准字号，localStorage 持久化 -->
          <el-tooltip content="放大全站文字，方便长辈浏览" placement="bottom">
            <button
              class="font-toggle"
              :class="{ active: largeFont }"
              :aria-pressed="largeFont"
              @click="toggleLargeFont"
            >
              {{ largeFont ? '大字' : '标准' }}
            </button>
          </el-tooltip>
          <template v-if="userStore.isLoggedIn">
            <NotificationBell />
            <el-dropdown @command="handleCommand">
              <span class="user-entry">
                <el-avatar :size="32" :src="userStore.userInfo?.avatar">
                  {{ (userStore.userInfo?.nickname || 'U').charAt(0) }}
                </el-avatar>
                <span class="nickname">{{ userStore.userInfo?.nickname }}</span>
                <el-icon><ArrowDown /></el-icon>
              </span>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="profile">个人中心</el-dropdown-item>
                  <el-dropdown-item v-if="userStore.role === 'MERCHANT'" command="merchant"
                    >商家中心</el-dropdown-item
                  >
                  <el-dropdown-item v-if="userStore.role === 'ADMIN'" command="admin"
                    >管理后台</el-dropdown-item
                  >
                  <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
          <template v-else>
            <el-button type="primary" round @click="$router.push('/login')">登录 / 注册</el-button>
          </template>
        </div>
      </div>
    </el-header>

    <!-- 分类快捷导航（一级入口；首页自带金刚区，避免同一页出现两条同样的品类导航） -->
    <div class="category-bar" v-if="route.path !== '/home' && route.path !== '/'">
      <div class="category-bar-inner">
        <span class="category-bar-label">生鲜分类</span>
        <router-link
          v-for="cat in navCategories"
          :key="cat.id"
          :to="{ path: '/products', query: { categoryId: cat.id } }"
          class="category-link"
          :class="{ active: isCatActive(cat) }"
        >
          <span class="cat-icon">{{ cat.icon }}</span
          >{{ cat.name }}
        </router-link>
      </div>
    </div>

    <!-- 主内容区 -->
    <el-main class="layout-main">
      <router-view />
    </el-main>

    <!-- 底部 -->
    <el-footer class="layout-footer">
      <div class="footer-inner">
        <div class="footer-brand">
          <BrandLogo variant="light" :size="46" stacked slogan />
          <p class="footer-desc">
            鲜达生鲜 —— 专注产地直采与全程冷链的生鲜电商平台。<br />
            从产地到餐桌，新鲜不隔夜，半小时达履约保障，超时按规则补偿。
          </p>
        </div>
        <div class="footer-cols">
          <div class="footer-col" v-for="col in footerCols" :key="col.title">
            <h2>{{ col.title }}</h2>
            <router-link
              v-for="item in col.items"
              :key="item.label"
              :to="item.to"
              class="footer-link"
              @click="onFooterLinkClick(item, $event)"
              >{{ item.label }}</router-link
            >
          </div>
        </div>
      </div>
      <div class="footer-bottom">
        <p>© {{ currentYear }} 鲜达生鲜</p>
        <p class="footer-bottom-sub">时效配送 · 冷链直达 · 新鲜度分级 · 临期折扣提醒</p>
        <!-- 主体信息逐项判定：占位/空值整项不渲染，填了真值自动出现 -->
        <p v-if="complianceItems.length" class="footer-compliance">{{ complianceItems.join(' · ') }}</p>
      </div>
    </el-footer>

    <!-- 移动端底部标签栏（≤760px 显示，替代被折叠的顶部菜单） -->
    <nav class="mobile-tabbar" aria-label="移动端主导航">
      <button class="mt-item" :class="{ active: isTabActive('/home') }" @click="$router.push('/home')">
        <el-icon :size="20"><HomeFilled /></el-icon>
        <span>首页</span>
      </button>
      <button class="mt-item" :class="{ active: isTabActive('/products') }" @click="$router.push('/products')">
        <el-icon :size="20"><Goods /></el-icon>
        <span>分类</span>
      </button>
      <button class="mt-item" :class="{ active: isTabActive('/promotion') }" @click="$router.push('/promotion?type=seckill')">
        <el-icon :size="20"><Timer /></el-icon>
        <span>活动</span>
      </button>
      <button class="mt-item" :class="{ active: isTabActive('/cart') }" @click="$router.push('/cart')">
        <el-icon :size="20"><ShoppingTrolley /></el-icon>
        <span>购物车</span>
      </button>
      <button class="mt-item" :class="{ active: isTabActive('/profile') }" @click="$router.push('/profile')">
        <el-icon :size="20"><User /></el-icon>
        <span>我的</span>
      </button>
    </nav>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { categoryTree } from '@/api/category'
import BrandLogo from '@/components/BrandLogo.vue'
import NotificationBell from '@/components/NotificationBell.vue'
import { COMPLIANCE, isFilled } from '@/config/siteInfo'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/** 版权年份取当前年：构建/访问时自动跟随系统年份，不写死 */
const currentYear = new Date().getFullYear()

/** 主体信息：只有填了真值的字段才出现，标签前缀随字段一起省略 */
const complianceItems = computed(() => {
  const items = []
  if (isFilled(COMPLIANCE.company)) items.push(String(COMPLIANCE.company).trim())
  if (isFilled(COMPLIANCE.licenseNo)) items.push(`营业执照 ${COMPLIANCE.licenseNo}`)
  if (isFilled(COMPLIANCE.foodLicenseNo)) items.push(`食品经营许可证 ${COMPLIANCE.foodLicenseNo}`)
  if (isFilled(COMPLIANCE.address)) items.push(String(COMPLIANCE.address).trim())
  if (isFilled(COMPLIANCE.phone)) items.push(`客服电话 ${COMPLIANCE.phone}`)
  if (isFilled(COMPLIANCE.icp)) items.push(String(COMPLIANCE.icp).trim())
  return items
})

// ===== D6 银发适配：大字版 =====
const largeFont = ref(localStorage.getItem('fresh-large-font') === '1')

function applyLargeFont(on) {
  document.documentElement.classList.toggle('large-font', on)
}

function toggleLargeFont() {
  largeFont.value = !largeFont.value
  localStorage.setItem('fresh-large-font', largeFont.value ? '1' : '0')
  applyLargeFont(largeFont.value)
}

applyLargeFont(largeFont.value)

// 聚合页按入口类型高亮对应菜单（/promotion?type=seckill / ?type=presale）
const activeMenu = computed(() => {
  if (route.path === '/promotion') {
    return route.query.type === 'presale' ? '/promotion?type=presale' : '/promotion?type=seckill'
  }
  // 节气专场是「活动」下的子会场：一级导航已收敛，停在专场页时仍要认领到「活动」，
  // 否则该页在导航上没有任何高亮，用户不知道自己从哪进来
  if (route.path === '/solar-term') return '/promotion?type=seckill'
  return route.path
})

// 头部滚动阴影（提升层级感）
const scrolled = ref(false)
function onScroll() {
  scrolled.value = window.scrollY > 8
}
onMounted(() => window.addEventListener('scroll', onScroll, { passive: true }))
onUnmounted(() => window.removeEventListener('scroll', onScroll))

// 底部标签栏激活判定（详情页归属到对应的一级入口）
function isTabActive(prefix) {
  if (prefix === '/home') return route.path === '/home' || route.path === '/'
  if (prefix === '/products') return route.path.startsWith('/products') || route.path.startsWith('/product/')
  // 节气专场是活动域的子会场（一级导航已收敛到「活动」），停在专场页时该 tab 仍算激活，
  // 否则移动端会出现「五个 tab 全不高亮」的悬空态
  if (prefix === '/promotion') return route.path.startsWith('/promotion') || route.path === '/solar-term'
  return route.path.startsWith(prefix)
}

// 头部搜索
const searchKeyword = ref('')
function onSearch() {
  router.push({ path: '/products', query: { keyword: searchKeyword.value || undefined } })
}

// 分类快捷导航（一级分类）
const navCategories = ref([])

/** 顶部一级高亮：当前选中即该一级，或选中其任一子类 */
function isCatActive(cat) {
  const id = Number(route.query.categoryId)
  if (!id) return false
  return cat.id === id || (cat.children || []).some((ch) => ch.id === id)
}
onMounted(async () => {
  try {
    const res = await categoryTree()
    navCategories.value = res.data || []
  } catch (e) {
    // 分类加载失败不影响页面其他部分
  }
})

// 页脚栏目
const footerCols = [
  {
    title: '特色服务',
    items: [
      { label: '限时秒杀', to: '/promotion?type=seckill' },
      { label: '节气专场', to: '/solar-term' },
      { label: '产地预售', to: '/promotion?type=presale' },
      { label: '惜食盲盒', to: '/blind-box' }
    ]
  },
  {
    title: '购物指南',
    items: [
      { label: '购物车', to: '/cart' },
      { label: '个人中心', to: '/profile' },
      { label: '我的订单', to: '/orders' },
      { label: '临期折扣', to: '/products?discount=true' }
    ]
  },
  {
    title: '关于平台',
    items: [
      { label: '商家入驻', to: '/login?tab=register&role=MERCHANT' },
      { label: '新鲜度分级', to: '/products?freshnessLevel=FRESH' },
      { label: '冰鲜专区', to: '/products?freshnessLevel=COLD' },
      { label: '冷冻专区', to: '/products?freshnessLevel=FROZEN' }
    ]
  }
]

async function handleCommand(command) {
  if (command === 'logout') {
    await ElMessageBox.confirm('确认退出登录？', '提示', {
      type: 'warning',
      confirmButtonText: '退出',
      cancelButtonText: '取消'
    })
    await userStore.logout()
    router.push('/login')
  } else if (command === 'profile') {
    router.push('/profile')
  } else if (command === 'merchant') {
    router.push('/merchant/dashboard')
  } else if (command === 'admin') {
    router.push('/admin/dashboard')
  }
}

// 页脚链接点击拦截：已登录用户点「商家入驻」需先退出当前账号再重新注册商家身份
function onFooterLinkClick(item, event) {
  if (item.label === '商家入驻' && userStore.isLoggedIn) {
    event.preventDefault()
    ElMessageBox.confirm(
      '当前账号将退出登录，商家身份需要重新注册。确认后将退出登录并前往商家注册页。',
      '商家入驻提示',
      {
        type: 'warning',
        confirmButtonText: '确认退出并注册',
        cancelButtonText: '取消'
      }
    )
      .then(async () => {
        await userStore.logout()
        router.push('/login?tab=register&role=MERCHANT')
      })
      .catch(() => {})
  }
}
</script>

<style scoped>
.user-layout {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.layout-header {
  background: #fffffff5;
  -webkit-backdrop-filter: blur(8px);
  backdrop-filter: blur(8px);
  border-bottom: 1px solid var(--border-1);
  padding: 0 24px;
  position: sticky;
  top: 0;
  z-index: 100;
  transition: box-shadow var(--transition-base);
}

.layout-header.is-scrolled {
  box-shadow: var(--shadow-md);
}

.header-inner {
  max-width: 1200px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  height: 100%;
}

.logo {
  display: flex;
  align-items: center;
  cursor: pointer;
  margin-right: 20px;
  flex: none;
}

.header-menu {
  flex: 1 0 auto;
  border-bottom: none;
  background: transparent;
}
.header-menu :deep(.el-menu-item) {
  white-space: nowrap;
  padding: 0 9px;
}
.header-search {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-left: 12px;
  flex: 0 1 auto;
  min-width: 0;
}

.search-input {
  width: 136px;
}
.header-search :deep(.el-button) {
  padding: 8px 13px;
}

/* 窄屏适配：压缩菜单项与搜索框，保证 6 个菜单项在 1081~1280 视口也完整放下（预算约 1020px < 最小容器 1071px） */
@media (max-width: 1280px) {
  .search-input {
    width: 120px;
  }
  .header-menu :deep(.el-menu-item) {
    padding: 0 8px;
  }
  .header-menu :deep(.el-menu-item .el-icon) {
    display: none;
  }
}

@media (max-width: 1080px) {
  .search-input {
    width: 110px;
  }
}

.category-bar {
  background: var(--brand-green-tint);
  border-bottom: 1px solid var(--el-color-primary-light-7);
}

.category-bar-inner {
  max-width: 1200px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 0 24px;
  height: 44px;
  overflow-x: auto;
}

.category-bar-label {
  flex: none;
  font-size: var(--fs-xs);
  font-weight: 600;
  letter-spacing: 1px;
  color: var(--brand-green-deep);
  background: var(--bg-card);
  border: 1px solid var(--el-color-primary-light-7);
  border-radius: var(--radius-full);
  padding: 3px 12px;
  margin-right: 8px;
  white-space: nowrap;
}

.category-link {
  font-size: var(--fs-sm);
  color: var(--text-2);
  padding: 4px 10px;
  min-height: 32px; /* 品类快捷入口是高频点击：文本高仅 25px 时热区不足，补足到 32px */
  display: inline-flex;
  align-items: center;
  border-radius: 14px;
  white-space: nowrap;
  transition: all var(--transition-fast);
}

.category-link:hover {
  color: var(--brand-green);
  background: var(--bg-card);
  box-shadow: var(--shadow-sm);
}

.category-link.active {
  color: var(--brand-green-deep);
  background: var(--bg-card);
  font-weight: 700;
  box-shadow: var(--shadow-sm);
}

.cat-icon {
  margin-right: 2px;
}

.header-right {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  margin-left: 24px;
  padding-left: 20px;
  border-left: 1px solid var(--border-1);
}

.user-entry {
  display: flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

/* D6 大字版切换按钮 */
.font-toggle {
  border: 1px solid var(--border-2, #d8dde2);
  background: transparent;
  color: var(--text-2);
  border-radius: var(--radius-full);
  padding: 3px 12px;
  min-height: 28px;
  font-size: var(--fs-sm);
  cursor: pointer;
  line-height: 1.5;
  transition: all 0.15s;
}
.font-toggle:hover {
  border-color: var(--brand-green);
  color: var(--brand-green);
}
.font-toggle.active {
  background: var(--brand-green);
  border-color: var(--brand-green);
  color: #fff;
}

/* D6 大字版 header 策略（2026-10-30 定稿）：
   header 整体保持与标准版完全一致的渲染尺寸——
   大字模式下 index.css 对 body zoom 1.25，这里用 zoom 0.8（=1/1.25）反向补偿，
   字阶、间距、布局随之逐像素归位：搜索框、菜单、用户区与标准版行为完全一致，
   大字放大只作用于 header 以下的正文内容。
   注意：index.css 还对 .el-button/.el-input__inner 直接 zoom 1.25，
   不归一会叠在补偿之上（1.25×0.8×1.25=1.25）复现「搜索按钮压住大字切换」的
   旧破版（走查 1440/1280 视口实测过），故 header 内一律置 1。 */
html.large-font .layout-header {
  zoom: 0.8;
}
html.large-font .layout-header :deep(.el-button),
html.large-font .layout-header :deep(.el-input__inner),
html.large-font .font-toggle {
  zoom: 1;
}

.nickname {
  font-size: var(--fs-base);
  color: var(--text-2);
  white-space: nowrap;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.layout-main {
  flex: 1;
  padding: 0;
  /* CLS 修复：.user-layout 用的是 min-height: 100vh，min-height 在 flexbox 里
     不构成确定高度，flex-grow 分不到这部分空间——loading 态 main 实测只有 81px，
     footer 紧贴 header 下方（y≈141）进入视口，数据到达后被推到 y≈2848，
     单次位移 2707px，即 CLS 0.8810 的来源。
     显式给 main 兜底高度，让 footer 初始就落在视口下方，位移移出视口即不计入 CLS。 */
  min-height: calc(100vh - 60px);
}

/* ===== 页脚：品牌深绿渐变 ===== */
.layout-footer {
  /* el-footer 默认 60px 固定高，会把多列页脚内容裁掉，这里改为自适应 */
  height: auto;
  background: linear-gradient(160deg, var(--brand-green) 0%, var(--brand-green-deep) 55%, var(--brand-green-dark) 100%);
  color: #ffffffd1;
  font-size: var(--fs-sm);
  line-height: 1.8;
  padding: 0;
  position: relative;
  overflow: hidden;
}

/* 页角装饰：淡淡的叶形光斑 */
.layout-footer::after {
  content: "";
  position: absolute;
  right: -60px;
  bottom: -80px;
  width: 240px;
  height: 240px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.08), transparent 70%);
  pointer-events: none;
}

.footer-inner {
  max-width: 1200px;
  margin: 0 auto;
  padding: 36px 24px 28px;
  display: flex;
  gap: 48px;
  flex-wrap: wrap;
}

.footer-brand {
  flex: 1 1 280px;
  min-width: 240px;
}

.footer-desc {
  margin-top: 16px;
  font-size: var(--fs-sm);
  color: #ffffff9e;
  line-height: 1.9;
}

.footer-cols {
  display: flex;
  gap: 48px;
  flex-wrap: wrap;
}

.footer-col {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 96px;
}

.footer-col h2 {
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--text-invert);
  margin-bottom: 4px;
  letter-spacing: 1px;
}

.footer-link {
  color: rgba(255, 255, 255, 0.68);
  font-size: var(--fs-sm);
  width: fit-content;
  transition: color var(--transition-fast);
}

.footer-link:hover {
  color: var(--text-invert);
}

.footer-bottom {
  border-top: 1px solid var(--overlay-soft);
  text-align: center;
  padding: 16px;
  font-size: var(--fs-xs);
  color: var(--overlay-strong);
}

.footer-bottom-sub {
  color: rgba(255, 255, 255, 0.4);
  letter-spacing: 1px;
}

.footer-compliance {
  margin-top: 6px;
  line-height: 1.8;
  color: rgba(255, 255, 255, 0.32);
}

/* ============================================================
   移动端底部标签栏（桌面隐藏）
   ============================================================ */
.mobile-tabbar {
  display: none;
}

@media (max-width: 900px) {
  /* 头部：隐藏搜索框，导航可横向滑动，昵称省略 */
  .header-inner {
    gap: 8px;
    padding: 0 12px;
  }
  .logo {
    margin-right: 8px;
  }
  .header-search {
    display: none;
  }
  .header-menu {
    overflow-x: auto;
    overflow-y: hidden;
    scrollbar-width: none;
  }
  .header-menu::-webkit-scrollbar {
    display: none;
  }
  .header-menu :deep(.el-menu-item) {
    padding: 0 10px;
    font-size: var(--fs-sm);
  }
  .header-menu :deep(.el-menu-item .el-icon) {
    display: none;
  }
  .header-right :deep(.nickname) {
    display: none;
  }
  .category-bar-inner {
    overflow-x: auto;
    flex-wrap: nowrap;
    scrollbar-width: none;
  }
  .category-bar-inner::-webkit-scrollbar {
    display: none;
  }
  .category-link {
    white-space: nowrap;
  }
}

@media (max-width: 760px) {
  /* 顶部菜单让位给底部标签栏（保留品牌与账户入口） */
  .header-menu {
    display: none;
  }
  .layout-header {
    height: 56px;
  }
  .mobile-tabbar {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    z-index: 1200;
    display: flex;
    align-items: stretch;
    height: 58px;
    padding-bottom: env(safe-area-inset-bottom, 0);
    background: #fffffff5;
    -webkit-backdrop-filter: saturate(180%) blur(12px);
    backdrop-filter: saturate(180%) blur(12px);
    border-top: 1px solid var(--border-1);
    box-shadow: 0 -4px 16px #1018140f;
  }
  .mt-item {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 3px;
    border: none;
    background: none;
    padding: 0;
    color: var(--text-3);
    font-size: 12px;
    font-family: inherit;
    cursor: pointer;
    transition: color var(--transition-fast);
    -webkit-tap-highlight-color: transparent;
  }
  .mt-item.active {
    color: var(--brand-green);
    font-weight: 600;
  }
  .mt-item.active .el-icon {
    transform: translateY(-1px);
  }
  /* 避免内容被底部栏遮挡 */
  .layout-footer {
    margin-bottom: 58px;
  }
  /* 375px 等窄屏：收紧头部辅助控件，保证品牌名完整 */
  .logo {
    margin-right: 4px;
  }
  .font-toggle {
    padding: 3px 8px;
    font-size: var(--fs-xs);
  }
  .header-right {
    margin-left: 8px;
    padding-left: 8px;
  }
}
</style>
