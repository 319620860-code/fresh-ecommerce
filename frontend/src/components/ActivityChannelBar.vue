<template>
  <!-- 活动域频道条：限时秒杀 / 产地预售 / 节气专场 / 惜食盲盒 四个子会场的统一入口。
       四个活动页（Promotions 聚合页、SolarTermSeckill、BlindBox）共用，保证 UI 一致。 -->
  <div class="channel-bar custom-card">
    <div class="channel-item" :class="{ active: active === 'seckill' }" @click="goPromotion('seckill')">
      <el-icon :size="18"><Timer /></el-icon>
      <div class="ch-text">
        <strong>限时秒杀</strong>
        <span v-if="statsReady">{{ stats.seckillCount }} 场 · 进行中 {{ stats.seckillOngoing }}</span>
        <span v-else class="ch-sk" aria-hidden="true"></span>
      </div>
    </div>
    <div class="channel-item" :class="{ active: active === 'presale' }" @click="goPromotion('presale')">
      <el-icon :size="18"><AlarmClock /></el-icon>
      <div class="ch-text">
        <strong>产地预售</strong>
        <span v-if="statsReady">{{ stats.presaleCount }} 场 · 预订中 {{ stats.presaleOngoing }}</span>
        <span v-else class="ch-sk" aria-hidden="true"></span>
      </div>
    </div>
    <div class="channel-item is-venue" @click="go('/solar-term')">
      <el-icon :size="18"><Sunny /></el-icon>
      <div class="ch-text">
        <strong>节气专场</strong>
        <span v-if="statsReady">当季时令 · {{ stats.solarCount }} 场</span>
        <span v-else class="ch-sk" aria-hidden="true"></span>
      </div>
    </div>
    <div class="channel-item is-venue" @click="go('/blind-box')">
      <el-icon :size="18"><Box /></el-icon>
      <div class="ch-text">
        <strong>惜食盲盒</strong>
        <span>临期打包 · 省着吃</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { seckillList } from '@/api/seckill'
import { presaleList } from '@/api/presale'

const props = defineProps({
  /** 当前高亮频道：'seckill' | 'presale' | 'solar-term' | 'blind-box'，不匹配则全不亮 */
  active: { type: String, default: '' },
  /** 父页面已加载秒杀/预售数据时直接传入，组件就不再重复请求 */
  stats: { type: Object, default: null }
})

const route = useRoute()
const router = useRouter()

const local = reactive({
  seckillCount: 0,
  seckillOngoing: 0,
  presaleCount: 0,
  presaleOngoing: 0,
  solarCount: 0
})
const stats = props.stats || local
/** 读数是否就绪：父页面传入 stats 视为已就绪；自取时接口返回前显示微光占位，防止「0 场」闪一帧 */
const statsReady = ref(Boolean(props.stats))

onMounted(async () => {
  if (props.stats) return
  try {
    const [sk, ps] = await Promise.all([seckillList(), presaleList()])
    const seckills = sk.data || []
    const presales = ps.data || []
    local.seckillCount = seckills.length
    local.seckillOngoing = seckills.filter((x) => x.activityStatus === 'ONGOING').length
    local.presaleCount = presales.length
    local.presaleOngoing = presales.filter((x) => x.activityStatus === 'ONGOING').length
    // 节气专场场次按活动行的来源标记统计（不猜标题），与 Promotions 聚合页同一口径
    local.solarCount = seckills.filter((x) => x.source === 'solar-term').length
  } catch (e) {
    /* 频道条读数失败不阻塞会场页主体 */
  } finally {
    statsReady.value = true
  }
})

/** 秒杀/预售是聚合页的两种形态：已停留在聚合页时 replace 换形态（不进历史栈），否则 push 进入 */
function goPromotion(type) {
  if (route.path === '/promotion') {
    router.replace({ path: '/promotion', query: { type } })
  } else {
    router.push({ path: '/promotion', query: { type } })
  }
}

function go(path) {
  if (route.path === path) return
  router.push(path)
}
</script>

<style scoped>
.channel-bar {
  display: flex;
  gap: 10px;
  padding: 10px 12px;
  margin-bottom: 14px;
  overflow-x: auto;
  background: var(--bg-card);
  border: 1px solid var(--border-1);
  border-radius: var(--radius-md);
}

.channel-item {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1 0 auto;
  min-width: 148px;
  padding: 8px 12px;
  border-radius: var(--radius-sm);
  cursor: pointer;
  color: var(--text-2);
  transition: background 0.2s, color 0.2s;
}

.channel-item:hover {
  background: var(--bg-hover);
}

.channel-item.active {
  background: var(--red-tint-soft);
  color: var(--brand-price);
}

.channel-item.is-venue {
  border: 1px dashed var(--border-1);
}

.channel-item.is-venue:hover {
  border-color: var(--brand-accent-deep);
  color: var(--brand-accent-deep);
}

.ch-text {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.ch-text strong {
  font-size: var(--fs-base);
  font-weight: 600;
}

.ch-text span {
  font-size: var(--fs-xs);
  color: var(--text-3);
}

/* 读数未就绪的微光占位：与一行小字同高，返回后替换不跳版 */
.ch-sk {
  display: block;
  width: 104px;
  height: 13px;
  border-radius: 4px;
  background: linear-gradient(90deg, var(--bg-hover) 25%, var(--border-1) 50%, var(--bg-hover) 75%);
  background-size: 200% 100%;
  animation: ch-shimmer 1.2s ease-in-out infinite;
}

@keyframes ch-shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}
</style>
