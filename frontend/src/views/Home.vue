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
      <div class="hero-deco deco-1">🥬</div>
      <div class="hero-deco deco-2">🍎</div>
      <div class="hero-deco deco-3">🦐</div>

      <div class="hero-inner">
        <span class="hero-badge"><i class="hero-badge-dot" />产地直采 · 全程冷链 · 新鲜度分级</span>
        <h1>今天想吃点<span class="hero-em">新鲜</span>的？</h1>
        <p>时令果蔬、肉禽蛋品、海鲜水产 · 最快 30 分钟从产地到餐桌</p>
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

    <!-- 盒马式金刚区：一级分类图标宫格 -->
    <section class="page-container" v-if="kingkong.length">
      <div class="kingkong custom-card card-accent-top">
        <div class="kk-item" v-for="cat in kingkong" :key="cat.id" @click="goCategory(cat)">
          <span class="kk-icon">{{ cat.icon }}</span>
          <span class="kk-name">{{ cat.name }}</span>
        </div>
      </div>
    </section>

    <!-- 活动楼层：四个会场轮播（限时秒杀 / 产地预售 / 节气专场 / 惜食盲盒）。
         同一楼层几何（左信息栏 + 右横滑卡片），配色与会场主题对应；数据缺哪个会场就少一页。 -->
    <section class="page-container" v-if="activitySlides.length">
      <el-carousel height="258px" :autoplay="false" arrow="hover" trigger="click" class="activity-carousel">
        <el-carousel-item v-for="slide in activitySlides" :key="slide.key">
          <div class="flash custom-card" :class="'flash--' + slide.key">
            <div class="flash-side" @click="$router.push(slide.route)">
              <div class="flash-title">
                <el-icon :size="20"><component :is="slide.icon" /></el-icon>
                <span>{{ slide.title }}</span>
              </div>
              <template v-if="slide.cd">
                <!-- 倒计时两行结构：标签一行、数字块一行——112px 宽度里横排必然把「距结束」压成竖排 -->
                <div class="flash-count">
                  <em class="flash-count-label">{{ slide.upcoming ? '距开抢' : '距结束' }}</em>
                  <span class="flash-count-digits">
                    <i>{{ slide.cd.h }}</i
                    ><i>{{ slide.cd.m }}</i
                    ><i>{{ slide.cd.s }}</i
                    >
                  </span>
                </div>
                <span class="flash-more">{{ slide.more }} &gt;</span>
              </template>
              <template v-else>
                <span class="flash-desc">{{ slide.desc }}</span>
                <span class="flash-more">{{ slide.more }} &gt;</span>
              </template>
            </div>
            <div class="flash-track">
              <div
                class="flash-card"
                v-for="s in slide.items"
                :key="s.id"
                @click="slide.go(s)"
              >
                <div class="flash-img">
                  <LazyImg :src="slide.img(s)" alt="" />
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
                  class="flash-progress"
                />
                <span class="flash-sold">{{ slide.sold(s) }}</span>
              </div>
              <!-- 尾卡：商品不足一屏时补位，避免右侧整片留白 -->
              <div class="flash-all" @click="$router.push(slide.route)">
                <el-icon :size="24"><ArrowRight /></el-icon>
                <strong>查看全部</strong>
                <span>{{ slide.allText }}</span>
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
              <LazyImg :src="p.mainImage" class="prod-img" alt="" />
            </div>
            <div class="rec-body">
              <div class="rec-name">{{ p.name }}</div>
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
import { seckillList } from '@/api/seckill'
import { presaleList } from '@/api/presale'
import { blindBoxList } from '@/api/blindBox'
import { repurchaseReminders, pushRepurchaseReminders } from '@/api/growth'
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

/** 轮播页配置：每页 = 左信息栏 + 右横滑卡片（同一几何，按会场配色） */
const activitySlides = computed(() => {
  const slides = []
  if (seckills.value.length) {
    slides.push({
      key: 'seckill',
      icon: 'Timer',
      title: '限时秒杀',
      route: '/promotion?type=seckill',
      cd: flashCountdown.value,
      upcoming: flashUpcoming.value,
      more: flashUpcoming.value ? '好货即将开抢' : '全场好货一元起',
      allText: '更多秒杀好货',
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
      more: '坏果包赔 按需采摘',
      allText: '更多产地预售',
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
      more: '跟着节气吃',
      allText: '进专场看全场',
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
      desc: '临期不浪费 · 打包更划算',
      more: '手气开盒 省着吃',
      allText: '更多盲盒好物',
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
  loadRecommend()
  loadRepurchase()
  loadMemberDay()
  loadKingkong()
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
})

// 登录 / 退出后：失效商品短缓存（推荐结果与登录态相关）并刷新推荐 + 补货提醒
watch(() => userStore.token, () => {
  invalidateProductCache()
  loadRecommend()
  loadRepurchase()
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
  { value: '30 分钟', label: '最快从产地到餐桌' },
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
.hero {
  position: relative;
  overflow: hidden;
  color: var(--text-invert);
  text-align: center;
  /* 压缩首屏横幅高度：把「猜你喜欢」首行商品顶进 900px 视口，进站即见货 */
  padding: 44px 24px 0;
}

/* 圆点网格纹样 */
.hero-pattern {
  position: absolute;
  inset: 0;
  background-image: radial-gradient(var(--overlay-mid) 1.2px, transparent 1.2px);
  background-size: 26px 26px;
  mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.9), rgba(0, 0, 0, 0.15) 70%, transparent);
  -webkit-mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.9), rgba(0, 0, 0, 0.15) 70%, transparent);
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
  backdrop-filter: blur(4px);
}

.hero-badge-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--accent-lime);
  box-shadow: 0 0 0 0 rgba(74, 222, 128, 0.7);
  animation: hero-pulse 2s infinite;
}

