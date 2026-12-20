import { createRouter, createWebHistory } from 'vue-router'
import { reactive } from 'vue'
import { SITE_NAME, SITE_TITLE_SUFFIX } from '@/config/siteInfo'

/**
 * 路由规划：
 * - /login            登录 / 注册（免登录）
 * - /                 用户端布局（首页、商品、购物车、订单等，随模块逐步扩充）
 * - /merchant/*       商家管理端（后续迭代）
 * - /admin/*          平台管理端（后续迭代）
 */
const routes = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/Login.vue'),
    meta: { title: '登录 / 注册' }
  },
  {
    // 骑手端上报页：无账号体系，靠订单级 HMAC 令牌进入，不套商城布局、不参与登录守卫
    path: '/delivery-report',
    name: 'DeliveryReport',
    component: () => import('@/views/DeliveryReport.vue'),
    meta: { title: '骑手配送上报', publicRole: true }
  },
  {
    // 骑手工作台：账号制（role=RIDER），页面内自带登录，不套商城布局与消费者守卫
    path: '/rider',
    name: 'RiderWorkbench',
    component: () => import('@/views/rider/Workbench.vue'),
    meta: { title: '骑手工作台' }
  },
  {
    path: '/',
    component: () => import('@/layouts/UserLayout.vue'),
    redirect: '/home',
    children: [
      {
        path: 'home',
        name: 'Home',
        component: () => import('@/views/Home.vue'),
        meta: { title: '首页' }
      },
      {
        path: 'profile',
        name: 'Profile',
        component: () => import('@/views/Profile.vue'),
        meta: { title: '个人中心' }
      },
      {
        path: 'products',
        name: 'ProductList',
        component: () => import('@/views/ProductList.vue'),
        meta: { title: '商品列表' }
      },
      {
        path: 'product/:id',
        name: 'ProductDetail',
        component: () => import('@/views/ProductDetail.vue'),
        meta: { title: '商品详情' }
      },
      {
        path: 'promotion',
        name: 'Promotions',
        component: () => import('@/views/Promotions.vue'),
        // 一级导航名：活动（内含秒杀/预售两种形态 + 节气专场、惜食盲盒两个会场入口）
        meta: { title: '活动' }
      },
      {
        // 节气秒杀专场：只收商家采纳「节气推荐」生成的场次（活动行带 source=solar-term）
        path: 'solar-term',
        name: 'SolarTermSeckill',
        component: () => import('@/views/SolarTermSeckill.vue'),
        meta: { title: '节气秒杀专场' }
      },
      {
        path: 'brand-hall',
        name: 'BrandHall',
        component: () => import('@/views/BrandHall.vue'),
        meta: { title: '品牌馆' }
      },
      {
        // 线上历史坏链兼容：/promo/?shop=xxx → 品牌馆；有 shop 时原样透传
        path: 'promo',
        redirect: (to) => ({
          path: '/brand-hall',
          query: to.query.shop ? { shop: to.query.shop } : {}
        })
      },
      {
        // 旧入口：限时秒杀 → 聚合页（默认选中进行中的场次）
        path: 'seckill',
        redirect: '/promotion?type=seckill'
      },
      {
        // 旧入口：产地预售 → 聚合页（默认选中未来的场次）
        path: 'presale',
        redirect: '/promotion?type=presale'
      },
      {
        path: 'cart',
        name: 'Cart',
        component: () => import('@/views/Cart.vue'),
        meta: { title: '购物车' }
      },
      {
        path: 'order/confirm',
        name: 'OrderConfirm',
        component: () => import('@/views/OrderConfirm.vue'),
        meta: { title: '确认订单' }
      },
      {
        path: 'orders',
        name: 'OrderList',
        component: () => import('@/views/OrderList.vue'),
        meta: { title: '我的订单' }
      },
      {
        path: 'order/:orderNo',
        name: 'OrderDetail',
        component: () => import('@/views/OrderDetail.vue'),
        meta: { title: '订单详情' }
      },
      {
        path: 'compare',
        name: 'Compare',
        component: () => import('@/views/Compare.vue'),
        meta: { title: '参数对比' }
      },
      {
        path: 'scan',
        name: 'Scan',
        component: () => import('@/views/Scan.vue'),
        meta: { title: '扫码购' }
      },
      {
        path: 'blind-box',
        name: 'BlindBox',
        component: () => import('@/views/BlindBox.vue'),
        meta: { title: '惜食盲盒' }
      },
      {
        path: 'invoices',
        name: 'InvoiceList',
        component: () => import('@/views/InvoiceList.vue'),
        meta: { title: '我的发票' }
      }
    ]
  },

  // 商家管理端（仅 MERCHANT 角色可进入）
  {
    path: '/merchant',
    component: () => import('@/layouts/MerchantLayout.vue'),
    redirect: '/merchant/dashboard',
    meta: { role: 'MERCHANT' },
    children: [
      {
        path: 'dashboard',
        name: 'MerchantDashboard',
        component: () => import('@/views/merchant/Dashboard.vue'),
        meta: { role: 'MERCHANT', title: '经营概览' }
      },
      {
        path: 'shop',
        name: 'MerchantShopProfile',
        component: () => import('@/views/merchant/ShopProfile.vue'),
        meta: { role: 'MERCHANT', title: '店铺资料' }
      },
      {
        path: 'products',
        name: 'MerchantProducts',
        component: () => import('@/views/merchant/Products.vue'),
        meta: { role: 'MERCHANT', title: '商品管理' }
      },
      {
        path: 'marketing-templates',
        name: 'MerchantMarketingTemplates',
        component: () => import('@/views/merchant/MarketingTemplates.vue'),
        meta: { role: 'MERCHANT', title: '营销模板' }
      },
      {
        path: 'promo',
        name: 'MerchantPromo',
        component: () => import('@/views/merchant/MerchantPromo.vue'),
        meta: { role: 'MERCHANT', title: '店铺宣传页' }
      },
      {
        path: 'orders',
        name: 'MerchantOrders',
        component: () => import('@/views/merchant/Orders.vue'),
        meta: { role: 'MERCHANT', title: '订单管理' }
      },
      {
        path: 'funds',
        name: 'MerchantFunds',
        component: () => import('@/views/merchant/Funds.vue'),
        meta: { role: 'MERCHANT', title: '资金中心' }
      },
      {
        path: 'cold-chain',
        name: 'MerchantColdChain',
        component: () => import('@/views/merchant/ColdChain.vue'),
        meta: { role: 'MERCHANT', title: '冷链监控' }
      },
      {
        path: 'stock-alerts',
        name: 'MerchantStockAlerts',
        component: () => import('@/views/merchant/StockAlerts.vue'),
        meta: { role: 'MERCHANT', title: '库存预警' }
      },
      {
        path: 'sla-alerts',
        name: 'MerchantSlaAlerts',
        component: () => import('@/views/merchant/SlaAlerts.vue'),
        meta: { role: 'MERCHANT', title: '履约告警' }
      },
      {
        path: 'sales-forecast',
        name: 'MerchantSalesForecast',
        component: () => import('@/views/merchant/SalesForecast.vue'),
        meta: { role: 'MERCHANT', title: '销量预测' }
      },
      {
        path: 'dynamic-pricing',
        name: 'MerchantDynamicPricing',
        component: () => import('@/views/merchant/DynamicPricing.vue'),
        meta: { role: 'MERCHANT', title: '智能定价' }
      },
      {
        path: 'activity-recommend',
        name: 'MerchantActivityRecommend',
        component: () => import('@/views/merchant/ActivityRecommend.vue'),
        meta: { role: 'MERCHANT', title: '活动推荐' }
      },
      {
        path: 'activity-recommend/detail',
        name: 'MerchantActivityRecommendDetail',
        component: () => import('@/views/merchant/ActivityRecommendDetail.vue'),
        meta: { role: 'MERCHANT', title: '推荐详情' }
      },
      {
        path: 'activity-mine',
        name: 'MerchantActivityMine',
        component: () => import('@/views/merchant/ActivityMine.vue'),
        meta: { role: 'MERCHANT', title: '我的活动' }
      },
      {
        // 惜食盲盒是一种活动，归入「我的活动」的活动类型页签；
        // 旧路径保留跳转，避免书签与历史深链失效
        path: 'blind-boxes',
        redirect: '/merchant/activity-mine?tab=blind-box'
      },
      {
        path: 'reviews',
        name: 'MerchantReviews',
        component: () => import('@/views/merchant/Reviews.vue'),
        meta: { role: 'MERCHANT', title: '评价管理' }
      },
      {
        path: 'purchases',
        name: 'MerchantPurchases',
        component: () => import('@/views/merchant/Purchases.vue'),
        meta: { role: 'MERCHANT', title: '采购入库' }
      },
      {
        path: 'suppliers',
        name: 'MerchantSuppliers',
        component: () => import('@/views/merchant/Suppliers.vue'),
        meta: { role: 'MERCHANT', title: '供应商档案' }
      },
      {
        path: 'stock-logs',
        name: 'MerchantStockLogs',
        component: () => import('@/views/merchant/StockLogs.vue'),
        meta: { role: 'MERCHANT', title: '库存流水' }
      }
    ]
  },

  // 数据大屏（仅 ADMIN）。刻意放在 AdminLayout 之外：
  // 大屏是投屏/答辩用的全屏页面，带上侧边栏与页头就不再是「大屏」；
  // 但仍复用 meta.role 校验，未登录跳登录、非管理员跳 403。
  {
    path: '/screen',
    name: 'AdminScreen',
    component: () => import('@/views/admin/Screen.vue'),
    meta: { role: 'ADMIN', title: '数据大屏' }
  },

  // 平台管理端（仅 ADMIN 角色可进入）
  {
    path: '/admin',
    component: () => import('@/layouts/AdminLayout.vue'),
    redirect: '/admin/dashboard',
    meta: { role: 'ADMIN' },
    children: [
      {
        path: 'dashboard',
        name: 'AdminDashboard',
        component: () => import('@/views/admin/Dashboard.vue'),
        meta: { role: 'ADMIN', title: '平台总览' }
      },
      {
        path: 'products',
        name: 'AdminProducts',
        component: () => import('@/views/admin/Products.vue'),
        meta: { role: 'ADMIN', title: '商品管理' }
      },
      {
        path: 'orders',
        name: 'AdminOrders',
        component: () => import('@/views/admin/Orders.vue'),
        meta: { role: 'ADMIN', title: '订单管理' }
      },
      {
        path: 'inventory',
        name: 'AdminInventory',
        component: () => import('@/views/admin/Inventory.vue'),
        meta: { role: 'ADMIN', title: '库存总览' }
      },
      {
        path: 'users',
        name: 'AdminUsers',
        component: () => import('@/views/admin/Users.vue'),
        meta: { role: 'ADMIN', title: '用户管理' }
      },
      {
        path: 'merchants',
        name: 'AdminMerchants',
        component: () => import('@/views/admin/Merchants.vue'),
        meta: { role: 'ADMIN', title: '商家审核' }
      },
      {
        path: 'stock-alerts',
        name: 'AdminStockAlerts',
        component: () => import('@/views/admin/StockAlerts.vue'),
        meta: { role: 'ADMIN', title: '库存预警' }
      },
      {
        path: 'image-audit',
        name: 'AdminImageAudit',
        component: () => import('@/views/admin/ImageAudit.vue'),
        meta: { role: 'ADMIN', title: '图片巡检' }
      },
      {
        path: 'interventions',
        name: 'AdminInterventions',
        component: () => import('@/views/admin/Interventions.vue'),
        meta: { role: 'ADMIN', title: '介入工单' }
      },
      {
        path: 'delivery-zones',
        name: 'AdminDeliveryZones',
        component: () => import('@/views/admin/DeliveryZones.vue'),
        meta: { role: 'ADMIN', title: '配送区域' }
      },
      {
        path: 'capacity-risks',
        name: 'AdminCapacityRisks',
        component: () => import('@/views/admin/CapacityRisks.vue'),
        meta: { role: 'ADMIN', title: '运力风险' }
      },
      {
        path: 'analytics',
        name: 'AdminAnalytics',
        component: () => import('@/views/admin/Analytics.vue'),
        meta: { role: 'ADMIN', title: '数据分析' }
      },
      {
        path: 'finance',
        name: 'AdminFinance',
        component: () => import('@/views/admin/Finance.vue'),
        meta: { role: 'ADMIN', title: '资金与发票' }
      },
      {
        path: 'coupons',
        name: 'AdminCoupons',
        component: () => import('@/views/admin/Coupons.vue'),
        meta: { role: 'ADMIN', title: '优惠券' }
      },
      {
        path: 'card-keys',
        name: 'AdminCardKeys',
        component: () => import('@/views/admin/CardKeys.vue'),
        meta: { role: 'ADMIN', title: '卡密管理' }
      },
      {
        path: 'competitor',
        name: 'AdminCompetitorSnapshots',
        component: () => import('@/views/admin/CompetitorSnapshots.vue'),
        meta: { role: 'ADMIN', title: '竞品快照' }
      },
      {
        path: 'risk-events',
        name: 'AdminRiskEvents',
        component: () => import('@/views/admin/RiskEvents.vue'),
        meta: { role: 'ADMIN', title: '风控事件' }
      },
      {
        path: 'price-logs',
        name: 'AdminPriceLogs',
        component: () => import('@/views/admin/PriceLogs.vue'),
        meta: { role: 'ADMIN', title: '价格变更记录' }
      },
      {
        path: 'data-quality',
        name: 'AdminDataQuality',
        component: () => import('@/views/admin/DataQualityEvents.vue'),
        meta: { role: 'ADMIN', title: '数据质量事件' }
      },
      {
        path: 'seckill-reconcile',
        name: 'AdminSeckillReconcile',
        component: () => import('@/views/admin/SeckillReconcile.vue'),
        meta: { role: 'ADMIN', title: '秒杀对账日报' }
      }
    ]
  },

  {
    // 403 兜底：角色越权（路由守卫）或接口返回 code=403 时落到这里，明确告知「为什么被拦」
    path: '/403',
    name: 'Forbidden',
    component: () => import('@/views/Forbidden.vue'),
    meta: { title: '无权访问' }
  },

  {
    path: '/:pathMatch(.*)*',
    name: 'NotFound',
    component: () => import('@/views/NotFound.vue'),
    meta: { title: '页面不存在' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  // 滚动行为：切换页面（如点底部“购物车/我的”标签）时回到顶部，
  // 避免上一页的滚动位置被带到内容较短的新页面上（表现为一打开就在页脚）。
  // 浏览器前进/后退仍恢复原位置；带 hash 的跳转定位到锚点。
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    if (to.hash) return { el: to.hash, behavior: 'smooth' }
    return { top: 0 }
  }
})

