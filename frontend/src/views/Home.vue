<template>
  <div class="home-page">
    <!-- 顶部横幅 -->
    <section class="hero fresh-gradient">
      <!-- 品牌纹样：圆点网格 + 巨型叶形水印 + 漂浮蔬果 -->
      <div class="hero-pattern" />
      <svg class="hero-leaf" viewBox="0 0 48 48" fill="none" aria-hidden="true">
        <path
          d="M24 11C32.5 16.5 36.5 26 33.5 33C30.5 40 17.5 40 14.5 33C11.5 26 15.5 16.5 24 11Z"
          stroke="#fff"
          stroke-width="1.2"
          opacity="0.5"
        />
        <path d="M24 13.5V36.5" stroke="#fff" stroke-width="1.2" opacity="0.5" />
      </svg>
      <!-- 品牌生鲜风格：漂浮蔬果装饰（纯视觉，不参与读屏） -->
      <div class="hero-deco deco-1" aria-hidden="true">🥬</div>
      <div class="hero-deco deco-2" aria-hidden="true">🍎</div>
      <div class="hero-deco deco-3" aria-hidden="true">🦐</div>
      <div class="hero-inner">
        <span class="hero-badge"><i class="hero-badge-dot" />产地直采 · 全程冷链</span>
        <h1>半小时达，<span class="hero-em">鲜</span>到家</h1>
        <p class="hero-tagline">鲜达生鲜 · 产地直采 · 冷链直达 · 新鲜不隔夜</p>
        <!-- 配送承诺条：能力口径常驻；有地址时再补一句按配送区域判定的时效结论 -->
        <div class="hero-delivery">
          <span class="hd-cap"><el-icon><Van /></el-icon>半小时达</span>
          <span class="hd-text">承诺时效内送达 · 超时按规则补偿 · 运力不足提前预警</span>
          <template v-if="delivery.state === 'halfhour'">
            <span class="hd-sep">·</span>
            <span class="hd-local hd-ok">你的地址 {{ delivery.place }} 在覆盖区内</span>
          </template>
          <template v-else-if="delivery.state === 'standard'">
            <span class="hd-sep">·</span>
            <span class="hd-local">你的地址 {{ delivery.place }} 支持配送（标准配送）</span>
          </template>
          <template v-else-if="delivery.state === 'unsupported'">
            <span class="hd-sep">·</span>
            <span class="hd-local hd-bad">你的地址 {{ delivery.place }} 暂不支持配送</span>
          </template>
        </div>
        <div class="hero-actions" v-if="!userStore.isLoggedIn">
          <el-button type="primary" size="large" round class="hero-cta" @click="$router.push('/login')"
            >立即登录选购</el-button
          >
          <el-button size="large" round class="hero-btn-ghost" @click="$router.push('/products')"
            >先逛逛</el-button
          >
        </div>
        <div class="hero-actions" v-else>
          <el-button type="primary" size="large" round class="hero-cta" @click="$router.push('/products')"
            >开始购物</el-button
          >
          <el-button size="large" round class="hero-btn-ghost" @click="$router.push('/promotion?type=seckill')"
            >去秒杀</el-button
          >
        </div>
        <!-- 品牌数据带 -->
        <div class="hero-stats">
          <div class="hero-stat" v-for="s in heroStats" :key="s.label">
            <span class="hero-stat-value">{{ s.value }}</span>
            <span class="hero-stat-label">{{ s.label }}</span>
          </div>
        </div>
      </div>
    </section>

    <!-- 新鲜度分级快捷入口：三级温区一屏直达，点进去落商品列表并带筛选 -->
    <section class="page-container freshness-entry">
      <div class="fresh-strip custom-card">
        <div class="fresh-strip-head">
          <h2 class="fresh-strip-title">按新鲜度选购</h2>
          <span class="fresh-strip-sub">三级温区标准 · 保质期透明可查</span>
        </div>
        <div class="fresh-options">
          <button
            v-for="f in freshnessOptions"
            :key="f.level"
            type="button"
            class="fresh-option"
            @click="goFreshness(f)"
          >
            <span class="fo-dot" :class="'fo-' + f.level.toLowerCase()" />
            <span class="fo-name">{{ f.name }}</span>
            <span class="fo-desc">{{ f.desc }}</span>
            <span class="fo-arrow">→</span>
          </button>
        </div>
      </div>
    </section>

    <!-- 盒马式金刚区：一级分类图标宫格 -->
    <section class="page-container" v-if="kingkong.length">
      <div class="kingkong custom-card card-accent-top">
        <button
          type="button"
          class="kk-item"
          v-for="cat in kingkong"
          :key="cat.id"
          :aria-label="`浏览${cat.name}`"
          @click="goCategory(cat)"
        >
          <span class="kk-icon" aria-hidden="true">{{ cat.icon }}</span>
          <span class="kk-name">{{ cat.name }}</span>
        </button>
      </div>
    </section>

    <!-- 活动楼层：四个会场轮播（限时秒杀 / 产地预售 / 节气专场 / 惜食盲盒）。
         同一楼层几何（左信息栏 + 右横滑卡片），配色与会场主题对应；数据缺哪个会场就少一页。 -->
    <section class="page-container" v-if="activitySlides.length">
      <h2 class="sr-only">活动会场</h2>
      <el-carousel height="258px" :autoplay="false" arrow="hover" trigger="click" class="activity-carousel">
        <el-carousel-item v-for="slide in activitySlides" :key="slide.key">
          <div class="flash custom-card" :class="'flash--' + slide.key">
            <div class="flash-side" @click="$router.push(slide.route)">
              <div class="flash-title">
                <el-icon :size="20"><component :is="slide.icon" /></el-icon>
                <span>{{ slide.title }}</span>
              </div>
              <template v-if="slide.cd">
                <!-- 倒计时两行结构：标签一行、数字块一行——窄栏里横排必然把「距结束」压成竖排 -->
                <div class="flash-count">
                  <em class="flash-count-label">{{ slide.upcoming ? '距开抢' : '距结束' }}</em>
                  <span class="flash-count-digits">
                    <i>{{ slide.cd.h }}</i
                    ><i>{{ slide.cd.m }}</i
                    ><i>{{ slide.cd.s }}</i
                    >
                  </span>
                </div>
                <span class="flash-more">{{ slide.more }} · 查看全部 &gt;</span>
              </template>
              <template v-else>
                <span class="flash-desc">{{ slide.desc }}</span>
                <span class="flash-more">查看全部 &gt;</span>
              </template>
            </div>
            <div
              class="flash-track"
              tabindex="0"
              role="group"
              :aria-label="slide.title + ' 商品列表（可横向滚动）'"
            >
              <div
                class="flash-card"
                v-for="s in slide.items"
                :key="s.id"
                @click="slide.go(s)"
              >
                <div class="flash-img">
                  <LazyImg :src="slide.img(s)" :alt="s.name || '鲜达生鲜商品'" />
                  <span v-if="slide.badge(s)" class="flash-badge" :class="slide.badgeClass(s)">{{ slide.badge(s) }}</span>
                  <span v-if="slide.key === 'seckill'" class="flash-badge kill">秒杀</span>
                </div>
                <div class="flash-price">
                  <span class="fp-now"><i>¥</i>{{ fmtPrice(slide.now(s)) }}</span>
                  <del class="fp-old" v-if="slide.old(s)">¥{{ fmtPrice(slide.old(s)) }}</del>
                </div>
                <el-progress
                  v-if="slide.percent"
                  :percentage="Math.min(100, slide.percent(s))"
                  :stroke-width="6"
                  :show-text="false"
                  :color="slide.barColor"
                  :aria-label="slide.title + '进度 ' + Math.min(100, slide.percent(s)) + '%'"
                  class="flash-progress"
                />
                <span class="flash-sold">{{ slide.sold(s) }}</span>
              </div>
            </div>
          </div>
        </el-carousel-item>
      </el-carousel>
    </section>

    <!-- 会员日提醒：会员日前一天 / 当天各一条，点击进入会员中心或加购 -->
    <section class="page-container" v-if="memberDay && (memberDay.isMemberDay || memberDay.daysToMemberDay === 1)">
      <div
        class="memberday-tip"
        :class="{ today: memberDay.isMemberDay }"
        @click="$router.push(memberDay.isMemberDay ? '/profile' : '/products')"
      >
        <span class="mdt-badge">{{ memberDay.isMemberDay ? '今天会员日' : '明天会员日' }}</span>
        <span class="mdt-text">
          {{ memberDay.isMemberDay ? '下单积分双倍，别错过今天的新鲜' : '提前挑好加购，明天结算积分双倍' }}
        </span>
        <span class="mdt-action">{{ memberDay.isMemberDay ? '去会员中心' : '去加购' }} →</span>
      </div>
    </section>

    <!-- 补货提醒：按 SKU 购买节奏推算「该补货了」（P1-4） -->
    <section class="page-container repurchase" v-if="userStore.isLoggedIn && reminders.length">
      <div class="section-head">
        <h2 class="section-title">该补货了</h2>
        <span class="section-sub">按你的购买节奏提醒，到期前 2 天出现</span>
      </div>
      <div class="rp-row">
        <el-card v-for="r in reminders" :key="r.productId" class="rp-card custom-card" shadow="hover">
          <div class="rp-img" @click="goProduct(r)">
            <LazyImg :src="r.mainImage" class="prod-img" :alt="r.name" />
          </div>
          <div class="rp-body">
            <div class="rp-name" @click="goProduct(r)">{{ r.name }}</div>
            <div class="rp-meta">
              <span>上次 {{ r.lastBuyAt }}</span>
              <span class="rp-dot">·</span>
              <span>{{ r.cycleDays }} 天一次</span>
            </div>
            <div class="rp-due" :class="{ overdue: r.overdue }">
              {{ r.overdue ? `已到期 ${Math.abs(r.daysLeft)} 天` : r.daysLeft === 0 ? '今天该补货' : `${r.daysLeft} 天后该补货` }}
            </div>
            <div class="rp-actions">
              <el-button type="primary" size="small" round @click="onRepurchase(r)">一键复购</el-button>
              <el-button size="small" text @click="onRemind(r)">提醒我</el-button>
            </div>
          </div>
        </el-card>
      </div>
    </section>

    <!-- 智能推荐：猜你喜欢（放在首屏服务条之后，保证进站即见商品） -->
    <section class="page-container recommend" v-if="recommends.length">
      <div class="rec-head">
        <div class="section-head" style="margin-bottom: 0">
          <h2 class="section-title">猜你喜欢</h2>
          <el-tag size="small" type="success" effect="plain">智能推荐</el-tag>
        </div>
        <span class="rec-sub">
          {{ userStore.isLoggedIn ? '已结合你的购物车与历史订单偏好' : '登录后可按你的购买偏好个性化推荐' }}
        </span>
      </div>
      <el-row :gutter="20">
        <el-col :xs="12" :sm="8" :md="6" v-for="p in recommends" :key="p.id">
          <el-card class="rec-card custom-card" shadow="hover" @click="onRecClick(p)">
            <div class="rec-img-box">
              <LazyImg :src="p.mainImage" class="prod-img" :alt="p.name" />
              <span
                v-if="freshnessMeta(p.freshnessLevel)"
                class="rec-fresh"
                :class="'rf-' + p.freshnessLevel.toLowerCase()"
                >{{ freshnessMeta(p.freshnessLevel).name }}</span
              >
            </div>
            <div class="rec-body">
              <div class="rec-name">{{ p.name }}<span v-if="p.newMerchant" class="rec-newshop">新店</span></div>
              <div class="rec-reason" v-if="p.recommendReason">{{ p.recommendReason }}</div>
              <div class="rec-bottom">
                <span class="rec-price"><i>¥</i><b>{{ fmtPrice(p.price) }}</b></span>
                <span class="rec-add" title="立即抢购" @click.stop="onRecClick(p)">＋</span>
              </div>
            </div>
          </el-card>
        </el-col>
      </el-row>
    </section>

    <!-- 生鲜特色功能：品牌背书放在商品之后，不占用首屏转化位 -->
    <section class="page-container features">
      <div class="section-head">
        <h2 class="section-title">为什么选择鲜达</h2>
        <span class="section-sub">生鲜电商的老大难，我们用一套体系解决</span>
      </div>
      <el-row :gutter="20">
        <el-col :xs="24" :sm="12" :md="8" v-for="f in features" :key="f.title">
          <el-card class="feature-card custom-card" shadow="hover" @click="onFeatureClick(f)">
            <div class="feature-icon" :style="{ background: f.color }">
              <el-icon :size="30"><component :is="f.icon" /></el-icon>
            </div>
            <h3>{{ f.title }}</h3>
            <p>{{ f.desc }}</p>
          </el-card>
        </el-col>
      </el-row>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Timer, Sunny, Present, Bell, Van, Shop } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { productRecommend, invalidateProductCache } from '@/api/product'
