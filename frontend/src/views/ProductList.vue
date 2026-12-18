<template>
  <div class="product-list-page page-container">
    <h1 class="sr-only">{{ crumbName }}</h1>
    <div class="layout">
      <!-- 左侧分类（盒马式：选中一级时仅展示其子类；未选中时展示热门子类，不与顶部一级重复） -->
      <aside class="sidebar custom-card">
        <div class="sidebar-title">商品分类</div>
        <nav class="cat-list">
          <button class="cat-item" :class="{ active: !activeCategoryId }" @click="onCategorySelect(null)">
            <span class="ci-icon"><el-icon><ShoppingCart /></el-icon></span><span>全部商品</span>
          </button>
          <template v-if="activeParent && activeParent.children && activeParent.children.length">
            <!-- 父类「全部」：直接挂在父类下的商品从这里进 -->
            <button
              class="cat-item"
              :class="{ active: activeCategoryId === activeParent.id }"
              @click="onCategorySelect(activeParent.id)"
            >
              <span class="ci-icon">{{ activeParent.icon }}</span
              ><span>全部{{ activeParent.name }}</span>
            </button>
            <button
              v-for="child in activeParent.children"
              :key="child.id"
              class="cat-item"
              :class="{ active: activeCategoryId === child.id }"
              @click="onCategorySelect(child.id)"
            >
              <span class="ci-icon">{{ child.icon }}</span><span>{{ child.name }}</span>
            </button>
          </template>
          <!-- 无子类的一级：仅高亮自身 -->
          <button v-else-if="activeParent" class="cat-item active">
            <span class="ci-icon">{{ activeParent.icon }}</span
            ><span>{{ activeParent.name }}</span>
          </button>
          <template v-else>
            <div class="cat-section">热门子类</div>
            <button
              v-for="child in hotChildren"
              :key="child.id"
              class="cat-item"
              :class="{ active: activeCategoryId === child.id }"
              @click="onCategorySelect(child.id)"
            >
              <span class="ci-icon">{{ child.icon }}</span><span>{{ child.name }}</span>
            </button>
          </template>
        </nav>
      </aside>

      <!-- 右侧商品区 -->
      <main class="main">
        <!-- 搜索 + 筛选 + 排序 -->
        <div class="toolbar custom-card">
          <div class="toolbar-row">
            <el-input
              v-model="keyword"
              placeholder="搜索生鲜好物，如：草莓 / 白虾 / 榴莲"
              clearable
              class="search-input"
              @keyup.enter="onSearch"
              @clear="onSearch"
            >
              <template #prefix
                ><el-icon><Search /></el-icon
              ></template>
            </el-input>
            <el-button type="primary" :loading="loading" @click="onSearch">搜索</el-button>
          </div>
          <div class="toolbar-row filter-row">
            <div v-if="merchantId" class="filter-group">
              <span class="filter-label">店铺</span>
              <el-tag closable type="warning" effect="plain" round @close="clearMerchant">
                只看「{{ merchantName }}」
              </el-tag>
            </div>
            <div class="filter-group">
              <span class="filter-label">新鲜度</span>
              <el-radio-group v-model="freshnessLevel" size="small" @change="reload()">
                <el-radio-button label="">全部</el-radio-button>
                <el-radio-button label="FRESH">生鲜</el-radio-button>
                <el-radio-button label="COLD">冰鲜</el-radio-button>
                <el-radio-button label="FROZEN">冷冻</el-radio-button>
              </el-radio-group>
            </div>
            <div class="filter-group">
              <span class="filter-label">筛选</span>
              <el-checkbox v-model="coldChain" size="small" @change="reload()">仅看冷链</el-checkbox>
              <el-checkbox v-model="discount" size="small" @change="reload()">临期折扣</el-checkbox>
              <!-- D6 一人食场景：小份量筛选 -->
              <el-checkbox v-model="servingSmall" size="small" @change="reload()">一人份</el-checkbox>
            </div>
            <div class="filter-group sort-group">
              <span class="filter-label">排序</span>
              <el-radio-group v-model="sort" size="small" @change="reload()">
                <el-radio-button label="">综合</el-radio-button>
                <el-radio-button label="sales">销量</el-radio-button>
                <el-radio-button label="new">新品</el-radio-button>
                <el-radio-button label="price_asc">价格 <el-icon><Top /></el-icon></el-radio-button>
                <el-radio-button label="price_desc">价格 <el-icon><Bottom /></el-icon></el-radio-button>
              </el-radio-group>
            </div>
          </div>
        </div>

        <div v-if="errorText && !loading" class="load-error" role="alert">
          <div class="le-main">
            <div class="le-title">{{ loadErrorTitle }}</div>
            <div class="le-desc">{{ errorText }}</div>
          </div>
          <el-button type="primary" plain :loading="loading" @click="load(true)">重试</el-button>
        </div>

        <!-- 商品网格：首屏加载时容器高度为 0 会导致 v-loading 遮罩不可见，固定最小高度 -->
        <div
          ref="gridRef"
          v-loading="loading"
          class="grid-shell"
          element-loading-text="正在挑选新鲜好物…"
        >
          <el-row :gutter="16" v-if="list.length">
            <el-col v-for="item in list" :key="item.id" :xs="12" :sm="8" :md="6" class="card-col">
              <el-card
                class="product-card custom-card"
                shadow="hover"
                @click="goProduct(item.id)"
              >
                <div class="product-image" :class="imageClass(item)">
                  <LazyImg :src="item.mainImage" class="prod-img" alt="" />
                  <el-tag v-if="item.discountPrice" type="danger" size="small" class="discount-tag" round>
                    临期 {{ formatRate(item.discountRate) }}折
                  </el-tag>
                </div>
                <div class="product-info">
                  <div class="product-name">{{ item.name }}</div>
                  <div class="product-sub">{{ item.subtitle }}</div>
                  <div class="product-tags">
                    <el-tag :type="freshnessTagType(item.freshnessLevel)" size="small" effect="light" round>
                      {{ freshnessText(item.freshnessLevel) }}
                    </el-tag>
                    <el-tag
                      v-if="item.coldChainRequired === 1"
                      type="primary"
                      size="small"
                      effect="plain"
                      round
                      >冷链</el-tag
                    >
                    <el-tag v-if="item.originPlace" size="small" effect="plain" round>{{
                      item.originPlace
                    }}</el-tag>
                    <el-tag v-if="item.newMerchant" type="warning" size="small" effect="light" round>新店</el-tag>
                    <!-- D6 份量标签：一人份小包装 / 家庭装 -->
                    <el-tag v-if="item.servingTag === 'SMALL'" type="success" size="small" effect="plain" round
                      >一人份</el-tag
                    >
                    <el-tag v-else-if="item.servingTag === 'FAMILY'" size="small" effect="plain" round
                      >家庭装</el-tag
                    >
                  </div>
                  <div class="product-bottom">
                    <div class="price-box">
                      <span class="price"><i>¥</i>{{ formatPrice(item.price) }}</span>
                      <span class="unit">/{{ item.unit }}</span>
                    </div>
                    <span class="sales">已售 {{ item.sales }}</span>
                  </div>
                  <div class="product-meta">
                    <del v-if="item.originalPrice" class="original-price"
                      >¥{{ formatPrice(item.originalPrice) }}</del
                    >
                    <span v-if="item.discountPrice" class="discount-hint"
                      >临期价 省 ¥{{ formatPrice(Number(item.originalPrice) - Number(item.price)) }}</span
                    >
                  </div>
                </div>
              </el-card>
            </el-col>
          </el-row>

          <div v-else-if="!loading && !errorText" class="empty-result">
            <el-empty
              :description="
                keyword
                  ? `没有找到「${keyword}」相关商品，先看看大家都在买`
                  : '没有找到相关商品，换个条件试试吧'
              "
            />
            <div v-if="keyword && searchSuggestions.length" class="suggest-row">
              <span class="suggest-label">你是不是想找：</span>
              <el-tag
                v-for="s in searchSuggestions"
                :key="s"
                class="suggest-tag"
                type="primary"
                effect="plain"
                round
                @click="applySuggestion(s)"
                >{{ s }}</el-tag
              >
            </div>

            <!-- P2-9 无结果兜底：用热销榜填充，避免空页流失 -->
            <div v-if="keyword && fallbackHot.length" class="fallback-hot">
              <div class="fh-head">
                <span class="fh-title">热销榜</span>
                <span class="fh-sub">搜索无结果时按销量推荐，点击直接查看</span>
              </div>
              <el-row :gutter="16">
                <el-col :xs="12" :sm="8" :md="6" v-for="p in fallbackHot" :key="p.id">
                  <el-card class="fh-card" shadow="hover" @click="goProduct(p.id)">
                    <div class="fh-img"><LazyImg :src="p.mainImage" class="prod-img" :alt="p.name" /></div>
                    <div class="fh-name">{{ p.name }}</div>
                    <div class="fh-price">¥{{ formatPrice(p.price) }}</div>
                  </el-card>
                </el-col>
              </el-row>
            </div>
          </div>
        </div>

        <!-- 分页 -->
        <div class="pagination" v-if="total > size">
          <el-pagination
            background
            layout="prev, pager, next"
            :current-page="page"
            :page-size="size"
            :total="total"
            @current-change="onPageChange"
          />
        </div>
      </main>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { categoryTree } from '@/api/category'
