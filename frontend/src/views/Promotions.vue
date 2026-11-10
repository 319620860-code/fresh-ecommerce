<template>
  <div class="promo-page page-container">
    <!-- 横幅：进行中场=秒杀（红），未来场=预售（橙）。四个活动页统一几何（ActivityPageBanner） -->
    <ActivityPageBanner
      :theme="currentMode === 'PRESALE' ? 'presale' : 'seckill'"
      :title="bannerTitle"
      :subtitle="bannerSub"
    >
      <template #kicker><span>鲜达 · 限时促销</span></template>
    </ActivityPageBanner>

    <!-- 频道区：一级导航收敛到「活动」后，活动域的子会场在这里给全。
         秒杀/预售是本聚合页的两种形态（切场次模式），节气专场/惜食盲盒是独立会场页。
         四个活动页共用 ActivityChannelBar；本页已加载秒杀/预售数据，直接传 stats 免重复请求。 -->
    <ActivityChannelBar :active="channelActive" :stats="channelStats" />

    <!-- 场次时间轴：一条轴统一两种形态——进行中的场是秒杀，未来的场是预售 -->
    <div class="session-bar" v-if="sessions.length">
      <div
        v-for="s in sessions"
        :key="s.key"
        class="session-item"
        :class="{
          active: s.key === activeSessionKey,
          ongoing: s.status === 'ONGOING',
          ended: s.status === 'ENDED',
          'mode-presale': s.mode === 'PRESALE'
        }"
        @click="selectSession(s.key)"
      >
        <span class="session-name">{{ s.label }}</span>
        <span class="session-time">
          <template v-if="s.status === 'ONGOING'">{{ formatCountdown(s.minRemain) }}</template>
          <template v-else-if="s.status === 'UPCOMING'">即将开抢</template>
          <template v-else>已结束</template>
        </span>
      </div>
    </div>

    <!-- 场次级深链出口：地址栏始终等于屏幕上这一场，这条链接可分享/可投放（刷新由 SPA 兜底承接） -->
    <div class="session-deeplink" v-if="currentSession">
      <el-button link type="primary" size="small" @click="copySessionLink">分享本场次</el-button>
      <span class="dl-hint">链接直达「{{ currentSession.label }}」</span>
    </div>

    <!-- 品类筛选：只展示当前场次实际拥有的品类（带数量），没有该品类的按钮自动隐藏 -->
    <div class="category-tabs" v-if="sessions.length">
      <el-radio-group v-model="activeCategory" size="small">
        <el-radio-button v-for="c in categoryOptions" :key="c.label" :label="c.label" :value="c.label">
          {{ c.name }}<span v-if="c.count > 0" class="cat-count"> · {{ c.count }}</span>
        </el-radio-button>
      </el-radio-group>
    </div>

    <div v-loading="loading">
      <!-- ===== 秒杀模式（当前进行中的场次） ===== -->
      <el-row :gutter="16" class="promo-grid" v-if="currentMode === 'SECKILL' && filteredList.length">
        <el-col v-for="item in filteredList" :key="'s' + item.id" :xs="24" :sm="12" :md="8">
          <el-card class="seckill-card custom-card" shadow="hover" :class="{ ended: item.activityStatus === 'ENDED' }">
            <div class="card-image" :class="imgClass(item)" @click="goDetail(item)">
              <LazyImg :src="item.productImage" class="prod-img" alt="" />
              <el-tag class="seckill-tag" size="small" effect="dark" round>秒杀</el-tag>
              <el-tag
                v-if="item.coldChainRequired === 1"
                type="primary"
                size="small"
                effect="plain"
                round
                class="cold-tag"
                >冷链</el-tag
              >
              <!-- 节气角标：只认活动行的来源标记（商家采纳「节气推荐」时写入），不猜标题 -->
              <el-tag v-if="item.source === 'solar-term'" size="small" effect="dark" round class="solar-tag"
                >节气</el-tag
              >
            </div>
            <div class="card-body">
              <div class="card-title" @click="goDetail(item)">
                {{ item.productName }}
                <el-tag
                  v-if="item.myKilledCount > 0"
                  size="small"
                  type="danger"
                  effect="plain"
                  round
                  class="mine-tag"
                  >我已抢 {{ item.myKilledCount }} 件</el-tag
                >
              </div>
              <div class="card-sub">{{ item.title }}</div>
              <div class="service-tags">
                <span v-if="item.coldChainRequired === 1" class="svc-tag cold">冷链配送</span>
                <span class="svc-tag">坏果包赔</span>
                <span class="svc-tag">7天无理由</span>
                <span class="svc-tag">极速发货</span>
              </div>
              <div class="price-row">
                <span class="seckill-price">¥{{ format(item.seckillPrice) }}</span>
                <del class="original-price">¥{{ format(item.originalPrice) }}</del>
                <el-tag type="danger" size="small" effect="dark" round
                  >直降 {{ format(Number(item.originalPrice) - Number(item.seckillPrice)) }} 元</el-tag
                >
              </div>
              <div class="progress-row">
                <el-progress
                  :percentage="item.progressPercent"
                  :stroke-width="12"
                  :color="STATUS.danger"
                  :show-text="false"
                />
                <span class="progress-text"
                  >已抢 {{ item.progressPercent }}% · 限量 {{ (item.soldCount || 0) + (item.seckillStock || 0) }} 件</span
                >
              </div>
              <div class="card-foot">
                <div class="countdown">
                  <template v-if="item.activityStatus === 'ONGOING'">
                    距结束 <span>{{ formatCountdown(item.remainSeconds) }}</span>
                  </template>
                  <template v-else-if="item.activityStatus === 'UPCOMING'">
                    距开始 <span>{{ formatCountdown(item.remainSeconds) }}</span>
                  </template>
                  <template v-else>活动已结束</template>
                </div>
                <el-button
                  v-if="item.activityStatus === 'ONGOING'"
                  type="danger"
                  round
                  :loading="killingId === item.id"
                  @click="onKill(item)"
                  >立即抢购</el-button
                >
                <el-button v-else-if="item.activityStatus === 'UPCOMING'" type="warning" round @click="goDetail(item)"
                  >抢先看</el-button
                >
                <el-button v-else disabled round>已结束</el-button>
              </div>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <!-- ===== 预售模式（未来的场次） ===== -->
      <el-row :gutter="16" class="promo-grid" v-else-if="currentMode === 'PRESALE' && filteredList.length">
        <el-col v-for="item in filteredList" :key="'p' + item.id" :xs="24" :sm="12" :md="8">
          <el-card
            class="presale-card custom-card"
            shadow="hover"
            :class="{ ended: item.activityStatus === 'ENDED', 'is-focused': focusProductId === Number(item.productId) }"
          >
            <div class="card-image" :class="imgClass(item)" @click="goDetail(item)">
              <LazyImg :src="item.productImage" class="prod-img" alt="" />
              <el-tag
                v-if="item.coldChainRequired === 1"
                type="primary"
                size="small"
                effect="plain"
                round
                class="cold-tag"
                >冷链</el-tag
              >
            </div>
            <div class="card-body">
              <div class="card-title" @click="goDetail(item)">
                {{ item.productName }}
                <el-tag
                  v-if="item.myReservedCount > 0"
                  size="small"
                  type="warning"
                  effect="plain"
                  round
                  class="mine-tag"
                  >我已预约 {{ item.myReservedCount }} 件</el-tag
                >
              </div>
              <div class="card-sub">{{ item.title }}</div>
              <div class="service-tags">
                <span v-if="item.coldChainRequired === 1" class="svc-tag cold">冷链配送</span>
                <span class="svc-tag">坏果包赔</span>
                <span class="svc-tag">7天无理由</span>
                <span class="svc-tag">按需采摘</span>
              </div>
              <div class="price-row">
                <span class="presale-price">¥{{ format(item.presalePrice) }}</span>
                <del class="original-price">¥{{ format(item.originalPrice) }}</del>
                <el-tag type="warning" size="small" effect="dark" round
                  >直降 {{ format(Number(item.originalPrice) - Number(item.presalePrice)) }} 元</el-tag
                >
              </div>
              <div class="progress-row">
                <el-progress
                  :percentage="item.progressPercent"
                  :stroke-width="12"
                  :color="STATUS.warning"
                  :show-text="false"
                />
                <span class="progress-text"
                  >已预约 {{ item.progressPercent }}% · 限量 {{ (item.soldCount || 0) + (item.presaleStock || 0) }} 件</span
                >
              </div>
              <div class="info-row">
                <span class="info-item">预计发货：{{ formatDate(item.deliveryTime) }}</span>
                <span class="info-item">限购 {{ item.limitPerUser }} 件</span>
              </div>
              <div class="card-foot">
                <div class="countdown">
                  <template v-if="item.activityStatus === 'ONGOING'">
                    距结束 <span>{{ formatCountdown(item.remainSeconds) }}</span>
                  </template>
                  <template v-else-if="item.activityStatus === 'UPCOMING'">
                    距开始 <span>{{ formatCountdown(item.remainSeconds) }}</span>
                  </template>
                  <template v-else>活动已结束</template>
                </div>
                <!-- 产地预售 = 开售前锁价预约：UPCOMING 阶段同样可预约，只有结束态不可预约 -->
                <el-button
                  v-if="item.activityStatus === 'ONGOING' || item.activityStatus === 'UPCOMING'"
                  type="warning"
                  round
                  :loading="reservingId === item.id"
                  @click="onReserve(item)"
                  >立即预约</el-button
                >
                <el-button v-else disabled round>已结束</el-button>
              </div>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <el-empty v-else-if="!loading" :description="emptyText" />
    </div>

    <!-- 抢购成功 → 直接拉起支付弹窗 -->
    <PaymentDialog v-model="payDialogVisible" :order="createdOrder" @paid="onPaid" />

    <!-- 多个收货地址 → 参与前先选择（秒杀/预售共用） -->
    <el-dialog v-model="addrDialogVisible" title="选择收货地址" width="480px">
      <el-radio-group v-model="selectedAddrId" style="width: 100%">
        <div v-for="a in addresses" :key="a.id" class="addr-option">
          <el-radio :value="a.id">
            <span class="addr-name">{{ a.receiver }}</span>
            <span class="addr-phone">{{ maskPhone(a.phone) }}</span>
            <el-tag v-if="Number(a.isDefault) === 1" size="small" type="success" style="margin-left: 6px">默认</el-tag>
            <div class="addr-detail">{{ a.province }}{{ a.city }}{{ a.district }}{{ a.detail }}</div>
          </el-radio>
        </div>
      </el-radio-group>
      <template #footer>
        <el-button @click="addrDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="confirmAddress">确定</el-button>
      </template>
    </el-dialog>

    <!-- 预约成功 → 前往「我的订单」完成支付 -->
    <el-dialog v-model="reserveTipVisible" title="预约成功" width="380px" :show-close="false">
      <div class="reserve-tip">
        <el-icon :size="44" :color="STATUS.warning"><CircleCheck /></el-icon>
        <p>已为你锁定预售名额与价格</p>
        <p class="reserve-tip-sub">请在「我的订单」中完成支付，逾期未支付订单将自动取消</p>
      </div>
      <template #footer>
        <el-button @click="reserveTipVisible = false">留在本页</el-button>
        <el-button type="primary" @click="goOrders">去我的订单</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { nextTick, onMounted, onUnmounted, ref, computed, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CircleCheck } from '@element-plus/icons-vue'