import { categoryTree } from '@/api/category'
import { addressList, deliveryZoneList } from '@/api/address'
import { seckillList } from '@/api/seckill'
import { presaleList } from '@/api/presale'
import { blindBoxList } from '@/api/blindBox'
import { repurchaseReminders, pushRepurchaseReminders } from '@/api/growth'
import { COMPLIANCE } from '@/config/siteInfo'
import { applyJsonLd, organizationNode, removeJsonLd, storeNode } from '@/seo/jsonLd'
import { cartAdd } from '@/api/cart'
import { memberInfo } from '@/api/member'
import { ElMessage } from 'element-plus'
import { trackExpose, trackClick, TRACK_SOURCE } from '@/utils/track'
import LazyImg from '@/components/LazyImg.vue'
import { FEATURE_TINT, PROGRESS } from '@/utils/brandPalette'

const router = useRouter()
const userStore = useUserStore()

// 会员日提醒（6b）：会员日前一天 / 当天在首页给出结算入口
const memberDay = ref(null)

async function loadMemberDay() {
  if (!userStore.isLoggedIn) {
    memberDay.value = null
    return
  }
  try {
    const res = await memberInfo()
    memberDay.value = res.data || null
  } catch (e) {
    memberDay.value = null
  }
}

// 智能推荐：登录后按用户偏好加权，匿名则按热度
const recommends = ref([])