import { productList, productSearchSuggest, productHot } from '@/api/product'
import { recordBehavior } from '@/api/behavior'
import { useUserStore } from '@/stores/user'
import LazyImg from '@/components/LazyImg.vue'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError, errorKind } from '@/utils/error'
import { applyJsonLd, breadcrumbNode, removeJsonLd } from '@/seo/jsonLd'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

// 行为埋点（旁路能力）：仅登录用户上报，失败静默
function trackBehavior(productId, type, source = 'list') {
  if (!userStore.isLoggedIn) return
  recordBehavior({ productId, type, source }).catch(() => {})
}
function goProduct(id) {
  trackBehavior(id, 'CLICK')
  router.push(`/product/${id}`)
}

const categories = ref([])
// 当前选中分类所属的一级（盒马式左侧栏：只展示该一级的子类，不重复一级本身）
const activeParent = computed(() => {
  const id = activeCategoryId.value
  if (!id) return null
  return (
    categories.value.find((c) => c.id === id || (c.children || []).some((ch) => ch.id === id)) ||
    null
  )
})
// 未选一级时（全部商品态）展示的热门子类：跨一级平铺，取前 12 个
const hotChildren = computed(() =>
  categories.value
    .filter((c) => c.children && c.children.length)
    .flatMap((c) => c.children)
    .slice(0, 12)
)
const list = ref([])
const loading = ref(false)
// 请求序号：筛选/翻页快速切换时，先发的请求可能后返回，必须丢弃过期响应
let reqSeq = 0
const errorText = ref('')
const loadErrorKind = ref('')
const LOAD_ERROR_TITLE = {
  offline: '网络已断开',
  timeout: '请求超时',
  server: '服务暂时不可用',
  network: '网络异常',
  unauthorized: '登录已过期',
  forbidden: '没有访问权限'
}
const loadErrorTitle = computed(() => LOAD_ERROR_TITLE[loadErrorKind.value] || '商品加载失败')
const gridRef = ref(null)
const total = ref(0)
const page = ref(1)
const size = ref(12)

