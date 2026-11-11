<template>
  <div class="solar-page page-container">
    <!-- ===== 页头：当前节气上下文（由后端按公历当天算出，与演示镜像同一张节气表）。
         横幅用四页统一的 ActivityPageBanner 几何；季节渐变经 theme 类带入。
         与其他活动页一致：单容器包住横幅+频道条+列表，section 不再各带 page-container 内边距
         （此前三段各 20px 叠加，横幅与频道条之间多出一条空隙）。 ===== -->
    <section>
      <!-- 首屏就绪前渲染同几何骨架屏：避免兜底横幅（00:00:00 / 共 0 场 / 默认橙渐变）闪一帧 -->
      <div v-if="!ready" class="act-banner banner-skeleton" aria-hidden="true">
        <div class="ab-main">
          <el-skeleton animated style="width: 220px">
            <template #template>
              <el-skeleton-item variant="rect" style="width: 110px; height: 22px; border-radius: 11px; margin-bottom: 12px" />
              <el-skeleton-item variant="h1" style="width: 220px; height: 30px" />
              <el-skeleton-item variant="text" style="width: 280px; margin-top: 10px" />
            </template>
          </el-skeleton>
        </div>
        <div class="ab-aside">
          <el-skeleton animated style="width: 150px">
            <template #template>
              <el-skeleton-item variant="text" style="width: 80px; margin-bottom: 8px" />
              <el-skeleton-item variant="rect" style="width: 150px; height: 34px; border-radius: 6px" />
            </template>
          </el-skeleton>
        </div>
      </div>
      <ActivityPageBanner
        v-else
        :theme="bannerTheme"
        :title="data.displayName || '节气秒杀专场'"
        :subtitle="data.tip"
      >
        <template #kicker>
          <el-tag size="small" effect="plain" round>鲜达 · 时令专场</el-tag>
          <span>{{ data.seasonLabel }}令 · 下一个节气 {{ data.nextTermName }}</span>
        </template>
        <template #aside>
          <div class="ab-count-label">{{ anyOngoing ? '本场距结束' : '开抢倒计时' }}</div>
          <div class="ab-count">
            <i>{{ clock.h }}</i><em>:</em><i>{{ clock.m }}</i><em>:</em><i>{{ clock.s }}</i>
          </div>
          <div>共 {{ items.length }} 场 · 每人限购 {{ limitText }}</div>
        </template>
      </ActivityPageBanner>
    </section>

    <!-- ===== 活动域频道条：四个活动页统一 UI（本页高亮「节气专场」） ===== -->
    <section>
      <ActivityChannelBar active="solar-term" />
    </section>

    <!-- ===== 专场场次 ===== -->
    <section>
      <el-card class="custom-card list-card" shadow="never" v-loading="loading">
        <template #header>
          <div class="list-head">
            <span class="list-title">{{ data.termName || '当季' }} · 时令直降</span>
            <span class="list-sub">这些场次由商家采纳「活动推荐 · 节气推荐」生成，按 {{ data.termName || '当季' }} 的时令品类投放</span>
          </div>
        </template>

        <!-- 场次时间轴：与秒杀页同款页签（进行中带结束倒计时 / 即将开抢 / 已结束），点击切换场次 -->
        <div class="session-bar" v-if="solarSessions.length > 1">
          <div
            v-for="s in solarSessions"
            :key="s.key"
            class="session-item"
            :class="{
              active: currentSolarSession && s.key === currentSolarSession.key,
              ongoing: s.status === 'ONGOING',
              ended: s.status === 'ENDED'
            }"
            @click="activeSolarSession = s.key"
          >
            <span class="session-name">{{ s.label }}</span>
            <span class="session-time">
              <template v-if="s.status === 'ONGOING'">{{ fmtCountdown(s.minRemain) }}</template>
              <template v-else-if="s.status === 'UPCOMING'">即将开抢</template>
              <template v-else>已结束</template>
            </span>
          </div>
        </div>

        <el-row :gutter="16" class="solar-grid" v-if="shownItems.length">
          <el-col v-for="item in shownItems" :key="item.id" :xs="24" :sm="12" :md="8">
            <el-card class="solar-card custom-card" shadow="hover" :class="{ ended: item.activityStatus === 'ENDED' }">
              <div class="card-image" @click="goDetail(item)">
                <LazyImg :src="item.productImage" class="prod-img" alt="" />
                <el-tag class="solar-tag" size="small" effect="dark" round>节气</el-tag>
                <el-tag v-if="item.coldChainRequired === 1" class="cold-tag" size="small" effect="plain" round>冷链</el-tag>
              </div>
              <div class="card-body">
                <div class="card-title" @click="goDetail(item)">
                  {{ item.productName }}
                  <el-tag v-if="item.myKilledCount > 0" size="small" type="danger" effect="plain" round class="mine-tag">
                    我已抢 {{ item.myKilledCount }} 件
                  </el-tag>
                </div>
                <div class="card-sub">{{ item.title }}</div>
                <div class="price-row">
                  <span class="solar-price">¥{{ fmt(item.seckillPrice) }}</span>
                  <del class="original-price">¥{{ fmt(item.originalPrice) }}</del>
                  <el-tag type="danger" size="small" effect="dark" round>
                    直降 {{ fmt(Math.max(0, Number(item.originalPrice || 0) - Number(item.seckillPrice || 0))) }} 元
                  </el-tag>
                </div>
                <div class="progress-row">
                  <el-progress :percentage="item.progressPercent" :stroke-width="12" :color="STATUS.danger" :show-text="false" />
                  <span class="progress-text">
                    已抢 {{ item.progressPercent }}% · 限量 {{ (item.soldCount || 0) + (item.seckillStock || 0) }} 件
                  </span>
                </div>
                <div class="card-foot">
                  <div class="countdown">
                    <template v-if="item.activityStatus === 'ONGOING'">距结束 <span>{{ fmtCountdown(item.remainSeconds) }}</span></template>
                    <template v-else-if="item.activityStatus === 'UPCOMING'">距开始 <span>{{ fmtCountdown(item.remainSeconds) }}</span></template>
                    <template v-else>活动已结束</template>
                  </div>
                  <el-button v-if="item.activityStatus === 'ONGOING'" type="danger" round :loading="killingId === item.id" @click="onKill(item)">
                    立即抢购
                  </el-button>
                  <el-button v-else-if="item.activityStatus === 'UPCOMING'" type="warning" round @click="goDetail(item)">抢先看</el-button>
                  <el-button v-else disabled round>已结束</el-button>
                </div>
              </div>
            </el-card>
          </el-col>
        </el-row>

        <el-empty v-else-if="!loading" description="这一季还没有商家上架时令场次">
          <template #description>
            <p class="empty-title">当前节气：{{ data.displayName || '—' }}</p>
            <p class="empty-sub">商家在「活动推荐 · 节气推荐」里采纳后，场次会自动出现在这里并带上「节气」角标</p>
          </template>
          <el-button type="primary" round @click="$router.push('/promotion?type=seckill')">去看全部秒杀</el-button>
        </el-empty>
      </el-card>
    </section>

    <!-- 参与前选择收货地址（与限时促销页同流程） -->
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

    <PaymentDialog v-model="payDialogVisible" :order="createdOrder" @paid="onPaid" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { solarTermSeckill, seckillKill } from '@/api/seckill'