async function loadRecommend() {
  try {
    const res = await productRecommend({ limit: 8 })
    recommends.value = res.data || []
    trackExpose(recommends.value, TRACK_SOURCE.HOME_REC)
  } catch (e) {
    recommends.value = []
  }
}

function onRecClick(p) {
  trackClick(p, TRACK_SOURCE.HOME_REC)
  router.push(`/product/${p.id}`)
}

/* ===== 首屏配送承诺：按默认收货地址 + 配送区域判定，拿不到数据就不承诺 =====
   口径与后端一致：城市命中配送区域即可配送（双向包含匹配，忽略「市」后缀差异）；
   命中区域且区县被半小时达行覆盖，才展示半小时达的实时预计送达时刻；否则只讲标准配送。
   营销文案层不写绝对「最快」，统一用「半小时达履约保障（承诺时效内送达，超时按规则补偿）」口径。 */
const delivery = ref({ state: 'idle', place: '' })
let deliverySeq = 0

function cityMatches(zoneCity, city) {
  const a = String(zoneCity || '').trim()
  const b = String(city || '').trim()
  if (!a || !b) return false
  return a.includes(b) || b.includes(a)
}

/** 区域行 district 为空 = 整城覆盖；多区县用逗号分隔 */
function zoneCoversDistrict(zone, district) {
  const covered = String(zone.district || '').trim()
  if (!covered) return true
  const want = String(district || '').trim()
  if (!want) return false
  return covered
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter(Boolean)
    .some((item) => item === want || item.includes(want) || want.includes(item))
}

async function loadDelivery() {
  const seq = ++deliverySeq
  if (!userStore.isLoggedIn) {
    delivery.value = { state: 'idle', place: '' }
    return
  }
  try {
    const [addrRes, zoneRes] = await Promise.all([addressList(), deliveryZoneList()])
    if (seq !== deliverySeq) return
    const list = addrRes.data || []
    const addr = list.find((a) => a.isDefault === 1) || list[0]
    if (!addr || !addr.city) {
      delivery.value = { state: 'idle', place: '' }
      return
    }
    const place = `${addr.city}${addr.district || ''}`
    const zones = (zoneRes.data || []).filter((z) => cityMatches(z.city, addr.city))
    if (!zones.length) {
      delivery.value = { state: 'unsupported', place }
      return
    }
    const halfHour = zones.some(
      (z) => z.halfHourSupported === 1 && zoneCoversDistrict(z, addr.district)
    )
    delivery.value = { state: halfHour ? 'halfhour' : 'standard', place }
  } catch (e) {
    if (seq !== deliverySeq) return
    // 地址或区域数据不可用：隐藏承诺结论，只保留能力口径
    delivery.value = { state: 'idle', place: '' }
  }
}

/* ===== 新鲜度分级快捷入口：三级温区，点击带筛选进商品列表 ===== */
const freshnessOptions = [
  { level: 'FRESH', name: '生鲜', desc: '当日到店 · 短保鲜品' },
  { level: 'COLD', name: '冰鲜', desc: '0 至 4℃ 冷链锁鲜' },
  { level: 'FROZEN', name: '冷冻', desc: '-18℃ 冻品' }
]

function freshnessMeta(level) {
  return freshnessOptions.find((f) => f.level === level) || null
}

function goFreshness(f) {
  router.push({ path: '/products', query: { freshnessLevel: f.level } })
}

/* ===== 补货提醒（P1-4）：按用户购买节奏推算，仅登录后展示 ===== */
const reminders = ref([])

async function loadRepurchase() {
  if (!userStore.isLoggedIn) {
    reminders.value = []
    return
  }
  try {
    const res = await repurchaseReminders()
    const list = (res.data && res.data.reminders) || []
    reminders.value = list.slice(0, 4)
    trackExpose(reminders.value, TRACK_SOURCE.REPURCHASE)
  } catch (e) {
    reminders.value = []
  }
}

function goProduct(r) {
  trackClick(r, TRACK_SOURCE.REPURCHASE)
  router.push(`/product/${r.productId}`)
}

async function onRepurchase(r) {
  trackClick(r, TRACK_SOURCE.REPURCHASE)
  try {
    await cartAdd({ productId: r.productId, quantity: r.suggestQty || 1 })
    ElMessage.success(`已加入购物车：${r.name} × ${r.suggestQty || 1}`)
  } catch (e) {
    /* 请求层已提示 */
  }
}

async function onRemind(r) {
  try {
    const res = await pushRepurchaseReminders()
    const created = (res.data && res.data.created) || 0
    ElMessage.success(created ? `已推送 ${created} 条补货提醒到站内信` : '补货提醒已推送过，去消息里看看')
  } catch (e) {
    /* 请求层已提示 */
  }
}

/* ===== 盒马式金刚区：一级分类图标宫格，一键直达分类 ===== */
const kingkong = ref([])

async function loadKingkong() {
  try {
    const res = await categoryTree()
    kingkong.value = (res.data || []).slice(0, 8)
  } catch (e) {
    kingkong.value = []
  }
}

function goCategory(cat) {
  router.push({ path: '/products', query: { categoryId: cat.id } })
}

/* ===== 首页活动楼层：四个会场轮播（限时秒杀/产地预售/节气专场/惜食盲盒） ===== */
const seckills = ref([])
const flashRemain = ref(0)
const flashUpcoming = ref(false)
// 完整场次池（含节气）：倒计时与「是否有场次」的判定都用它
const flashPool = ref([])
// 节气专场独立成页：秒杀楼层里有采纳「节气推荐」生成的场次时单独一页（按活动行的 source 判定，不看标题）
const solarSeckills = ref([])
// 节气页自己的倒计时：与秒杀页分开算——秒杀页剔除节气场次后，倒计时口径也必须只看普通场次
const solarRemain = ref(0)
const solarUpcoming = ref(false)
let flashTimer = null

async function loadSeckills() {
  try {
    const res = await seckillList()
    const all = res.data || []
    const ongoing = all.filter((s) => s.activityStatus === 'ONGOING')
    // 进行中优先；当前没有进行中场次时回退展示即将开抢（距开抢倒计时），保证楼层不空置
    const pool = ongoing.length
      ? ongoing
      : all
          .filter((s) => s.activityStatus === 'UPCOMING')
          .sort((a, b) => (a.remainSeconds || 0) - (b.remainSeconds || 0))
    // 节气专场独立成页：节气场次从秒杀页剔除，避免同一商品在两页重复出现
    flashPool.value = pool
    const normalPool = pool.filter((s) => s.source !== 'solar-term')
    const solarPool = pool.filter((s) => s.source === 'solar-term')
    seckills.value = normalPool.slice(0, 8)
    solarSeckills.value = solarPool.slice(0, 8)
    flashUpcoming.value = !ongoing.length && !!normalPool.length
    solarUpcoming.value = !ongoing.some((s) => s.source === 'solar-term') && !!solarPool.length
    flashRemain.value = minRemainOf(normalPool)
    solarRemain.value = minRemainOf(solarPool)
  } catch (e) {
    flashPool.value = []
    seckills.value = []
    solarSeckills.value = []
    flashUpcoming.value = false
    solarUpcoming.value = false
    flashRemain.value = 0
    solarRemain.value = 0
  }
}