// ==================== 路由资源加载失败兜底 ====================
// 断网或部署更新后，懒加载 chunk / 组件 CSS 预加载会失败（Vite 报
// "Unable to preload CSS for ..." 或 "Failed to fetch dynamically imported module"）。
// 没有这一层兜底时 router-view 会渲染为空，表现为整页白屏，且用户没有任何提示。
// 注意：必须在 app.use(router) 触发首次导航之前注册，否则首屏 /products 失败时监听还没生效。
const CHUNK_LOAD_ERROR_RE =
  /preload CSS|dynamically imported module|Importing a module script|error loading dynamically|Loading chunk|ChunkLoadError/i

export const routeLoadError = reactive({
  active: false,
  offline: false,
  message: '',
  path: '',
  detail: ''
})

function isChunkLoadError(err) {
  const text = typeof err === 'string' ? err : (err && err.message) || ''
  return CHUNK_LOAD_ERROR_RE.test(text)
}

function markRouteLoadError(error, to) {
  routeLoadError.active = true
  routeLoadError.offline = typeof navigator !== 'undefined' && navigator.onLine === false
  routeLoadError.path = (to && to.fullPath) || `${location.pathname}${location.search}`
  routeLoadError.message = routeLoadError.offline
    ? '当前网络已断开，页面资源没有加载出来'
    : '页面资源加载失败，可能是网络不稳定或服务暂时不可用'
  routeLoadError.detail = (error && (error.message || String(error))) || ''
}