import { addressList } from '@/api/address'
import { useUserStore } from '@/stores/user'
import PaymentDialog from '@/components/PaymentDialog.vue'
import LazyImg from '@/components/LazyImg.vue'
import ActivityChannelBar from '@/components/ActivityChannelBar.vue'
import ActivityPageBanner from '@/components/ActivityPageBanner.vue'
import { STATUS } from '@/utils/brandPalette'
import { maskPhone } from '@/utils/phone'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const data = ref({})
const items = computed(() => data.value.items || [])
const loading = ref(false)
/** 首屏数据是否就绪：未就绪前横幅出骨架屏，防止兜底值闪一帧 */
const ready = ref(false)
const killingId = ref(null)
const payDialogVisible = ref(false)
const createdOrder = ref(null)
const addrDialogVisible = ref(false)
const addresses = ref([])
const selectedAddrId = ref(null)
const pendingItem = ref(null)

let timer = null
const clock = ref({ h: '00', m: '00', s: '00' })

const anyOngoing = computed(() => items.value.some((x) => x.activityStatus === 'ONGOING'))
/** 24 节气 → 横幅主题类（--grad-* 渐变令牌见 index.css）；未命中回落四季 season-* 兜底色 */
const TERM_THEME = {
  立春: 'lichun', 雨水: 'yushui', 惊蛰: 'jingzhe', 春分: 'chunfen', 清明: 'qingming', 谷雨: 'guyu',
  立夏: 'lixia', 小满: 'xiaoman', 芒种: 'mangzhong', 夏至: 'xiazhi', 小暑: 'xiaoshu', 大暑: 'dashu',
  立秋: 'liqiu', 处暑: 'chushu', 白露: 'bailu', 秋分: 'qiufen', 寒露: 'hanlu', 霜降: 'shuangjiang',
  立冬: 'lidong', 小雪: 'xiaoxue', 大雪: 'daxue', 冬至: 'dongzhi', 小寒: 'xiaohan', 大寒: 'dahan'
}
/** 横幅主题：每个节气一段专属渐变，缺 termName 时按季分配色兜底 */
const bannerTheme = computed(() => {
  const term = TERM_THEME[data.value.termName]
  return 'solar ' + (term ? 'term-' + term : 'season-' + (data.value.season || 'AUTUMN'))
})
const limitText = computed(() => {
  const set = [...new Set(items.value.map((x) => x.limitPerUser).filter((v) => Number(v) > 0))]
  return set.length === 1 ? `${set[0]} 件` : `${set.join(' / ') || 1} 件`
})
/** 页头倒计时盯最早结束的进行中场次，没有进行中的就盯最近一场将开始 */
const tickerTarget = computed(() => {
  const ongoing = items.value.filter((x) => x.activityStatus === 'ONGOING').sort((a, b) => a.remainSeconds - b.remainSeconds)
  if (ongoing.length) return ongoing[0]
  const upcoming = items.value.filter((x) => x.activityStatus === 'UPCOMING').sort((a, b) => a.remainSeconds - b.remainSeconds)
  return upcoming.length ? upcoming[0] : null
})