/** 池内最短剩余秒数（空池给 0） */
function minRemainOf(pool) {
  if (!pool.length) return 0
  return Math.min(...pool.map((s) => s.remainSeconds || 0))
}

/* 预售 / 盲盒数据：与秒杀并行加载，缺哪个会场就少一页轮播 */
const presales = ref([])
const boxes = ref([])

async function loadPresales() {
  try {
    const res = await presaleList()
    presales.value = (res.data || []).slice(0, 8)
  } catch (e) {
    presales.value = []
  }
}

async function loadBoxes() {
  try {
    const res = await blindBoxList()
    boxes.value = (res.data || []).slice(0, 8)
  } catch (e) {
    boxes.value = []
  }
}

/** 轮播页配置：每页 = 左信息栏 + 右横滑卡片（同一几何，按会场配色）。
 *  more 用「动态真实最低价」而非口号（「全场一元起」属虚假宣传：显示实际秒杀价 X.X 起） */
const activitySlides = computed(() => {
  const minPriceOf = (items, pick) => fmtPrice(Math.min(...items.map(pick)))
  const slides = []
  if (seckills.value.length) {
    slides.push({
      key: 'seckill',
      icon: 'Timer',
      title: '限时秒杀',
      route: '/promotion?type=seckill',
      cd: flashCountdown.value,
      upcoming: flashUpcoming.value,
      more: flashUpcoming.value ? '即将开抢' : `¥${minPriceOf(seckills.value, (s) => s.seckillPrice)} 起`,
      items: seckills.value,
      img: (s) => s.productImage,
      badge: (s) => (s.source === 'solar-term' ? '节气' : !flashUpcoming.value && s.progressPercent >= 60 ? '抢手' : flashUpcoming.value ? '即将开始' : ''),
      badgeClass: (s) => (s.source === 'solar-term' ? 'solar' : flashUpcoming.value ? 'soon' : 'hot'),
      now: (s) => s.seckillPrice,
      old: (s) => s.originalPrice,
      percent: (s) => s.progressPercent,
      barColor: flashUpcoming.value ? PROGRESS.warning : PROGRESS.danger,
      sold: (s) => (flashUpcoming.value ? '限量 ' + ((s.soldCount || 0) + (s.seckillStock || 0)) + ' 件' : '已抢 ' + s.progressPercent + '%'),
      go: (s) => router.push(`/product/${s.productId}`)
    })
  }
  if (presales.value.length) {
    slides.push({
      key: 'presale',
      icon: 'AlarmClock',
      title: '产地预售',
      route: '/promotion?type=presale',
      desc: '产地直发 · 先订先摘',
      items: presales.value,
      img: (p) => p.productImage,
      badge: () => '预售',
      badgeClass: () => 'presale',
      now: (p) => p.presalePrice,
      old: (p) => p.originalPrice,
      percent: (p) => p.progressPercent,
      barColor: PROGRESS.warning,
      sold: (p) => '已预约 ' + p.progressPercent + '%',
      go: (p) => router.push(`/product/${p.productId}`)
    })
  }
  if (solarSeckills.value.length) {
    slides.push({
      key: 'solar',
      icon: 'Sunny',
      title: '节气专场',
      route: '/solar-term',
      cd: solarCountdown.value,
      upcoming: solarUpcoming.value,
      more: `¥${minPriceOf(solarSeckills.value, (s) => s.seckillPrice)} 起`,
      items: solarSeckills.value,
      img: (s) => s.productImage,
      badge: () => '节气',
      badgeClass: () => 'solar',
      now: (s) => s.seckillPrice,
      old: (s) => s.originalPrice,
      percent: (s) => s.progressPercent,
      barColor: PROGRESS.danger,
      sold: (s) => '已抢 ' + s.progressPercent + '%',
      go: (s) => router.push(`/product/${s.productId}`)
    })
  }
  if (boxes.value.length) {
    slides.push({
      key: 'blindbox',
      icon: 'Box',
      title: '惜食盲盒',
      route: '/blind-box',
      desc: '临期不浪费 · 更划算',
      items: boxes.value,
      img: (b) => b.coverImage,
      badge: (b) => (b.savePercent ? '立省 ' + b.savePercent + '%' : '盲盒'),
      badgeClass: () => 'blind',
      now: (b) => b.price,
      old: (b) => b.originalTotal,
      percent: null,
      barColor: '',
      sold: (b) => (b.soldOut ? '已抢光' : '剩 ' + (b.stock || 0) + ' 份'),
      go: () => router.push('/blind-box')
    })
  }
  return slides
})

const flashCountdown = computed(() => {
  const t = Math.max(0, flashRemain.value)
  const h = String(Math.floor(t / 3600)).padStart(2, '0')
  const m = String(Math.floor((t % 3600) / 60)).padStart(2, '0')
  const s = String(t % 60).padStart(2, '0')
  return { h, m, s }
})

// 节气页倒计时：结构与秒杀页一致，各自独立走秒
const solarCountdown = computed(() => {
  const t = Math.max(0, solarRemain.value)
  const h = String(Math.floor(t / 3600)).padStart(2, '0')
  const m = String(Math.floor((t % 3600) / 60)).padStart(2, '0')
  const s = String(t % 60).padStart(2, '0')
  return { h, m, s }
})

function fmtPrice(v) {
  return Number(v || 0).toFixed(2).replace(/\.00$/, '')
}

onMounted(() => {
  // 首页结构化数据：品牌主体 + 店仓一体门店（地址/电话为占位常量）
  applyJsonLd('home', {
    '@context': 'https://schema.org',
    '@graph': [
      organizationNode(),
      storeNode({ address: COMPLIANCE.address, telephone: COMPLIANCE.phone })
    ]
  })
  loadRecommend()
  loadRepurchase()
  loadMemberDay()
  loadKingkong()
  loadDelivery()
  loadSeckills()
  loadPresales()
  loadBoxes()
  flashTimer = setInterval(() => {
    if (flashRemain.value > 0) flashRemain.value -= 1
    if (solarRemain.value > 0) solarRemain.value -= 1
  }, 1000)
})

onUnmounted(() => {
  if (flashTimer) clearInterval(flashTimer)
  removeJsonLd('home')
})

// 登录 / 退出后：失效商品短缓存（推荐结果与登录态相关）并刷新推荐 + 补货提醒
watch(() => userStore.token, () => {
  invalidateProductCache()
  loadRecommend()
  loadRepurchase()
  loadDelivery()
})