import { seckillList, seckillKill } from '@/api/seckill'
import { presaleList, presaleReserve } from '@/api/presale'
import { addressList } from '@/api/address'
import { useUserStore } from '@/stores/user'
import PaymentDialog from '@/components/PaymentDialog.vue'
import LazyImg from '@/components/LazyImg.vue'
import ActivityChannelBar from '@/components/ActivityChannelBar.vue'
import ActivityPageBanner from '@/components/ActivityPageBanner.vue'
import { pageUrl, shareLink } from '@/utils/shareLink'
import { STATUS } from '@/utils/brandPalette'
import { maskPhone } from '@/utils/phone'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

// 两类活动各自加载，页面上按「时间线」统一组织
const allSeckills = ref([]) // 秒杀接口全量（含节气场次，供节气频道读数）
const seckillItems = ref([]) // 本页展示的秒杀场次（已剔除节气专场）
const presaleItems = ref([])
const loading = ref(false)

// 秒杀交互状态
const killingId = ref(null)
const payDialogVisible = ref(false)
const createdOrder = ref(null)
// 预售交互状态
const reservingId = ref(null)
const reserveTipVisible = ref(false)
// 多收货地址选择器（两类活动共用）
const addresses = ref([])
const addrDialogVisible = ref(false)
const selectedAddrId = ref(null)
const pendingAction = ref(null) // { type: 'KILL'|'RESERVE', item }
// 场次与品类
const activeSessionKey = ref(null)
const activeCategory = ref('ALL')