async function load() {
  loading.value = true
  try {
    const res = await solarTermSeckill()
    data.value = res.data || {}
  } catch (e) {
    data.value = {}
  } finally {
    loading.value = false
    ready.value = true
    tick()
  }
}

function tick() {
  const sec = tickerTarget.value ? Number(tickerTarget.value.remainSeconds || 0) : 0
  const pad = (n) => String(n).padStart(2, '0')
  clock.value = { h: pad(Math.floor(sec / 3600)), m: pad(Math.floor((sec % 3600) / 60)), s: pad(sec % 60) }
  // 秒级递减：接口给的 remainSeconds 是取回时刻的快照，本地往下走，跨过 0 时重新拉一次
  if (tickerTarget.value) {
    tickerTarget.value.remainSeconds = Math.max(0, sec - 1)
    if (sec <= 0) load()
  }
}

function fmt(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

function fmtCountdown(sec) {
  if (!sec || sec <= 0) return '00:00'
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

/** 日期前缀：今天/明天/昨天，其余显示 M/D（与秒杀页 dayLabel 同口径） */
function dayLabel(d) {
  const now = new Date()
  const t0 = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const t = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
  const diff = Math.round((t - t0) / 86400000)
  if (diff === 0) return '今天'
  if (diff === 1) return '明天'
  if (diff === -1) return '昨天'
  return `${d.getMonth() + 1}/${d.getDate()}`
}

/**
 * 场次时间轴：节气场次与秒杀同一套机制（限时限量、到点开抢），
 * 按「日期+小时」归并成场次页签，进行中给最短结束倒计时，与秒杀页 session-bar 同款交互。
 */
const solarSessions = computed(() => {
  const map = new Map()
  for (const item of items.value) {
    const d = new Date(String(item.startTime).replace(' ', 'T'))
    const dayStart = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime()
    const key = `${dayStart}-${d.getHours()}`
    if (!map.has(key)) map.set(key, { key, dayStart, hour: d.getHours(), items: [], status: 'ENDED', minRemain: 0 })
    map.get(key).items.push(item)
  }
  const list = [...map.values()].sort((a, b) => a.dayStart - b.dayStart || a.hour - b.hour)
  for (const s of list) {
    s.label = `${dayLabel(new Date(s.dayStart))} ${s.hour}点场`
    if (s.items.some((i) => i.activityStatus === 'ONGOING')) s.status = 'ONGOING'
    else if (s.items.every((i) => i.activityStatus === 'UPCOMING')) s.status = 'UPCOMING'
    const remains = s.items.map((i) => i.remainSeconds || 0).filter((n) => n > 0)
    s.minRemain = remains.length ? Math.min(...remains) : 0
  }
  return list
})

/** 选中场次：默认盯进行中的第一场，没有则第一场；点页签切换 */
const activeSolarSession = ref(null)
const currentSolarSession = computed(
  () =>
    solarSessions.value.find((s) => s.key === activeSolarSession.value) ||
    solarSessions.value.find((s) => s.status === 'ONGOING') ||
    solarSessions.value[0] ||
    null
)
const shownItems = computed(() => (currentSolarSession.value ? currentSolarSession.value.items : items.value))

function goDetail(item) {
  router.push(`/product/${item.productId}`)
}

async function onKill(item) {
  // 提交守卫：killingId 原本在 executeKill 才赋值，前置 await addressList() 期间
  // 按钮仍可重复点击，会并发创建多笔秒杀单。这里先把当前商品标记为提交中。
  if (killingId.value) return
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  killingId.value = item.id
  let addrs = []
  try {
    addrs = (await addressList()).data || []
  } catch (e) {
    // 地址接口异常时不阻塞，走后端默认地址逻辑
  }
  if (addrs.length === 0) {
    killingId.value = null
    try {
      await ElMessageBox.confirm('还没有收货地址，秒杀下单需要使用收货地址，是否现在去添加？', '提示', {
        type: 'warning',
        confirmButtonText: '去添加',
        cancelButtonText: '取消'
      })
      router.push({ path: '/profile', query: { addAddress: '1', from: route.fullPath } })
    } catch (e) {
      // 用户取消：不参与
    }
    return
  }
  if (addrs.length > 1) {
    killingId.value = null
    addresses.value = addrs
    selectedAddrId.value = (addrs.find((a) => Number(a.isDefault) === 1) || addrs[0]).id
    pendingItem.value = item
    addrDialogVisible.value = true
    return
  }
  executeKill(item, addrs[0].id)
}

function confirmAddress() {
  const item = pendingItem.value
  const addressId = selectedAddrId.value
  addrDialogVisible.value = false
  pendingItem.value = null
  if (item && addressId) executeKill(item, addressId)
}

async function executeKill(item, addressId) {
  killingId.value = item.id
  try {
    const res = await seckillKill(item.id, addressId)
    createdOrder.value = res.data
    payDialogVisible.value = true
    await load()
  } catch (e) {
    // 限购/售罄/冷链门槛等错误由拦截器统一提示
  } finally {
    killingId.value = null
  }
}

function onPaid() {
  payDialogVisible.value = false
  ElMessage.success('抢购并支付成功')
  router.push('/orders')
}

onMounted(() => {
  load()
  timer = setInterval(tick, 1000)
})
onUnmounted(() => clearInterval(timer))
</script>

<style scoped>
/* 页面外壳与其他活动页一致：仅用全局 .page-container 的 20px 内边距 */

/* 页头横幅样式已抽到共用组件 components/ActivityPageBanner.vue（四个活动页统一几何） */

/* 首屏骨架横幅：与 ActivityPageBanner 同几何（min-height/圆角/内边距/下边距），加载时不跳版 */
.banner-skeleton {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  box-sizing: border-box;
  min-height: 144px;
  padding: 30px 32px;
  margin-bottom: 18px;
  background: var(--bg-card);
  border: 1px solid var(--border-1);
  border-radius: var(--radius-lg);
}

/* ===== 列表 ===== */
.list-card {
  margin-top: 16px;
}
.list-head {
  display: flex;
  align-items: baseline;
  gap: 12px;
  flex-wrap: wrap;
}
.list-title {
  font-size: var(--fs-lg);
  font-weight: 700;
}
.list-sub {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.solar-grid {
  margin-top: 8px;
}

/* 场次时间轴页签：与秒杀页 session-bar 同款几何，选中态走品牌绿（节气会场色） */
.session-bar {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  padding: 2px 2px 10px;
  margin-bottom: 8px;
  scrollbar-width: none;
}
.session-bar::-webkit-scrollbar {
  display: none;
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
  border-color: var(--brand-green);
}
.session-item.active {
  background: linear-gradient(135deg, var(--green-mid), var(--brand-green-deep));
  border-color: var(--brand-green-deep);
  color: var(--text-invert);
}
.session-item.ended {
  opacity: 0.55;
}
.session-name {
  display: block;
  font-size: var(--fs-sm);
  font-weight: 600;
}
.session-time {
  display: block;
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-top: 2px;
  font-variant-numeric: tabular-nums;
}
.session-item.active .session-time {
  color: rgba(255, 255, 255, 0.85);
}

.solar-card {
  margin-bottom: 16px;
}
.solar-card.ended {
  opacity: 0.62;
}
.card-image {
  position: relative;
  height: 180px;
  border-radius: var(--radius-md);
  overflow: hidden;
  cursor: pointer;
}
.prod-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.solar-tag {
  position: absolute;
  top: 8px;
  left: 8px;
  background: var(--brand-accent-deep);
  border-color: var(--brand-accent-deep);
}
.cold-tag {
  position: absolute;
  top: 8px;
  right: 8px;
}
.card-body {
  padding-top: 8px;
}
.card-title {
  font-size: var(--fs-base);
  font-weight: 600;
  cursor: pointer;
}
.mine-tag {
  margin-left: 6px;
}
.card-sub {
  margin: 4px 0 8px;
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.price-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}
.solar-price {
  font-size: var(--fs-xl);
  font-weight: 700;
  color: var(--brand-price);
}
.original-price {
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.progress-row {
  margin: 12px 0;
}
.progress-text {
  display: block;
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.countdown {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.countdown span {
  font-weight: 700;
  color: var(--brand-price);
}
.empty-title {
  font-size: var(--fs-base);
  font-weight: 600;
}
.empty-sub {
  font-size: var(--fs-sm);
  color: var(--text-3);
}

/* ===== 地址选择 ===== */
.addr-option {
  padding: 8px 0;
  border-bottom: 1px dashed var(--border-1);
}
.addr-name {
  font-weight: 600;
  margin-right: 8px;
}
.addr-phone {
  color: var(--text-3);
}
.addr-detail {
  font-size: var(--fs-sm);
  color: var(--text-3);
  margin-top: 2px;
}
</style>
