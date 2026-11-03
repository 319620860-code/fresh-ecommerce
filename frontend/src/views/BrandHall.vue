<template>
  <div class="brand-hall page-container">
    <!-- 页头 -->
    <section class="hall-head">
      <div class="section-head">
        <h2 class="section-title">品牌馆</h2>
        <span class="section-sub">每一家入驻店铺，都有一页讲得清的信任链</span>
      </div>
      <p class="hall-desc">
        产地直采、全程冷链、新鲜度分级——这些不是口号，是每家店铺在平台系统里被实时盯着的能力。
        点开一家的品牌故事，看看它凭什么上你的餐桌。
      </p>
    </section>

    <!-- 商家卡片 -->
    <el-row :gutter="20" v-loading="loading">
      <el-col :xs="24" :sm="12" v-for="s in shops" :key="s.id">
        <el-card class="shop-card custom-card" :class="{ 'is-target': s.id === highlightId }" shadow="hover">
          <div class="shop-inner">
            <img v-if="isImageRef(s.logo)" :src="s.logo" class="shop-logo" alt="" />
            <span v-else class="shop-logo"><el-icon><Shop /></el-icon></span>
            <div class="shop-body">
              <h3 class="shop-name">{{ s.shopName }}</h3>
              <p class="shop-desc">{{ s.description || '产地直供，全程冷链' }}</p>
              <div class="shop-foot">
                <el-tag size="small" type="success" effect="plain" round>平台认证</el-tag>
                <el-tag v-if="!s.personalized" size="small" type="info" effect="plain" round>通用版</el-tag>
                <el-button type="primary" size="small" round plain @click="openPromo(s)"
                  >看品牌故事 →</el-button
                >
              </div>
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-empty v-if="!loading && !shops.length" description="暂无入驻店铺" />
  </div>
</template>

<script setup>
import { nextTick, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute } from 'vue-router'
import { publicPromoShops } from '@/api/promo'
import { isImageRef } from '@/utils/productImage'

const route = useRoute()
const loading = ref(true)
const shops = ref([])
const highlightId = ref(null)

onMounted(async () => {
  try {
    const res = await publicPromoShops()
    shops.value = res.data || []
  } catch (e) {
    shops.value = []
  } finally {
    loading.value = false
  }
  // 品牌深链：/brand-hall?shop=<id> 直达该店铺卡片并高亮；找不到给提示不硬滚
  const sid = Number(route.query.shop)
  if (sid) {
    const hit = shops.value.find((s) => s.id === sid)
    if (hit) {
      highlightId.value = sid
      await nextTick()
      document.querySelector('.shop-card.is-target')?.scrollIntoView({ behavior: 'smooth', block: 'center' })
    } else {
      ElMessage.info('未找到该商家，可能已退出入驻')
    }
  }
})

/** 品牌故事是新窗口打开的独立宣传页，不打断商城浏览动线 */
function openPromo(s) {
  window.open(`/promo/?shop=${s.id}`, '_blank')
}
</script>

<style scoped>
.brand-hall {
  padding-top: 24px;
  padding-bottom: 40px;
}

.hall-head {
  margin-bottom: 20px;
}
.hall-desc {
  margin: 8px 0 0;
  color: var(--text-3, #5f6b64);
  font-size: 14px;
  line-height: 1.7;
  max-width: 640px;
}

.shop-card {
  margin-bottom: 20px;
  cursor: default;
}
/* 深链定位：/brand-hall?shop=N 命中的卡片描边高亮 */
.shop-card.is-target {
  border-color: var(--tint-cold-to, #60a5fa);
  box-shadow: 0 0 0 2px var(--tint-cold-from, #eff6ff);
}
.shop-inner {
  display: flex;
  gap: 16px;
  align-items: flex-start;
}
.shop-logo {
  flex: none;
  width: 56px;
  height: 56px;
  border-radius: 14px;
  background: var(--tint-cold-from, #eff6ff);
  display: flex;
  align-items: center;
  justify-content: center;
  object-fit: cover;
  font-size: 30px;
}
.shop-body {
  flex: 1;
  min-width: 0;
}
.shop-name {
  margin: 0 0 4px;
  font-size: 17px;
}
.shop-desc {
  margin: 0 0 12px;
  color: var(--text-3, #5f6b64);
  font-size: 13px;
  line-height: 1.6;
}
.shop-foot {
  display: flex;
  align-items: center;
  gap: 10px;
}

@media (max-width: 768px) {
  .hall-head {
    margin-bottom: 14px;
  }
}
</style>