/** 商品详情「去预售预约」带来的商品定位：高亮目标卡片并滚入视口 */
const focusProductId = computed(() => {
  const v = Number(route.query.focus)
  return Number.isFinite(v) && v > 0 ? v : null
})
function scrollFocusIntoView() {
  if (!focusProductId.value) return
  const el = document.querySelector('.presale-card.is-focused')
  if (el) el.scrollIntoView({ block: 'center', behavior: 'auto' })
}

let timer = null

async function load() {
  loading.value = true
  try {
    const [sk, ps] = await Promise.all([seckillList(), presaleList()])
    allSeckills.value = sk.data || []
    // 节气场次归节气专场页（/solar-term），秒杀列表不再混入，避免同一活动两处重复
    seckillItems.value = allSeckills.value.filter((x) => x.source !== 'solar-term')
    presaleItems.value = ps.data || []
  } catch (e) {
    console.warn('[Promotions] 活动场次加载失败', e)
    allSeckills.value = []
    seckillItems.value = []
    presaleItems.value = []
  } finally {
    loading.value = false
  }
}

/**
 * 场次归并：一条时间轴统一两种形态——
 *   进行中的场（有活动正在抢）→ 秒杀模式；
 *   未来的场（活动都未开始）→ 预售模式（提前订）；
 *   已结束的场 → 结束态。
 * 场次带日期维度（今天18点场 / 明天10点场），保证时间轴按真实时间排序。
 * 内容兜底：某场缺少对应类型活动时，按实际有的类型展示。
 */