// 特色卡片点击 → 秒杀/预售直达限时促销页对应 tab，其余带筛选条件进入商品列表
function onFeatureClick(f) {
  if (f.route) {
    router.push(f.route)
  } else if (f.href) {
    // 店铺宣传页是独立静态页（/promo/?shop=商家id，商家端「营销运营-店铺宣传页」可配置页尾进店链接与二维码），新窗口打开不打断购物动线
    window.open(f.href, '_blank')
  } else if (f.query && f.query.seckill) {
    router.push('/promotion?type=seckill')
  } else if (f.query && f.query.presale) {
    router.push('/promotion?type=presale')
  } else if (f.query) {
    router.push({ path: '/products', query: f.query })
  } else {
    router.push('/products')
  }
}

// Hero 数据带：平台核心卖点
const heroStats = [
  { value: '100+', label: '产地直采好物' },
  { value: '30 分钟', label: '半小时达履约保障' },
  { value: '3 级', label: '新鲜度透明分级' },
  { value: '全程', label: '冷链温控可追溯' }
]

// 特色功能网格：固定 6 项，md 三列 × 两行刚好铺满，不出现末行孤卡。
// 每一项都必须带真实目标（route / query），避免点击后落到无差别商品列表。
const features = [
  {
    icon: Timer,
    title: '秒杀预售',
    desc: '每日限时秒杀，产地直发锁定最低价',
    color: FEATURE_TINT.amber.bg,
    query: { seckill: 'true' }
  },
  {
    icon: Present,
    title: '产地预售',
    desc: '当季新品未上市先订，产地直采按单采摘',
    color: FEATURE_TINT.orange.bg,
    query: { presale: 'true' }
  },
  {
    icon: Van,
    title: '冷链配送',
    desc: '全程冷链温控配送，配送区域与温度轨迹实时可查',
    color: FEATURE_TINT.teal.bg,
    query: { coldChain: 'true' }
  },
  {
    icon: Sunny,
    title: '新鲜度分级',
    desc: '生鲜 / 冰鲜 / 冷冻三级分类展示，保质期透明可查',
    color: FEATURE_TINT.green.bg,
    query: { freshnessLevel: 'FRESH' }
  },
  {
    icon: Bell,
    title: '临期折扣提醒',
    desc: '智能识别临期商品自动折扣提醒，减少损耗更实惠',
    color: FEATURE_TINT.red.bg,
    query: { discount: 'true' }
  },
  {
    icon: Shop,
    title: '品牌馆',
    desc: '每家店铺的品牌故事：产地直采到全程冷链的信任链',
    color: FEATURE_TINT.teal.bg,
    route: '/brand-hall'
  }
]
</script>

<style scoped>
.home-page {
  padding-bottom: 40px;
}

/* ===== Hero 横幅 ===== */
/* 产地晨光：以多层径向光晕叠出清晨田间感，替代单一平面渐变；仍以品牌绿为绝对主色 */
.hero {
  position: relative;
  overflow: hidden;
  color: var(--text-invert);
  text-align: center;
  padding: 52px 24px 0;
  background:
    radial-gradient(120% 85% at 84% 8%, rgba(190, 242, 204, 0.28) 0%, rgba(190, 242, 204, 0) 46%),
    radial-gradient(90% 70% at 8% 92%, rgba(4, 74, 43, 0.55) 0%, rgba(4, 74, 43, 0) 55%),
    linear-gradient(115deg, #148a45 0%, #0c7a38 50%, #075a33 100%);
}

/* 圆点网格纹样：用 SVG 点阵代替 radial-gradient，首屏之外不再出现渐变 */
.hero-pattern {
  position: absolute;
  inset: 0;
  background-image: radial-gradient(rgba(255, 255, 255, 0.22) 1.2px, transparent 1.2px);
  background-size: 24px 24px;
  mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.85), rgba(0, 0, 0, 0.12) 72%, transparent);
  -webkit-mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.85), rgba(0, 0, 0, 0.12) 72%, transparent);
  pointer-events: none;
}

/* 田野轮廓：底部起伏的深浅绿带，暗示产地田间层次（纯装饰） */
.hero::after {
  content: "";
  position: absolute;
  left: -5%;
  right: -5%;
  bottom: -2px;
  height: 96px;
  background: rgba(3, 58, 33, 0.28);
  clip-path: polygon(0 62%, 12% 40%, 26% 66%, 41% 34%, 57% 60%, 72% 30%, 88% 58%, 100% 38%, 100% 100%, 0 100%);
  pointer-events: none;
}

/* 巨型叶形水印 */
.hero-leaf {
  position: absolute;
  right: -40px;
  bottom: -30px;
  width: 300px;
  height: 300px;
  transform: rotate(24deg);
  pointer-events: none;
}

/* 品牌蔬果：从隐形水印升级为清晰可辨的品牌主角，配柔和阴影增强立体感 */
.hero-deco {
  position: absolute;
  user-select: none;
  pointer-events: none;
  z-index: 1;
  filter: drop-shadow(0 12px 18px rgba(2, 48, 26, 0.35));
  animation: produce-float 6s ease-in-out infinite;
}
.deco-1 {
  top: 8px;
  left: 4%;
  font-size: 104px;
  transform: rotate(-16deg);
  opacity: 0.62;
}
.deco-2 {
  bottom: -16px;
  right: 1%;
  font-size: 88px;
  transform: rotate(12deg);
  opacity: 0.34;
  /* 红苹果进一步淡化：低饱和 + 低透明度，只留淡淡果影不抢品牌绿 */
  filter: saturate(0.8) drop-shadow(0 8px 12px rgba(2, 48, 26, 0.26));
  animation-delay: -2s;
}
.deco-3 {
  top: 26%;
  right: 14%;
  font-size: 82px;
  transform: rotate(8deg);
  opacity: 0.5;
  animation-delay: -4s;
}
@keyframes produce-float {
  0%, 100% { translate: 0 0; }
  50% { translate: 0 -10px; }
}

.hero-inner {
  position: relative;
  z-index: 2;
  max-width: 760px;
  margin: 0 auto;
}

.hero-badge {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-sm);
  letter-spacing: 2px;
  padding: 6px 18px;
  border-radius: 20px;
  background: var(--overlay-mid);
  border: 1px solid rgba(255, 255, 255, 0.28);
  margin-bottom: 20px;
  -webkit-backdrop-filter: blur(4px);
  backdrop-filter: blur(4px);
}

.hero-badge-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #bbf7d0;
  box-shadow: 0 0 0 3px rgba(187, 247, 208, 0.25);
  animation: hero-pulse 2s infinite;
}