const keyword = ref('')
const searchSuggestions = ref([])
// P2-9：搜索无结果时的热销兜底列表
const fallbackHot = ref([])
const activeCategoryId = ref(null)
const freshnessLevel = ref('')
const coldChain = ref(false)
const discount = ref(false)
const servingSmall = ref(false)
const sort = ref('')
// 按商家筛选（宣传页导流 ?merchant=N）：只看这家店的货
const merchantId = ref(null)
const merchantName = ref('')

// 支持从首页带参进入（?categoryId=xx&keyword=xx&freshnessLevel=xx&coldChain=true）
function initFromRoute() {
  activeCategoryId.value = route.query.categoryId ? Number(route.query.categoryId) : null
  keyword.value = route.query.keyword || ''
  freshnessLevel.value = route.query.freshnessLevel || ''
  coldChain.value = route.query.coldChain === 'true'
  discount.value = route.query.discount === 'true'
  const nextMerchant = route.query.merchant ? Number(route.query.merchant) : null
  if (nextMerchant !== merchantId.value) merchantName.value = ''
  merchantId.value = nextMerchant
  page.value = 1
}

async function loadCategories() {
  try {
    const res = await categoryTree()
    categories.value = res.data || []
  } catch (e) {
    // 分类属导航增强：失败时保留「全部商品」入口，不阻塞商品列表加载
    categories.value = []
  }
}