const sessions = computed(() => {
  const map = new Map()
  const add = (item, type) => {
    const d = new Date(String(item.startTime).replace(' ', 'T'))
    const hour = d.getHours()
    const dayStart = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
    const key = `${dayStart}-${hour}`
    if (!map.has(key)) {
      map.set(key, {
        key,
        hour,
        dayStart,
        label: dayLabel(d) + ' ' + hour + '点场',
        seckill: [],
        presale: [],
        minRemain: 0,
        status: 'ENDED'
      })
    }
    map.get(key)[type].push(item)
  }
  seckillItems.value.forEach((i) => add(i, 'seckill'))
  presaleItems.value.forEach((i) => add(i, 'presale'))

  const result = [...map.values()].sort((a, b) => a.dayStart - b.dayStart || a.hour - b.hour)
  for (const s of result) {
    const all = [...s.seckill, ...s.presale]
    if (all.some((i) => i.activityStatus === 'ONGOING')) s.status = 'ONGOING'
    else if (all.length && all.every((i) => i.activityStatus === 'UPCOMING')) s.status = 'UPCOMING'
    else s.status = 'ENDED'

    // 模式判定：进行中→秒杀；未来→预售；结束→结束（缺对应类型时兜底）
    if (s.status === 'ONGOING') {
      s.mode = s.seckill.length ? 'SECKILL' : 'PRESALE'
    } else if (s.status === 'UPCOMING') {
      s.mode = s.presale.length ? 'PRESALE' : 'SECKILL'
    } else {
      s.mode = 'ENDED'
    }
    // 进行中的场次页签：秒杀场显示「进行中」，预售场显示「预订中」，带上日期+小时避免多场并行时分不清是哪一场
    if (s.status === 'ONGOING') s.label = `${dayLabel(new Date(s.dayStart))} ${s.hour}点 · ${s.mode === 'PRESALE' ? '预订中' : '进行中'}`
    s.items = s.mode === 'SECKILL' ? s.seckill : s.mode === 'PRESALE' ? s.presale : all
    const remains = all.map((i) => i.remainSeconds || 0).filter((n) => n > 0)
    s.minRemain = remains.length ? Math.min(...remains) : 0
  }
  return result
})

/** 日期前缀：今天/明天/后天/昨天，其余显示 M/D */
function dayLabel(d) {
  const now = new Date()
  const t0 = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const t = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
  const diff = Math.round((t - t0) / 86400000)
  if (diff === 0) return '今天'
  if (diff === 1) return '明天'
  if (diff === 2) return '后天'
  if (diff === -1) return '昨天'
  return `${d.getMonth() + 1}/${d.getDate()}`
}

const currentSession = computed(() =>
  sessions.value.find((x) => x.key === activeSessionKey.value) || null
)
const currentMode = computed(() => currentSession.value?.mode || null)

// 品类筛选项：只保留当前场次实际拥有的品类，「全部」始终在首位；带数量让筛选效果可见
const CATEGORY_OPTIONS = [
  { label: 'ALL', name: '全部' },
  { label: 'FRESH', name: '鲜活' },
  { label: 'COLD', name: '冷藏' },
  { label: 'FROZEN', name: '冷冻' }
]
const categoryOptions = computed(() => {
  const items = currentSession.value ? currentSession.value.items : []
  return CATEGORY_OPTIONS.map((c) => ({
    ...c,
    count: c.label === 'ALL' ? items.length : items.filter((i) => i.freshnessLevel === c.label).length
  })).filter((c) => c.label === 'ALL' || c.count > 0)
})

// 当前场 + 当前品类的商品
const filteredList = computed(() => {
  const items = currentSession.value ? currentSession.value.items : []
  if (activeCategory.value === 'ALL') return items
  return items.filter((i) => i.freshnessLevel === activeCategory.value)
})

