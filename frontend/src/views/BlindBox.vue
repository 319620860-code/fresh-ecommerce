<template>
  <div class="blind-page page-container">
    <el-breadcrumb separator="/" class="breadcrumb">
      <el-breadcrumb-item :to="{ path: '/' }">首页</el-breadcrumb-item>
      <el-breadcrumb-item>惜食盲盒</el-breadcrumb-item>
    </el-breadcrumb>

    <div class="blind-hero">
      <div class="blind-hero-title">惜食盲盒</div>
      <div class="blind-hero-sub">
        临期不等于不新鲜：商家把临期好物打包成盲盒，价格直降、内容保密，减少浪费从这一单开始。
      </div>
    </div>

    <div v-loading="loading" class="blind-grid">
      <div v-for="b in boxes" :key="b.id" class="blind-card">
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
          </div>
        </div>
      </div>
      <el-empty v-if="!loading && !boxes.length" description="暂无在售盲盒，晚点再来看看" />
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { blindBoxList, blindBoxBuy } from '@/api/blindBox'
import { addressList } from '@/api/address'
import { useUserStore } from '@/stores/user'
import LazyImg from '@/components/LazyImg.vue'

const router = useRouter()
const userStore = useUserStore()
const loading = ref(true)
const boxes = ref([])
const buyingId = ref(null)

function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

async function load() {
  loading.value = true
  try {
    const res = await blindBoxList()
    boxes.value = res.data || []
  } catch (e) {
    boxes.value = []
  } finally {
    loading.value = false
  }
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
</script>

<style scoped>
.breadcrumb {
  margin-bottom: 16px;
}
.blind-hero {
  background: linear-gradient(120deg, #0e7a4d, #1aa76a);
  border-radius: 14px;
  color: #fff;
  padding: 22px 26px;
  margin-bottom: 18px;
}
.blind-hero-title {
  font-size: 22px;
  font-weight: 700;
  margin-bottom: 6px;
}
.blind-hero-sub {
  font-size: 13px;
  opacity: 0.92;
  line-height: 1.7;
}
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