async function load(shouldScroll = false) {
  const seq = ++reqSeq
  loading.value = true
  errorText.value = ''
  loadErrorKind.value = ''
  try {
    const res = await productList({
      categoryId: activeCategoryId.value || undefined,
      keyword: keyword.value || undefined,
      merchantId: merchantId.value || undefined,
      freshnessLevel: freshnessLevel.value || undefined,
      coldChain: coldChain.value || undefined,
      discount: discount.value || undefined,
      servingTag: servingSmall.value ? 'SMALL' : undefined,
      sort: sort.value || undefined,
      page: page.value,
      size: size.value
    })
    if (seq !== reqSeq) return // 过期响应：连列表/loading 都不动
    list.value = res.data?.records || []
    total.value = Number(res.data?.total || 0)
    // 店铺筛选条的店名：直接取列表返回的 merchantName（两套后端都有），不再依赖品牌馆接口
    if (merchantId.value && !merchantName.value) {
      merchantName.value = (list.value[0] && list.value[0].merchantName) || '该店铺'
    }
    // 搜索无结果：拉取同义词建议（如「番茄」→「西红柿」）+ 热销兜底，降低无结果率
    if (keyword.value && list.value.length === 0) {
      const [sug, hot] = await Promise.allSettled([
        productSearchSuggest(keyword.value),
        productHot(8)
      ])
      if (seq !== reqSeq) return
      searchSuggestions.value = sug.status === 'fulfilled' ? sug.value.data || [] : []
      fallbackHot.value = hot.status === 'fulfilled' ? hot.value.data || [] : []
    } else {
      searchSuggestions.value = []
      fallbackHot.value = []
    }
  } catch (e) {
    if (seq !== reqSeq) return
    loadErrorKind.value = errorKind(e)
    errorText.value = humanError(e, '商品列表加载失败，请稍后重试')
    list.value = []
    total.value = 0
    searchSuggestions.value = []
    fallbackHot.value = []
  } finally {
    if (seq === reqSeq) loading.value = false
  }
  // 仅用户主动搜索/筛选时滚动到商品网格
  if (seq === reqSeq && shouldScroll) await scrollToResult(gridRef)
}

function applySuggestion(s) {
  keyword.value = s
  searchSuggestions.value = []
  reload()
}

function reload() {
  page.value = 1
  load(true)
}

function onSearch() {
  reload()
}

function clearMerchant() {
  const query = { ...route.query }
  delete query.merchant
  router.replace({ path: '/products', query })
}

function onCategorySelect(id) {
  const next = id == null ? null : Number(id)
  const urlId = route.query.categoryId ? Number(route.query.categoryId) : null
  activeCategoryId.value = next
  if (urlId === next) {
    reload()
    return
  }
  // 关键：左侧分类切换必须同步到 URL。否则从侧栏选中子类后 URL 仍是父类，
  // 此时再点顶部导航的同一个父类链接，URL 没变 → 路由 watch 不触发 → 页面“点了没反应”
  const query = { ...route.query }
  if (next) query.categoryId = String(next)
  else delete query.categoryId
  router.replace({ path: '/products', query })
}