// 横幅文案随模式切换
const bannerTitle = computed(() => {
  if (currentMode.value === 'PRESALE') return '产地预售'
  if (currentMode.value === 'ENDED') return '限时促销'
  return '限时秒杀'
})
const bannerSub = computed(() => {
  if (currentMode.value === 'PRESALE') return '提前锁价 · 按需采摘 · 到点发货 · 未来场次提前订'
  if (currentMode.value === 'ENDED') return '本场已结束，看看其他场次吧'
  return '产地直发 · 手慢无 · 当前场次正在抢'
})
// 频道区读数：节气专场场次按活动行的来源标记统计（不猜标题），盲盒/预售只给入口不给数
const solarCount = computed(() => allSeckills.value.filter((x) => x.source === 'solar-term').length)
/** 频道条高亮：聚合页两种形态 → 'seckill' | 'presale'，已结束态不高亮任何频道 */
const channelActive = computed(() => (currentMode.value === 'PRESALE' ? 'presale' : currentMode.value === 'SECKILL' ? 'seckill' : ''))
/** 频道条读数直接复用本页已加载的数据，组件不再重复请求 */
const channelStats = computed(() => ({
  seckillCount: seckillItems.value.length,
  seckillOngoing: ongoingCount('SECKILL'),
  presaleCount: presaleItems.value.length,
  presaleOngoing: ongoingCount('PRESALE'),
  solarCount: solarCount.value
}))
const emptyText = computed(() => {
  if (!sessions.value.length) return '暂无促销活动，敬请期待'
  if (currentMode.value === 'PRESALE') return '该场次/品类下暂无预售商品'
  if (currentMode.value === 'SECKILL') return '该场次/品类下暂无秒杀商品'
  return '该场次已结束'
})

function goDetail(item) {
  router.push(`/product/${item.productId}`)
}

/** 频道角标读数：该形态里正在进行中的场数 */
function ongoingCount(mode) {
  const pool = mode === 'PRESALE' ? presaleItems.value : seckillItems.value
  return pool.filter((x) => x.activityStatus === 'ONGOING').length
}

function selectSession(key) {
  activeSessionKey.value = key
  activeCategory.value = 'ALL' // 切换场次后重置品类，避免新场次没有该品类而出现空列表
  syncSessionToUrl(key)
  scrollActiveTabIntoView()
  syncDocTitle()
}

/**
 * 场次对外的地址令牌：`20261103-18` 这种可读形态。
 * 内部 key 是 `${epoch毫秒}-${时}`，把毫秒戳放进投放链接既不可读又绑定本机时区，故对外只用日期+时。
 */