router.onError((error, to) => {
  if (isChunkLoadError(error) || (typeof navigator !== 'undefined' && navigator.onLine === false)) {
    markRouteLoadError(error, to)
    return
  }
  console.error('[router] 导航失败', error)
})

if (typeof window !== 'undefined') {
  window.addEventListener('offline', () => {
    if (!routeLoadError.active) return
    routeLoadError.offline = true
    routeLoadError.message = '当前网络已断开，页面资源没有加载出来'
  })
  window.addEventListener('online', () => {
    if (!routeLoadError.active) return
    routeLoadError.offline = false
    routeLoadError.message = '网络已恢复，点击「重试」重新加载页面'
  })
  // 动态 import 失败还会以未处理 Promise 拒绝的形式再抛一次（Chrome 记为 pageerror），
  // 已识别的资源加载错误在此拦截，避免重复上报；其它拒绝照常抛出。
  window.addEventListener('unhandledrejection', (e) => {
    if (isChunkLoadError(e.reason)) e.preventDefault()
  })
}

/** 重试：失败的动态 import 可能被浏览器缓存，整页刷新比重新导航更可靠 */
export function retryRouteLoad() {
  if (typeof navigator !== 'undefined' && navigator.onLine === false) {
    routeLoadError.active = true
    routeLoadError.offline = true
    routeLoadError.message = '仍处于断网状态，请连接网络后再重试'
    return false
  }
  // 导航失败时 vue-router 不会提交 URL，location 仍停在上一页；
  // 必须回到失败目标地址，否则「重试」只会把用户留在原页面。
  const target = routeLoadError.path
  const current = `${window.location.pathname}${window.location.search}${window.location.hash}`
  if (target && target !== current) {
    window.location.assign(target)
  } else {
    window.location.reload()
  }
  return true
}