function onPageChange(p) {
  page.value = p
  load()
  // 翻页后回到页首，避免停在上一页尾部的滚动位置
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

// 分类名：从分类树里按 id 找，找不到退「分类商品」
function findCategoryName(nodes, id) {
  for (const n of nodes || []) {
    if (Number(n.id) === Number(id)) return n.name
    const hit = findCategoryName(n.children, id)
    if (hit) return hit
  }
  return ''
}

const crumbName = computed(() => {
  if (keyword.value) return `搜索「${keyword.value}」`
  if (merchantName.value) return `店铺：${merchantName.value}`
  if (activeCategoryId.value) return findCategoryName(categories.value, activeCategoryId.value) || '分类商品'
  return '全部商品'
})

/** 分类页 BreadcrumbList：首页 → 全部商品（有筛选时）→ 当前分类/搜索词 */
function updateBreadcrumb() {
  const items = [{ name: '首页', path: '/' }]
  if (activeCategoryId.value || keyword.value || merchantId.value) {
    items.push({ name: '全部商品', path: '/products' })
  }
  items.push({ name: crumbName.value, path: route.fullPath })
  applyJsonLd('breadcrumb', {
    '@context': 'https://schema.org',
    '@graph': [breadcrumbNode(items)]
  })
}

// 路由查询变化（如顶部导航切换分类）：必须重新从 URL 读取筛选条件，否则列表不刷新
watch(() => route.query, () => {
  initFromRoute()
  page.value = 1
  updateBreadcrumb()
  // 站内导航切换分类属于用户主动筛选，结果落在网格区
  load(true)
})

// 图片工具：演示数据用 emoji，真实图片以 http(s) 开头
function imageClass(item) {
  return {
    'img-fresh': item.freshnessLevel === 'FRESH',
    'img-cold': item.freshnessLevel === 'COLD',
    'img-frozen': item.freshnessLevel === 'FROZEN'
  }
}
function freshnessText(level) {
  return { FRESH: '生鲜', COLD: '冰鲜', FROZEN: '冷冻' }[level] || '生鲜'
}
function freshnessTagType(level) {
  return { FRESH: 'success', COLD: 'primary', FROZEN: 'info' }[level] || 'success'
}
function formatPrice(v) {
  return v == null ? '-' : Number(v).toFixed(2)
}
function formatRate(rate) {
  return rate == null
    ? ''
    : Number(rate * 10)
        .toFixed(1)
        .replace(/\.0$/, '')
}

onMounted(async () => {
  initFromRoute()
  await loadCategories()
  updateBreadcrumb()
  load()
})

onUnmounted(() => {
  removeJsonLd('breadcrumb')
})
</script>

<style scoped>
.layout {
  display: flex;
  gap: 16px;
  align-items: flex-start;
}

.sidebar {
  width: 200px;
  flex-shrink: 0;
  padding: 8px 0;
  position: sticky;
  top: 20px;
}

.sidebar-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--text-1);
  padding: 8px 16px 12px;
  display: flex;
  align-items: center;
  gap: 8px;
}
.sidebar-title::before {
  content: "";
  width: 4px;
  height: 16px;
  border-radius: 2px;
  background: linear-gradient(180deg, var(--green-mid), var(--el-color-primary-dark-2));
}

.cat-list {
  display: flex;
  flex-direction: column;
  padding: 4px 8px 10px;
}

.cat-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  text-align: left;
  padding: 10px 12px;
  border: none;
  background: transparent;
  border-radius: var(--radius-md);
  font-size: var(--fs-sm);
  font-family: inherit;
  color: var(--text-2);
  cursor: pointer;
  transition: all var(--transition-fast);
}

.cat-item:hover {
  color: var(--brand-green);
  background: var(--bg-hover);
}

.cat-item.active {
  color: var(--brand-green);
  background: var(--brand-green-tint);
  font-weight: 700;
}

.cat-item.active::before {
  content: "";
  position: absolute;
  left: 0;
  top: 22%;
  bottom: 22%;
  width: 3px;
  border-radius: 2px;
  background: var(--brand-green);
}