@keyframes hero-pulse {
  0% {
    box-shadow: 0 0 0 0 rgba(74, 222, 128, 0.65);
  }
  70% {
    box-shadow: 0 0 0 8px rgba(74, 222, 128, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(74, 222, 128, 0);
  }
}

.hero h1 {
  font-size: 40px;
  font-weight: 800;
  margin: 0 0 10px;
  letter-spacing: 1px;
}

.hero-em {
  color: var(--amber-tint);
  position: relative;
}

.hero p {
  font-size: var(--fs-md);
  opacity: 0.92;
  margin: 0 0 20px;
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

/* Hero 数据带 */
.hero-stats {
  position: relative;
  z-index: 2;
  max-width: 760px;
  margin: 30px auto 0;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  background: rgba(255, 255, 255, 0.12);
  border: 1px solid rgba(255, 255, 255, 0.22);
  border-bottom: none;
  border-radius: 16px 16px 0 0;
  backdrop-filter: blur(6px);
  overflow: hidden;
}

.hero-stat {
  padding: 16px 8px 18px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  position: relative;
}

.hero-stat + .hero-stat::before {
  content: "";
  position: absolute;
  left: 0;
  top: 22%;
  height: 56%;
  width: 1px;
  background: rgba(255, 255, 255, 0.22);
}

.hero-stat-value {
  font-size: 22px;
  font-weight: 800;
  letter-spacing: 0.5px;
  font-variant-numeric: tabular-nums;
}

.hero-stat-label {
  font-size: var(--fs-xs);
  opacity: 0.78;
  letter-spacing: 1px;
}

/* 装饰性蔬果（半透明漂浮，营造生鲜氛围） */
.hero-deco {
  position: absolute;
  font-size: 90px;
  opacity: 0.14;
  user-select: none;
  pointer-events: none;
}
.deco-1 {
  top: -10px;
  left: 6%;
  transform: rotate(-18deg);
}
.deco-2 {
  bottom: -20px;
  right: 8%;
  transform: rotate(14deg);
  font-size: 110px;
}
.deco-3 {
  top: 30%;
  right: 18%;
  font-size: 70px;
  transform: rotate(10deg);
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

.kk-icon {
  width: 52px;
  height: 52px;
  font-size: 30px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-lg);
  background: linear-gradient(160deg, var(--green-tint-soft), var(--brand-green-tint));
  transition: transform 0.25s var(--ease-spring);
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
.flash--presale .flash-all {
  border-color: rgba(230, 162, 60, 0.4);
  background: linear-gradient(160deg, rgba(230, 162, 60, 0.1), rgba(230, 162, 60, 0.16));
  color: var(--brand-accent-deep);
}
.flash--presale .flash-all:hover {
  background: linear-gradient(160deg, rgba(230, 162, 60, 0.18), rgba(230, 162, 60, 0.26));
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
.flash--solar .flash-all,
.flash--blindbox .flash-all {
  border-color: rgba(90, 155, 100, 0.4);
  background: linear-gradient(160deg, rgba(90, 155, 100, 0.1), rgba(90, 155, 100, 0.16));
  color: var(--brand-green-deep);
}
.flash--solar .flash-all:hover,
.flash--blindbox .flash-all:hover {
  background: linear-gradient(160deg, rgba(90, 155, 100, 0.18), rgba(90, 155, 100, 0.26));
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
}

.flash-side:hover .flash-more {
  color: var(--brand-flash);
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

/* 尾卡：与商品卡同宽的固定尺寸入口（高度随行内内容对齐），不再撑满剩余宽度——
   商品越少卡越大既不美观，也会让「查看全部」比商品还抢眼 */
.flash-all {
  flex: 0 0 132px;
  width: 132px;
  border-radius: var(--radius-sm);
  border: 1px dashed rgba(245, 108, 108, 0.35);
  background: linear-gradient(160deg, rgba(245, 108, 108, 0.08), rgba(230, 162, 60, 0.12));
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  color: var(--brand-flash);
  cursor: pointer;
  transition: background var(--transition-fast);
}
.flash-all:hover {
  background: linear-gradient(160deg, rgba(245, 108, 108, 0.16), rgba(230, 162, 60, 0.22));
}
.flash-all strong {
  font-size: 15px;
}
.flash-all span {
  font-size: var(--fs-xs);
  color: var(--text-3);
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
  font-size: 11px;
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
  font-size: 18px;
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
  font-size: 11px;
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
  border-color: rgba(245, 158, 11, 0.35);
  background: linear-gradient(120deg, rgba(245, 158, 11, 0.12) 0%, var(--bg-card) 75%);
}
.mdt-badge {
  font-size: 11px;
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
  aspect-ratio: 4 / 3;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 10px;
  border-radius: var(--radius-sm);
  background: linear-gradient(160deg, var(--green-tint-soft), var(--brand-green-tint));
  overflow: hidden;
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
  font-size: 18px;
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
  font-size: 11px;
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
  .hero-stats {
    grid-template-columns: repeat(2, 1fr);
    margin-top: 40px;
  }
  .hero-stat:nth-child(3)::before,
  .hero-stat:nth-child(4)::before {
    display: none;
  }
}
</style>