export function dismissRouteLoadError() {
  routeLoadError.active = false
  routeLoadError.detail = ''
  routeLoadError.path = ''
}


// 全局前置守卫：设置页面标题；已登录用户访问 /login 时重定向回首页；
// 带 role 元信息的路由做角色校验，越权访问跳 403 页（说明原因，而非静默回首页）
import { useUserStore } from '@/stores/user'
import { safeInternalPath, roleAllows, roleHome } from '@/utils/safeRedirect'

router.beforeEach((to, from, next) => {
  // 首页（/ 会重定向到 /home）用完整站点标题，其余页面「页面名 - 品牌」
  document.title =
    to.name === 'Home' ? SITE_TITLE_SUFFIX : to.meta.title ? `${to.meta.title} - ${SITE_NAME}` : SITE_NAME
  const token = localStorage.getItem('fresh_token')
  const userStore = useUserStore()

  // 路由需要特定角色
  const requiredRole = to.matched.find((r) => r.meta && r.meta.role)?.meta?.role
  if (requiredRole) {
    if (!token) {
      // 把原目标带过登录页：分享出去的 /orders 这类链接，登录后要回到那一页而不是首页
      next({ path: '/login', query: { ...to.query, redirect: to.fullPath } })
      return
    }
    if (userStore.role !== requiredRole) {
      // 越权不再「弹窗 + 悄悄回首页」：落到 403 页说明原因，并带上原目标便于排查/开通
      next({ path: '/403', query: { from: to.fullPath } })
      return
    }
  }

  if (to.path === '/login') {
    // 页内「去登录」是 19 处手写的 push('/login')，都没带 redirect：这里按来源页统一补，
    // 逐个改调用点会漂移，漏一处就又回到「登录后丢目标」
    if (!to.query.redirect && from.matched.length && from.path !== '/login' && from.fullPath !== '/') {
      next({ path: '/login', query: { ...to.query, redirect: from.fullPath } })
      return
    }
    if (token) {
      const back = safeInternalPath(to.query.redirect)
      next(back && roleAllows(userStore.role, back) ? back : roleHome(userStore.role))
      return
    }
  }
  next()
})

// 导航成功后自动收起资源加载失败页：浏览器前进/后退或点「返回首页」时
// 不应继续停留在错误提示上；导航失败（failure 非空）则保持提示。
router.afterEach((to, from, failure) => {
  if (!failure && routeLoadError.active) dismissRouteLoadError()
})

export default router