.ci-icon {
  flex: none;
}

.cat-section {
  padding: 10px 12px 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.main {
  flex: 1;
  min-width: 0;
}

.grid-shell {
  min-height: 360px;
}

/* 请求失败：与「搜索无结果」的空状态区分开，并给出重试入口 */
.load-error {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 12px;
  padding: 14px 18px;
  border: 1px solid #f3d6c6;
  border-radius: 10px;
  background: #fdf6f0;
}
.le-main {
  flex: 1;
  min-width: 0;
}
.le-title {
  margin-bottom: 4px;
  font-size: 15px;
  font-weight: 600;
  color: #b45309;
}
.le-desc {
  font-size: 13px;
  line-height: 1.6;
  color: #7c5b42;
  word-break: break-all;
}

.toolbar {
  padding: 14px 16px;
  margin-bottom: 16px;
}

.toolbar-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-row + .toolbar-row {
  margin-top: 12px;
}

.search-input {
  flex: 1;
  min-width: 240px;
}

.filter-row {
  justify-content: flex-start;
}

.filter-group {
  display: flex;
  align-items: center;
  gap: 8px;
}

.sort-group {
  margin-left: auto;
}

.filter-label {
  font-size: var(--fs-sm);
  color: var(--text-3);
  font-weight: 500;
}

.card-col {
  margin-bottom: 16px;
}

.product-card {
  cursor: pointer;
  height: 100%;
  transition:
    transform var(--transition-base),
    box-shadow var(--transition-base);
}
/* Element Plus 默认给 .el-card__body 设了 overflow: auto：内容略宽时会形成不可聚焦的内部滚动区
   （axe: scrollable-region-focusable）。商品卡不需要内部滚动，关掉并把超长标签收敛到卡片内。 */
.product-card :deep(.el-card__body) {
  overflow: hidden;
}
.product-card .product-tags :deep(.el-tag) {
  max-width: 100%;
  overflow: hidden;
}
.product-tags :deep(.el-tag__content) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.product-card:hover {
  transform: translateY(-3px);
  box-shadow: var(--shadow-hover);
}

.product-image {
  aspect-ratio: 1 / 1;
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 10px;
  position: relative;
  overflow: hidden;
}

.product-image .emoji {
  font-size: 64px;
  line-height: 1;
}

.product-image .prod-img {
  width: 100%;
  height: 100%;
  border-radius: var(--radius-sm);
  display: block;
  transition: transform 0.35s var(--ease-spring);
}

.product-card:hover .prod-img {
  transform: scale(1.06);
}

.img-fresh {
  background: linear-gradient(135deg, var(--tint-fresh-from), var(--tint-fresh-to));
}
.img-cold {
  background: linear-gradient(135deg, var(--teal-tint-bg), var(--teal-tint));
}
.img-frozen {
  background: linear-gradient(135deg, var(--tint-frozen-from), var(--tint-frozen-to));
}

.discount-tag {
  position: absolute;
  top: 8px;
  left: 8px;
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  border: none;
  color: var(--text-invert);
  font-weight: 600;
  box-shadow: var(--shadow-accent);
}

.product-info {
  padding: 10px 4px 2px;
}

.product-name {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.product-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 4px 0 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.product-tags {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  margin-bottom: 8px;
  min-height: 22px;
}

.product-bottom {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 6px;
}

.price-box {
  display: flex;
  align-items: baseline;
  gap: 2px;
  min-width: 0;
}

.price {
  color: var(--brand-price);
  font-size: var(--fs-xl);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.price i {
  font-style: normal;
  font-size: 0.68em;
  font-weight: 600;
  margin-right: 1px;
}

.unit {
  font-size: var(--fs-xs);
  color: var(--text-4);
  white-space: nowrap;
}

.product-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 2px;
  min-height: 18px;
}

.original-price {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.discount-hint {
  font-size: var(--fs-xs);
  color: var(--brand-accent-text);
  background: var(--amber-tint-soft);
  border-radius: var(--radius-full);
  padding: 0 6px;
  line-height: 17px;
  white-space: nowrap;
}

.sales {
  font-size: var(--fs-xs);
  color: var(--text-4);
  white-space: nowrap;
  flex: none;
}

.pagination {
  display: flex;
  justify-content: center;
  margin-top: 8px;
}

/* 搜索无结果 + 同义词建议 */
.empty-result {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}
.suggest-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: center;
  margin-top: -8px;
}
.suggest-label {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.suggest-tag {
  cursor: pointer;
  transition: all var(--transition-fast);
}
.suggest-tag:hover {
  background: var(--el-color-primary-light-9);
}

/* P2-9 无结果兜底：热销榜 */
.fallback-hot {
  width: 100%;
  margin-top: 12px;
  text-align: left;
}
.fh-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}
.fh-title {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text-1);
}
.fh-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.fh-card {
  margin-bottom: 14px;
  cursor: pointer;
  border-radius: var(--radius-md);
}
.fh-img {
  aspect-ratio: 4 / 3;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 8px;
  border-radius: var(--radius-sm);
  background: var(--green-tint-soft);
  overflow: hidden;
}
.fh-name {
  margin-top: 8px;
  font-size: var(--fs-sm);
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.fh-price {
  margin-top: 4px;
  font-size: var(--fs-md);
  font-weight: 600;
  color: var(--brand-price);
}

/* ===== 移动端：侧栏转为横向分类条，筛选行横向滑动 ===== */
@media (max-width: 900px) {
  .layout {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
  }
  .sidebar {
    width: 100%;
    position: static;
    padding: 0;
    background: var(--bg-card);
    border-radius: var(--radius-sm);
    box-shadow: var(--shadow-sm);
    overflow: hidden;
  }
  .sidebar-title {
    display: none;
  }
  .cat-list {
    flex-direction: row;
    flex-wrap: nowrap;
    overflow-x: auto;
    scrollbar-width: none;
    padding: 4px 6px;
  }
  .cat-list::-webkit-scrollbar {
    display: none;
  }
  .cat-item {
    flex: none;
    width: auto;
    height: 40px;
    padding: 0 10px;
    border-radius: var(--radius-sm);
    font-size: var(--fs-sm);
  }
  .cat-item.active::before {
    display: none;
  }
  .cat-section {
    display: none;
  }
  .toolbar {
    padding: 12px;
    margin-bottom: 12px;
  }
  .toolbar-row {
    gap: 8px;
    flex-wrap: nowrap;
    overflow-x: auto;
    scrollbar-width: none;
    padding-bottom: 2px;
  }
  .toolbar-row::-webkit-scrollbar {
    display: none;
  }
  .search-input {
    flex: 1 1 100%;
    min-width: 160px;
  }
  .filter-label {
    white-space: nowrap;
  }
  .sort-group {
    margin-left: 0;
  }
  /* 筛选行：换行排布而非横向滚动，单选组保持横向，避免竖向堆叠 */
  .filter-row {
    flex-wrap: wrap;
    overflow: visible;
    row-gap: 8px;
  }
  .filter-row .filter-group {
    flex: none;
  }
  .filter-row :deep(.el-radio-group) {
    display: inline-flex;
    flex-wrap: nowrap;
  }
  .filter-row :deep(.el-radio-button__inner) {
    padding: 5px 10px;
  }
  .filter-row :deep(.el-checkbox) {
    margin-right: 8px;
  }
  .product-info {
    padding: 8px 2px 0;
  }
  .price {
    font-size: 17px;
  }
}

/* 窄屏：价格与销量分行，避免 /盒 与 已售 挤在一起 */
@media (max-width: 560px) {
  .product-bottom {
    flex-wrap: wrap;
    row-gap: 2px;
  }
  .price {
    font-size: 16px;
  }
  .sales {
    flex-basis: 100%;
    font-size: var(--fs-xs);
  }
  .product-name {
    font-size: var(--fs-sm);
  }
}
</style>
