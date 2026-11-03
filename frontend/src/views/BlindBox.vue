<template>
  <div class="blind-page page-container">
    <!-- 横幅用四页统一的 ActivityPageBanner 几何；面包屑移除与其他活动页对齐（入口在「活动」频道区/页脚） -->
    <ActivityPageBanner
      theme="blindbox"
      title="惜食盲盒"
      subtitle="临期不等于不新鲜：商家把临期好物打包成盲盒，价格直降、内容保密，减少浪费从这一单开始。"
    >
      <template #kicker><span>鲜达 · 临期专区</span></template>
    </ActivityPageBanner>

    <!-- 活动域频道条：四个活动页统一 UI（本页高亮「惜食盲盒」） -->
    <ActivityChannelBar active="blind-box" />

    <div v-loading="loading" class="blind-grid">
      <div v-for="b in boxes" :key="b.id" class="blind-card" :data-box="b.id"
           :class="{ 'blind-linked': linkedBoxId === b.id }">
        <div class="blind-cover">
          <LazyImg :src="b.coverImage" class="blind-img" alt="" />
          <span class="blind-save">立省 {{ b.savePercent }}%</span>
        </div>
        <div class="blind-body">
          <div class="blind-name">{{ b.title }}</div>
          <div class="blind-tags">
            <el-tag size="small" effect="plain" round>{{ b.itemCount }} 件装</el-tag>
            <el-tag v-for="c in b.categoryHints" :key="c" size="small" type="info" effect="plain" round>{{
              c
            }}</el-tag>
          </div>
          <div class="blind-desc">{{ b.description }}</div>
          <div class="blind-price-row">
            <span class="blind-price">¥{{ format(b.price) }}</span>
            <span class="blind-origin">原价 ¥{{ format(b.originalTotal) }}</span>
            <span class="blind-stock">剩 {{ b.stock }} 份</span>
          </div>
          <div class="blind-actions">
            <el-button type="primary" :disabled="b.soldOut" :loading="buyingId === b.id" @click="buy(b)">
              {{ b.soldOut ? '已抢光' : '立即开抢' }}
            </el-button>
            <span class="blind-hint">内容保密 · 下单后揭晓</span>
            <el-button size="small" text class="blind-share" @click="copyBoxLink(b)">
              <el-icon><Share /></el-icon>分享
            </el-button>
          </div>
        </div>
      </div>
      <el-empty v-if="!loading && !boxes.length" description="暂无在售盲盒，晚点再来看看" />
    </div>
  </div>
</template>

<script setup>
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { blindBoxList, blindBoxBuy } from '@/api/blindBox'
import { addressList } from '@/api/address'
import { useUserStore } from '@/stores/user'
import { pageUrl, shareLink } from '@/utils/shareLink'
import LazyImg from '@/components/LazyImg.vue'
import ActivityChannelBar from '@/components/ActivityChannelBar.vue'
import ActivityPageBanner from '@/components/ActivityPageBanner.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const loading = ref(true)
const boxes = ref([])
const buyingId = ref(null)
const linkedBoxId = ref(null)

function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

async function load() {
  loading.value = true
  try {
    const res = await blindBoxList()
    boxes.value = res.data || []
    landOnLinkedBox()
  } catch (e) {
    boxes.value = []
  } finally {
    loading.value = false
  }
}

/**
 * 盲盒级深链：/blind-box?box=<id> 落到那一盒——滚到卡片并高亮。
 * 认不出的 id（已抢光下架、或链接过期）不改地址，只留在会场列表页。
 */
function landOnLinkedBox() {
  const want = Number(route.query.box)
  if (!want) {
    linkedBoxId.value = null
    return
  }
  const hit = boxes.value.find((b) => Number(b.id) === want)
  if (!hit) {
    ElMessage.warning('链接指向的盲盒已不在售，已回到盲盒会场')
    router.replace({ path: '/blind-box', query: {} })
    linkedBoxId.value = null
    return
  }
  linkedBoxId.value = hit.id
  document.title = `${hit.title} · 惜食盲盒 - 鲜达生鲜`
  nextTick(() => {
    const el = document.querySelector(`.blind-card[data-box="${hit.id}"]`)
    if (el && el.scrollIntoView) el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  })
}

async function copyBoxLink(b) {
  const href = pageUrl(`/blind-box?box=${b.id}`)
  router.replace({ path: '/blind-box', query: { ...route.query, box: b.id } })
  await shareLink(ElMessage, href, '盲盒链接')
}

async function buy(b) {
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录后再开抢')
    router.push('/login')
    return
  }
  buyingId.value = b.id
  try {
    const res = await addressList()
    const list = res.data || []
    const addr = list.find((a) => a.isDefault === 1) || list[0]
    if (!addr) {
      ElMessage.warning('请先在个人中心添加收货地址')
      router.push('/profile')
      return
    }
    const r = await blindBoxBuy(b.id, addr.id)
    const d = r.data || {}
    ElMessage.success(`开盒成功：${d.title}，请完成支付`)
    router.push(`/order/${d.orderNo}`)
  } catch (e) {
    // 请求层已提示
  } finally {
    buyingId.value = null
  }
}

onMounted(load)

// 停在会场页时点另一条分享链接只改 query，不重新挂载，要按参数变化重新落盒
watch(() => route.query.box, () => landOnLinkedBox())
</script>

<style scoped>
/* 横幅样式已抽到共用组件 components/ActivityPageBanner.vue（四个活动页统一几何） */
.blind-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 16px;
  min-height: 120px;
}
.blind-card {
  border: 1px solid var(--border-1);
  border-radius: 12px;
  overflow: hidden;
  background: var(--surface-0, #fff);
  display: flex;
  flex-direction: column;
}

/* 从分享链接落进来的那一盒：给一圈品牌色描边，让人一眼看到"就是它" */
.blind-card.blind-linked {
  border-color: var(--brand-price);
  box-shadow: 0 0 0 2px var(--brand-price);
}
.blind-cover {
  position: relative;
  height: 150px;
  background: var(--surface-2, #f5f7fa);
}
.blind-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.blind-save {
  position: absolute;
  left: 10px;
  top: 10px;
  background: var(--brand-price);
  color: #fff;
  font-size: 12px;
  border-radius: 999px;
  padding: 2px 10px;
}
.blind-body {
  padding: 12px 14px 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.blind-name {
  font-size: 15px;
  font-weight: 600;
}
.blind-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.blind-desc {
  font-size: 12px;
  color: var(--text-2);
  line-height: 1.6;
  min-height: 32px;
}
.blind-price-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.blind-price {
  font-size: 20px;
  font-weight: 700;
  color: var(--brand-price);
}
.blind-origin {
  font-size: 12px;
  color: var(--text-3);
  text-decoration: line-through;
}
.blind-stock {
  font-size: 12px;
  color: var(--text-2);
  margin-left: auto;
}
.blind-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.blind-hint {
  font-size: 12px;
  color: var(--text-3);
}
</style>