@keyframes hero-pulse {
  0% {
    box-shadow: 0 0 0 0 rgba(255, 255, 255, 0.65);
  }
  70% {
    box-shadow: 0 0 0 8px rgba(255, 255, 255, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(255, 255, 255, 0);
  }
}

.hero h1 {
  font-size: 46px;
  font-weight: 800;
  margin: 0 0 12px;
  letter-spacing: 1.5px;
  line-height: 1.25;
  text-shadow: 0 4px 18px rgba(2, 48, 26, 0.28);
}

/* 「鲜」字用暖色描边点亮，成为首屏视觉焦点 */
.hero-em {
  color: #fde68a;
  position: relative;
  display: inline-block;
}
.hero-em::after {
  content: "";
  position: absolute;
  left: 6%;
  right: 6%;
  bottom: -4px;
  height: 4px;
  border-radius: 4px;
  background: linear-gradient(90deg, rgba(253, 230, 138, 0.2), #fde68a, rgba(253, 230, 138, 0.2));
}

.hero p {
  font-size: var(--fs-md);
  opacity: 0.92;
  margin: 0 0 20px;
}

.hero-tagline {
  margin: 0 0 14px;
}

/* 配送承诺条：半透明胶囊，有地址判定结论时补一句 */
.hero-delivery {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 6px;
  max-width: 100%;
  margin: 0 auto 20px;
  padding: 6px 14px;
  border-radius: var(--radius-full);
  background: var(--overlay-soft);
  border: 1px solid rgba(255, 255, 255, 0.22);
  font-size: var(--fs-sm);
  line-height: 1.5;
  -webkit-backdrop-filter: blur(4px);
  backdrop-filter: blur(4px);
}

.hd-cap {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 700;
}

.hd-text {
  opacity: 0.9;
}

.hd-sep {
  opacity: 0.45;
}

.hd-local {
  opacity: 0.88;
}

.hd-ok {
  color: var(--accent-lime);
}

.hd-bad {
  color: var(--amber-tint);
  font-weight: 600;
}

.hero-actions {
  display: flex;
  gap: 14px;
  justify-content: center;
}

.hero-cta {
  background: var(--bg-card);
  color: var(--brand-green);
  border: none;
  font-weight: 700;
  box-shadow: var(--shadow-md);
}

.hero-cta:hover {
  background: var(--amber-tint);
  color: var(--el-color-primary-dark-2);
}

.hero-btn-ghost {
  background: var(--overlay-mid);
  border-color: var(--overlay-strong);
  color: var(--text-invert);
}

.hero-btn-ghost:hover {
  background: rgba(255, 255, 255, 0.28);
  border-color: var(--text-invert);
  color: var(--text-invert);
}

/* Hero 数据带：从半透明浮层改为更扎实的信任指标带 */
.hero-stats {
  position: relative;
  z-index: 2;
  max-width: 760px;
  margin: 32px auto 0;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.24);
  border-bottom: none;
  border-radius: 18px 18px 0 0;
  overflow: hidden;
  -webkit-backdrop-filter: blur(8px);
  backdrop-filter: blur(8px);
}

.hero-stat {
  padding: 18px 8px 20px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  position: relative;
}

.hero-stat + .hero-stat::before {
  content: "";
  position: absolute;
  left: 0;
  top: 24%;
  height: 52%;
  width: 1px;
  background: rgba(255, 255, 255, 0.26);
}

.hero-stat-value {
  font-size: 26px;
  font-weight: 800;
  letter-spacing: 0.5px;
  font-variant-numeric: tabular-nums;
  color: #fde68a;
}

.hero-stat-label {
  font-size: var(--fs-xs);
  opacity: 0.78;
  letter-spacing: 1px;
}

/* 装饰性蔬果（半透明漂浮，营造生鲜氛围） */
/* ===== 新鲜度分级快捷入口 ===== */
.freshness-entry {
  margin-top: 18px;
}

.fresh-strip {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
  padding: 12px 16px;
}

.fresh-strip-head {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 132px;
}

.fresh-strip-title {
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--text-1);
  margin: 0;
}