function sessionToken(s) {
  if (!s) return null
  const d = new Date(s.dayStart)
  const pad = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}-${pad(s.hour)}`
}

function findSessionByToken(token) {
  const want = String(token)
  return sessions.value.find((s) => sessionToken(s) === want) || null
}

/** 切场即回写地址：复制当前地址=复制屏幕上这一场，回退与直接打开都落同一场 */
function syncSessionToUrl(key) {
  const token = sessionToken(sessions.value.find((s) => s.key === key))
  if (!token || token === route.query.session) return
  router.replace({ path: '/promotion', query: { ...route.query, session: token } })
}

function sessionHref() {
  if (!currentSession.value) return ''
  const query = { ...route.query, session: sessionToken(currentSession.value) }
  return pageUrl(router.resolve({ path: '/promotion', query }).href)
}

async function copySessionLink() {
  const href = sessionHref()
  if (!href) return
  await shareLink(ElMessage, href, '本场次链接')
}

/** 把选中页签滚入可视区：页签可横向滚动，默认选中项可能落在可视区外（如秒杀入口命中第 5 个页签） */
function scrollActiveTabIntoView() {
  nextTick(() => {
    const el = document.querySelector('.session-item.active')
    if (el && el.scrollIntoView) el.scrollIntoView({ inline: 'center', block: 'nearest' })
  })
}

/** 标签页标题带上落到的场次：从分享链接进来的人，第一件事是知道自己落在哪一场 */
function syncDocTitle() {
  const s = currentSession.value
  document.title = s ? `${s.label} · 活动 - 鲜达生鲜` : '活动 - 鲜达生鲜'
}

function startTicker() {
  clearInterval(timer)
  timer = setInterval(() => {
    let changed = false
    for (const item of [...seckillItems.value, ...presaleItems.value]) {
      if (item.remainSeconds > 0) {
        item.remainSeconds -= 1
        changed = true
      }
    }
    if (!changed) {
      clearInterval(timer)
    }
  }, 1000)
}

// ---------- 收货地址前置（秒杀/预售共用） ----------
async function resolveAddressThen(action, item) {
  let addrs = []
  try {
    const addrRes = await addressList()
    addrs = addrRes.data || []
  } catch (e) {
    // 地址接口异常时不阻塞，走后端默认地址逻辑
  }
  if (addrs.length === 0) {
    const text = action === 'KILL' ? '秒杀下单需要使用收货地址' : '预售预约需要使用收货地址'
    try {
      await ElMessageBox.confirm(`还没有收货地址，${text}，是否现在去添加？`, '提示', {
        type: 'warning',
        confirmButtonText: '去添加',
        cancelButtonText: '取消'
      })
      // 带上意图与来源：个人中心自动打开新增地址弹窗，保存后返回本页继续参与
      router.push({ path: '/profile', query: { addAddress: '1', from: route.fullPath } })
    } catch (e) {
      // 用户取消：不参与
    }
    return
  }
  if (addrs.length > 1) {
    addresses.value = addrs
    selectedAddrId.value = (addrs.find((a) => Number(a.isDefault) === 1) || addrs[0]).id
    pendingAction.value = { type: action, item }
    addrDialogVisible.value = true
    return
  }
  execute(action, item, addrs[0].id)
}

function confirmAddress() {
  addrDialogVisible.value = false
  const pending = pendingAction.value
  const addressId = selectedAddrId.value
  pendingAction.value = null
  if (pending && addressId) {
    execute(pending.type, pending.item, addressId)
  }
}

async function execute(action, item, addressId) {
  if (action === 'KILL') {
    killingId.value = item.id
    try {
      const res = await seckillKill(item.id, addressId)
      createdOrder.value = res.data
      payDialogVisible.value = true
      await load() // 刷新库存/进度
    } catch (e) {
      // 限购/售罄等错误由拦截器统一提示
    } finally {
      killingId.value = null
    }
  } else {
    reservingId.value = item.id
    try {
      await presaleReserve(item.id, addressId)
      reserveTipVisible.value = true
      await load()
    } catch (e) {
      // 限购/售罄等错误由拦截器统一提示
    } finally {
      reservingId.value = null
    }
  }
}

function onKill(item) {
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  resolveAddressThen('KILL', item)
}

function onReserve(item) {
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  resolveAddressThen('RESERVE', item)
}

function onPaid() {
  payDialogVisible.value = false
  ElMessage.success('抢购并支付成功')
  router.push('/orders')
}

function goOrders() {
  reserveTipVisible.value = false
  router.push('/orders')
}

function imgClass(item) {
  return {
    'img-fresh': item.freshnessLevel === 'FRESH',
    'img-cold': item.freshnessLevel === 'COLD',
    'img-frozen': item.freshnessLevel === 'FROZEN'
  }
}
function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}
function formatDate(t) {
  if (!t) return '待定'
  return String(t).slice(0, 10)
}
function formatCountdown(sec) {
  if (!sec || sec <= 0) return '00:00'
  // 预售场次可能跨天（remainSeconds 可达数十万秒），超过 24 小时改按「X天X小时」展示，
  // 避免出现 71:10:56 这类看起来像故障的时分秒
  if (sec >= 86400) {
    const d = Math.floor(sec / 86400)
    const h = Math.floor((sec % 86400) / 3600)
    return `${d}天${h}小时`
  }
  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  const s = sec % 60
  const pad = (n) => String(n).padStart(2, '0')
  return h > 0 ? `${pad(h)}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`
}

/**
 * 选中场次：`?session=` 深链最优先，其次入口指定模式，否则「秒杀进行中 → 预售预订中 → 第一个未来的场 → 第一场」。
 * onMounted 与同页切换 ?type= / ?session= 共用，避免已停留本页时点顶部入口不换场。
 */
function applyEntrySession() {
  const ss = sessions.value
  // 深链优先：?session= 命中某一场就落那一场，形态由该场自身 mode 决定，不需要 ?type=
  if (route.query.session) {
    const hit = findSessionByToken(route.query.session)
    if (hit) {
      if (activeSessionKey.value !== hit.key) activeCategory.value = 'ALL'
      activeSessionKey.value = hit.key
      scrollActiveTabIntoView()
      syncDocTitle()
      return
    }
    ElMessage.warning('链接指向的场次已不在当前排期里，已落到默认场次')
  }
  const ongoingSeckill = ss.find((s) => s.status === 'ONGOING' && s.mode === 'SECKILL')
  const ongoingPresale = ss.find((s) => s.status === 'ONGOING' && s.mode === 'PRESALE')
  const upcoming = ss.find((s) => s.status === 'UPCOMING')
  const wantPresale = route.query.type === 'presale'
  const wantSeckill = route.query.type === 'seckill'
  // 入口语义必须落到对应模式的场次：否则秒杀入口会选中仅含预售商品的场次，
  // 页面横幅写成「产地预售」，两个入口内容完全一致。
  const seckillPool = ss.filter((s) => s.mode === 'SECKILL')
  const presalePool = ss.filter((s) => s.mode === 'PRESALE')
  let target = null
  if (wantSeckill) {
    target =
      ongoingSeckill ||
      seckillPool.find((s) => s.status === 'UPCOMING') ||
      seckillPool[0] ||
      ss[0]
  } else if (wantPresale) {
    // 预售入口优先落「预订中」场（可立即预约），而非只能「抢先看」的未来场
    target =
      ongoingPresale ||
      presalePool.find((s) => s.status === 'UPCOMING') ||
      presalePool[0] ||
      upcoming ||
      ss[0]
  } else target = ongoingSeckill || ongoingPresale || upcoming || ss[0]
  activeSessionKey.value = target?.key ?? null
  syncSessionToUrl(target?.key) // 默认落场也要写进地址，否则「进来没点过」的页面复制不到自己
  scrollActiveTabIntoView()
  syncDocTitle()
}

onMounted(async () => {
  await load()
  applyEntrySession()
  startTicker()
  // 深链定位到目标场次后，把「去预售预约」指定的那件商品滚入视口
  await nextTick()
  scrollFocusIntoView()
})

// 已停留本页时点顶部「秒杀/预售」入口、或分享链接落到另一场，都只改 query 不重新挂载，需按参数变化重新落场
watch(
  () => [route.query.type, route.query.session],
  () => applyEntrySession()
)

onUnmounted(() => clearInterval(timer))
</script>

<style scoped>
/* 横幅与频道区样式已抽到共用组件（ActivityPageBanner / ActivityChannelBar，四个活动页共用） */

/* ===== 场次时间轴 ===== */
.session-bar {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  padding: 4px 2px 10px;
  margin-bottom: 4px;
}

.session-deeplink {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: -4px 0 10px;
}

.dl-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.session-item {
  flex-shrink: 0;
  min-width: 96px;
  padding: 8px 14px;
  border-radius: 8px;
  background: var(--bg-card);
  border: 1px solid var(--border-1);
  text-align: center;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.session-item:hover {
  border-color: var(--brand-price);
}
.session-item.mode-presale:hover {
  border-color: var(--brand-accent);
}

.session-item.active {
  background: linear-gradient(135deg, var(--brand-price), var(--brand-price-deep));
  border-color: var(--brand-price-deep);
  color: var(--text-invert);
}
.session-item.mode-presale.active {
  background: linear-gradient(135deg, var(--brand-accent), var(--brand-accent-deep));
  border-color: var(--brand-accent-deep);
}

.session-item.ended {
  opacity: 0.55;
}

.session-name {
  display: block;
  font-weight: 600;
  font-size: var(--fs-base);
}

.session-time {
  display: block;
  font-size: var(--fs-xs);
  margin-top: 2px;
  font-variant-numeric: tabular-nums;
}

.session-item.active .session-time {
  color: var(--red-tint);
}
.session-item.ongoing .session-time {
  color: var(--brand-price);
}
.session-item.mode-presale.ongoing .session-time {
  color: var(--el-color-warning-dark-2);
}
.session-item.active.ongoing .session-time {
  color: var(--text-invert);
}

/* ===== 品类 tab ===== */
.category-tabs {
  margin-bottom: 16px;
}
.category-tabs .cat-count {
  opacity: 0.6;
}

/* ===== 服务信任标签 ===== */
.service-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 6px 0 2px;
}

.svc-tag {
  font-size: 11px;
  color: var(--text-4);
  border: 1px solid var(--border-1);
  border-radius: 4px;
  padding: 1px 6px;
  line-height: 1.6;
}

.svc-tag.cold {
  color: var(--teal-600);
  border-color: var(--teal-border);
  background: var(--teal-tint-bg);
}

.mine-tag {
  margin-left: 6px;
  vertical-align: middle;
}

/* ===== 地址选择弹窗 ===== */
.addr-option {
  padding: 10px 12px;
  border: 1px solid var(--border-1);
  border-radius: 8px;
  margin-bottom: 10px;
}

.addr-option:hover {
  border-color: var(--brand-price);
}

.addr-option :deep(.el-radio) {
  width: 100%;
  align-items: flex-start;
}

.addr-option :deep(.el-radio__label) {
  width: 100%;
  line-height: 1.6;
}

.addr-name {
  font-weight: 600;
}

.addr-phone {
  color: var(--text-4);
  margin-left: 8px;
  font-size: var(--fs-sm);
}

.addr-detail {
  color: var(--text-2);
  font-size: var(--fs-sm);
  margin-top: 2px;
}

/* ===== 卡片（秒杀红 / 预售橙） ===== */
.seckill-card,
.presale-card {
  margin-bottom: 16px;
  overflow: hidden;
}

/* 从商品详情「去预售预约」深链定位过来的目标商品 */
.presale-card.is-focused {
  box-shadow: 0 0 0 2px rgba(13, 128, 54, 0.35);
}

.seckill-card.ended,
.presale-card.ended {
  opacity: 0.6;
}

.card-image {
  aspect-ratio: 16 / 10;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  cursor: pointer;
  padding: 12px;
  border-radius: var(--radius-sm);
  overflow: hidden;
}

.card-image .emoji {
  font-size: 72px;
}

.card-image .prod-img {
  width: 100%;
  height: 100%;
  border-radius: var(--radius-sm);
  display: block;
  transition: transform 0.35s var(--ease-spring);
}
.seckill-card:hover .card-image .prod-img {
  transform: scale(1.05);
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

.cold-tag {
  position: absolute;
  top: 10px;
  left: 10px;
}

/* 秒杀角标：红底白字，与「冷链」分居两侧（节气角标仅当数据仍带来源时兜底显示） */
.seckill-tag {
  position: absolute;
  top: 10px;
  right: 10px;
  background: var(--brand-price);
  border-color: var(--brand-price);
}

/* 节气角标：与「冷链」分居两侧，避免两个角标叠在一起看不清 */
.solar-tag {
  position: absolute;
  top: 10px;
  right: 10px;
  background: var(--brand-accent-deep);
  border-color: var(--brand-accent-deep);
}

/* 频道区样式已抽到共用组件 components/ActivityChannelBar.vue（四个活动页共用） */

.card-body {
  padding: 12px 14px 14px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-1);
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.card-title:hover {
  color: var(--el-color-primary);
}

.card-sub {
  font-size: var(--fs-xs);
  color: var(--brand-price);
  margin: 4px 0 8px;
}

.presale-card .card-sub {
  color: var(--el-color-warning-dark-2);
}

.price-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 10px;
}

.seckill-price {
  color: var(--brand-price);
  font-size: var(--fs-2xl);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.presale-price {
  color: var(--brand-accent-deep);
  font-size: var(--fs-2xl);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.original-price {
  font-size: var(--fs-sm);
  color: var(--text-4);
}

.progress-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}

.progress-row .el-progress {
  flex: 1;
}

.progress-text {
  font-size: var(--fs-xs);
  color: var(--text-4);
  white-space: nowrap;
}

.info-row {
  display: flex;
  gap: 14px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-bottom: 10px;
}

.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.countdown {
  font-size: var(--fs-xs);
  color: var(--text-2);
}

.countdown span {
  color: var(--brand-price);
  font-weight: 700;
  font-family: 'DIN Alternate', monospace;
}

.presale-card .countdown span {
  color: var(--brand-accent-deep);
}

/* ===== 预约成功弹窗 ===== */
.reserve-tip {
  text-align: center;
  padding: 10px 0 4px;
}

.reserve-tip p {
  margin: 8px 0 0;
  font-size: 15px;
  font-weight: 600;
}

/* 特异性 (0,2,1) 高于 .reserve-tip p (0,1,1)，无需 !important 即可覆盖 15px/600 */
.reserve-tip p.reserve-tip-sub {
  font-size: 12px;
  font-weight: 400;
  color: var(--text-4);
}

/* 固定三列网格：任何场次都稳定三列（不足 3 个居中），杜绝第三卡换行散架。
   双类名 .el-col.el-col 将特异性提至 (0,3,0)，稳赢 Element 的 el-col-xs-N (0,2,0)，无需 !important */
.promo-grid {
  justify-content: center;
}
.promo-grid :deep(.el-col.el-col) {
  flex: 0 0 calc(33.333% - 12px);
  width: calc(33.333% - 12px);
  max-width: none;
}
@media (max-width: 992px) {
  .promo-grid :deep(.el-col.el-col) {
    flex: 0 0 calc(50% - 9px);
    width: calc(50% - 9px);
  }
}
@media (max-width: 640px) {
  .promo-grid :deep(.el-col.el-col) {
    flex: 0 0 100%;
    width: 100%;
  }
}
@media (max-width: 560px) {
  .promo-banner {
    padding: 24px 20px;
  }
  .promo-banner h1 {
    font-size: var(--fs-2xl);
  }
  .session-bar {
    overflow-x: auto;
    flex-wrap: nowrap;
    scrollbar-width: none;
  }
  .session-bar::-webkit-scrollbar {
    display: none;
  }
  .session-item {
    flex: none;
    white-space: nowrap;
  }
}
</style>