.fresh-strip-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.fresh-options {
  flex: 1;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

/* 三级温区：用真实色语义建立"新鲜度"直觉——生鲜绿 / 冰鲜蓝 / 冷冻灰 */
.fresh-option {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  padding: 11px 16px;
  border: 1px solid transparent;
  border-left-width: 4px;
  border-radius: var(--radius-md);
  background: var(--bg-card);
  color: var(--text-2);
  font-size: var(--fs-sm);
  cursor: pointer;
  transition:
    transform var(--transition-base),
    box-shadow var(--transition-base),
    background var(--transition-base);
}

.fresh-option:nth-child(1) {
  border-left-color: var(--brand-green);
  background: linear-gradient(90deg, var(--tint-fresh-to), var(--bg-card) 62%);
}
.fresh-option:nth-child(2) {
  border-left-color: #2f6fa8;
  background: linear-gradient(90deg, var(--tint-cold-to), var(--bg-card) 62%);
}
.fresh-option:nth-child(3) {
  border-left-color: #64748b;
  background: linear-gradient(90deg, var(--tint-frozen-to), var(--bg-card) 62%);
}

.fresh-option:hover {
  transform: translateY(-2px);
  box-shadow: 0 6px 16px rgba(15, 80, 45, 0.1);
}

.fo-dot {
  flex: none;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(255, 255, 255, 0.6);
}

.fo-fresh {
  background: var(--brand-green);
}

.fo-cold {
  background: #2f6fa8;
}

.fo-frozen {
  background: #64748b;
}

.fo-name {
  flex: none;
  font-weight: 700;
  color: var(--text-1);
}

.fo-desc {
  min-width: 0;
  font-size: var(--fs-xs);
  color: var(--text-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fo-arrow {
  margin-left: auto;
  color: var(--text-4);
}

/* ===== 盒马式金刚区 ===== */
.kingkong {
  display: grid;
  grid-template-columns: repeat(8, 1fr);
  padding: 18px 8px 14px;
  margin-top: 24px;
}

.kk-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  width: 100%;
  border: none;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: center;
  cursor: pointer;
  padding: 4px 0;
  border-radius: var(--radius-sm);
  transition: transform var(--transition-base);
}

.kk-item:hover {
  transform: translateY(-2px);
}

.kk-item:hover .kk-icon {
  transform: scale(1.12);
}

/* 金刚区图标：柔和品类色底，让分类一眼可辨，不再是一排灰色方块 */
.kk-icon {
  width: 56px;
  height: 56px;
  font-size: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 16px;
  background: var(--green-tint-soft);
  border: 1px solid var(--mint-border);
  box-shadow: 0 3px 10px rgba(15, 100, 55, 0.06);
  transition: transform 0.25s var(--ease-spring), box-shadow var(--transition-base);
}
.kk-item:nth-child(3n + 2) .kk-icon {
  background: var(--amber-tint-soft);
  border-color: var(--accent-border-warm);
}
.kk-item:nth-child(4n + 3) .kk-icon {
  background: var(--teal-tint-bg);
  border-color: var(--teal-border);
}
.kk-item:hover .kk-icon {
  box-shadow: 0 8px 18px rgba(15, 100, 55, 0.16);
}

.kk-name {
  font-size: var(--fs-sm);
  color: var(--text-2);
}

/* ===== 首页活动楼层（四会场轮播） ===== */
.activity-carousel :deep(.el-carousel__container) {
  border-radius: var(--radius-md);
}

.activity-carousel :deep(.el-carousel__indicators--inside) {
  bottom: 6px;
}

/* 会场主题：同一楼层几何，配色随页切换 */
.flash {
  margin-top: 0;
  height: 100%;
  display: flex;
  gap: 0;
  overflow: hidden;
  background: linear-gradient(135deg, #fff7f0 0%, var(--bg-card) 34%);
}

.flash--presale {
  background: linear-gradient(135deg, #fff6e6 0%, var(--bg-card) 34%);
}
.flash--presale .flash-title {
  color: var(--brand-accent-deep);
}
.flash--presale .fp-now {
  color: var(--brand-accent-deep);
}
.flash--solar,
.flash--blindbox {
  background: linear-gradient(135deg, #edf6ec 0%, var(--bg-card) 34%);
}
.flash--solar .flash-title,
.flash--blindbox .flash-title {
  color: var(--brand-green-deep);
}
.flash--solar .fp-now,
.flash--blindbox .fp-now {
  color: var(--brand-green-deep);
}
.flash-desc {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-2);
  /* 副标题限一行：112px 宽度里长句换行成两行很难看，超宽省略 */
  max-width: 100%;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.flash-side {
  flex: none;
  width: 162px;
  padding: 22px 18px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 10px;
  cursor: pointer;
  border-right: 1px dashed var(--border-1);
}

.flash-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 20px;
  font-weight: 800;
  color: var(--brand-flash);
}

.flash-count {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 5px;
  font-weight: 800;
  color: var(--brand-flash);
}

.flash-count-label {
  font-style: normal;
  font-size: var(--fs-xs);
  font-weight: 600;
  white-space: nowrap;
}

.flash-count-digits {
  display: flex;
  align-items: center;
  gap: 3px;
}

.flash-badge.soon {
  background: var(--el-color-warning);
}

/* 节气角标落在右上角：与左上角的「抢手/即将开始」错开，两个标记都能看全 */
.flash-badge.solar {
  left: auto;
  right: 6px;
  background: var(--brand-accent-deep);
}

/* 秒杀角标：秒杀页商品固定右上角标（红底），左上仍留给「抢手/即将开始」 */
.flash-badge.kill {
  left: auto;
  right: 6px;
  background: var(--brand-price);
}

.flash-badge.presale {
  background: var(--brand-accent-deep);
}

.flash-badge.blind {
  background: var(--brand-green-deep);
}

.flash-count i {
  font-style: normal;
  min-width: 24px;
  text-align: center;
  background: var(--brand-flash);
  color: #fff;
  border-radius: 6px;
  padding: 2px 3px;
  font-size: var(--fs-sm);
  font-variant-numeric: tabular-nums;
}

.flash-more {
  font-size: var(--fs-xs);
  color: var(--text-3);
  /* 「查看全部」入口固定沉底：不参与横滑（商品再多也不会被挤出视野，
     也不会落在轮播右箭头位置被误触） */
  margin-top: auto;
  cursor: pointer;
}

.flash-side:hover .flash-more {
  color: var(--brand-flash);
}

/* 轮播指示条：默认过淡过窄（浅色卡片上几乎看不见），加宽加深 + 激活态拉长 */
.activity-carousel :deep(.el-carousel__indicator) {
  padding: 8px 3px;
}
.activity-carousel :deep(.el-carousel__button) {
  width: 20px;
  height: 3px;
  border-radius: 2px;
  background: var(--border-2);
  opacity: 1;
}
.activity-carousel :deep(.el-carousel__indicator.is-active .el-carousel__button) {
  width: 30px;
  background: var(--brand-green-deep);
}

.flash-track {
  flex: 1;
  display: flex;
  gap: 14px;
  overflow-x: auto;
  padding: 16px;
  scrollbar-width: none;
}

.flash-track::-webkit-scrollbar {
  display: none;
}

.flash-card {
  flex: none;
  width: 132px;
  cursor: pointer;
}

.flash-img {
  position: relative;
  aspect-ratio: 1 / 1;
  border-radius: var(--radius-sm);
  background: linear-gradient(160deg, var(--green-tint-soft), var(--brand-green-tint));
  overflow: hidden;
  margin-bottom: 8px;
}

.flash-img img,
.flash-img :deep(img) {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.flash-badge {
  position: absolute;
  top: 6px;
  left: 6px;
  background: var(--brand-flash);
  color: #fff;
  font-size: var(--fs-xs);
  padding: 1px 7px;
  border-radius: var(--radius-full);
}

.flash-price {
  display: flex;
  align-items: baseline;
  gap: 6px;
}

.fp-now {
  color: var(--brand-flash);
  font-weight: 800;
  font-size: var(--fs-lg);
  font-variant-numeric: tabular-nums;
}

.fp-now i {
  font-style: normal;
  font-size: 0.7em;
}

.fp-old {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.flash-progress {
  margin-top: 6px;
}

.flash-sold {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

/* ===== 特色功能 ===== */
.features {
  margin-top: 12px;
}

.feature-card {
  text-align: center;
  margin-bottom: 20px;
  padding: 24px 0 22px;
  cursor: pointer;
  border-radius: var(--radius-md);
  background: linear-gradient(180deg, var(--bg-card) 0%, var(--green-tint-soft) 140%);
  border: 1px solid var(--border-2);
  transition:
    transform var(--transition-base),
    box-shadow var(--transition-base),
    border-color var(--transition-base);
}

.feature-card:hover {
  border-color: var(--mint-border);
}

.feature-card:hover .feature-icon {
  transform: translateY(-4px) scale(1.06);
}

.feature-icon {
  width: 62px;
  height: 62px;
  border-radius: 20px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--brand-green);
  margin-bottom: 14px;
  transition: transform 0.25s cubic-bezier(0.22, 0.61, 0.36, 1);
}

.feature-card h3 {
  font-size: var(--fs-md);
  font-weight: 700;
  margin: 0 0 8px;
  color: var(--text-1);
}

.feature-card p {
  font-size: var(--fs-sm);
  color: var(--text-3);
  line-height: 1.6;
  margin: 0 14px;
}

/* ===== 会员日提醒条 ===== */
.memberday-tip {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 11px 16px;
  border-radius: var(--radius-md);
  border: 1px solid var(--brand-green-border, rgba(22, 163, 74, 0.18));
  background: linear-gradient(120deg, var(--brand-green-tint) 0%, var(--bg-card) 75%);
  cursor: pointer;
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}
.memberday-tip:hover {
  transform: translateY(-1px);
  box-shadow: var(--shadow-sm);
}
.memberday-tip.today {
  border-color: #f59e0b59;
  background: linear-gradient(120deg, rgba(245, 158, 11, 0.12) 0%, var(--bg-card) 75%);
}
.mdt-badge {
  font-size: var(--fs-xs);
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  color: #fff;
  background: var(--brand-green);
}
.memberday-tip.today .mdt-badge {
  color: #1f2937;
  background: #f59e0b;
}
.mdt-text {
  flex: 1;
  min-width: 180px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.mdt-action {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--brand-green);
}

/* ===== 猜你喜欢 ===== */
.rec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.rec-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

/* ===== 补货提醒（P1-4） ===== */
.repurchase {
  margin-top: 8px;
}

.rp-row {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 16px;
  margin-top: 16px;
}

.rp-card {
  border-radius: var(--radius-md);
}

.rp-card :deep(.el-card__body) {
  display: flex;
  gap: 12px;
  padding: 12px;
  align-items: center;
}

.rp-img {
  width: 84px;
  height: 84px;
  flex: 0 0 84px;
  border-radius: var(--radius-sm);
  background: var(--green-tint-soft);
  overflow: hidden;
  cursor: pointer;
}

.rp-body {
  flex: 1;
  min-width: 0;
}

.rp-name {
  font-size: var(--fs-sm);
  color: var(--text-1);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.rp-meta {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.rp-dot {
  margin: 0 4px;
}

.rp-due {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--brand-green);
}

.rp-due.overdue {
  /* --danger 从未在本仓库定义过，逾期文案一直继承正文色不显红；改用品牌价格红 */
  color: var(--brand-price);
}

.rp-actions {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 4px;
}

@media (max-width: 640px) {
  .rp-row {
    grid-template-columns: 1fr;
  }
}

.rec-card {
  margin-bottom: 20px;
  margin-top: 16px;
  cursor: pointer;
  text-align: center;
  overflow: hidden;
  border-radius: var(--radius-md);
}

.rec-img {
  font-size: 44px;
  line-height: 1.4;
}

/* 图片区：统一方形浅底，抠图商品不裁切、背景不打架 */
.rec-card .rec-img-box {
  position: relative;
  aspect-ratio: 4 / 3;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 10px;
  border-radius: var(--radius-sm);
  background: linear-gradient(160deg, var(--green-tint-soft), var(--brand-green-tint));
  overflow: hidden;
}

/* 鲜度角标：白底细描边，不抢价格视觉 */
.rec-fresh {
  position: absolute;
  top: 8px;
  left: 8px;
  z-index: 2;
  padding: 0 7px;
  border-radius: var(--radius-full);
  border: 1px solid var(--border-1);
  background: #ffffffe0;
  font-size: var(--fs-xs);
  line-height: 18px;
  font-weight: 600;
  color: var(--text-2);
  -webkit-backdrop-filter: blur(4px);
  backdrop-filter: blur(4px);
}

.rec-fresh.rf-fresh {
  color: var(--brand-green);
  border-color: var(--brand-green-border);
}

.rec-fresh.rf-cold {
  color: #2f6fa8;
  border-color: #2f6fa83d;
}

.rec-fresh.rf-frozen {
  color: #5c6b7a;
  border-color: #5c6b7a3d;
}

.rec-card .prod-img {
  width: 100%;
  height: 100%;
  display: block;
  transition: transform 0.35s var(--ease-spring);
}

.rec-card:hover .prod-img {
  transform: scale(1.05);
}

.rec-body {
  padding: 10px 12px 12px;
  text-align: left;
}

.rec-name {
  font-size: var(--fs-base);
  color: var(--text-1);
  margin: 0 0 8px;
  height: 40px;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  text-align: left;
  line-height: 1.45;
}

/* 新店扶持角标：与推荐理由同级的冷启动视觉信号 */
.rec-newshop {
  display: inline-block;
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 7px;
  font-size: var(--fs-xs);
  line-height: 16px;
  vertical-align: 1px;
  color: var(--brand-accent-text);
  background: var(--accent-tint-warm);
}

.rec-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.rec-price {
  color: var(--brand-price);
  font-weight: 700;
  white-space: nowrap;
  display: inline-flex;
  align-items: baseline;
}

.rec-price i {
  font-style: normal;
  font-size: 0.66em;
  margin-right: 1px;
}

.rec-price b {
  font-size: 22px;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.5px;
}

/* 盒马式加购圆钮 */
.rec-add {
  flex: none;
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--brand-green);
  color: #fff;
  font-size: var(--fs-lg);
  font-weight: 700;
  line-height: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: var(--shadow-brand);
  transition: transform 0.2s var(--ease-spring);
}

.rec-card:hover .rec-add {
  transform: scale(1.12);
}

.rec-reason {
  display: inline-block;
  margin: 0 0 8px;
  max-width: 100%;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--brand-accent-text);
  background: var(--amber-tint-soft);
  border: 1px solid var(--accent-border-warm);
  border-radius: var(--radius-full);
  padding: 1px 8px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

@media (max-width: 768px) {
  .kingkong {
    grid-template-columns: repeat(4, 1fr);
    gap: 10px 0;
    padding: 14px 4px 10px;
  }
  .fresh-strip {
    gap: 10px;
    padding: 10px 12px;
  }
  .fresh-strip-head {
    flex-direction: row;
    align-items: baseline;
    gap: 8px;
    min-width: 0;
  }
  .hero-delivery {
    font-size: var(--fs-xs);
    padding: 5px 12px;
  }
  .kk-icon {
    width: 46px;
    height: 46px;
    font-size: 26px;
    border-radius: var(--radius-lg);
  }
  .flash {
    flex-direction: column;
  }
  .flash-side {
    width: auto;
    flex-direction: row;
    align-items: center;
    gap: 12px;
    padding: 14px 16px;
    border-right: none;
    border-bottom: 1px dashed var(--border-1);
  }
  .flash-title {
    font-size: var(--fs-lg);
  }
  .hero h1 {
    font-size: 32px;
  }
  /* 窄屏蔬果退为背景点缀：缩小并上移，避免压住标题与数据带 */
  .deco-1 {
    top: 4px;
    left: -6%;
    font-size: 66px;
    opacity: 0.42;
  }
  .deco-2 {
    bottom: auto;
    top: -18px;
    right: -16%;
    font-size: 54px;
    opacity: 0.24;
    filter: saturate(0.78) drop-shadow(0 6px 8px rgba(2, 48, 26, 0.22));
  }
  .deco-3 {
    display: none;
  }
  .hero::after {
    height: 56px;
  }

  .hero-stats {
    grid-template-columns: repeat(2, 1fr);
    margin-top: 40px;
  }
  .hero-stat:nth-child(3)::before,
  .hero-stat:nth-child(4)::before {
    display: none;
  }
}

/* 窄屏：鲜度入口只留「等级 + 箭头」，避免三段说明挤成多行把首屏撑高 */
@media (max-width: 520px) {
  .fresh-strip-sub,
  .fo-desc {
    display: none;
  }
  .fresh-option {
    justify-content: flex-start;
    gap: 5px;
    padding: 8px 8px;
    border-left-width: 3px;
  }
  .fo-name {
    font-size: var(--fs-xs);
  }
  .fo-arrow {
    display: none;
  }
}
</style>
