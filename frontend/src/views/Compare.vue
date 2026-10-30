<template>
  <div class="compare-page page-container">
    <el-breadcrumb separator="/" class="breadcrumb">
      <el-breadcrumb-item :to="{ path: '/products' }">全部商品</el-breadcrumb-item>
      <el-breadcrumb-item>参数对比</el-breadcrumb-item>
    </el-breadcrumb>

    <div v-if="loading" v-loading="loading" class="compare-loading"></div>

    <el-empty v-else-if="errorMsg" :description="errorMsg">
      <el-button type="primary" @click="$router.push('/products')">去逛逛</el-button>
    </el-empty>

    <template v-else-if="data && data.products.length">
      <div class="compare-head">
        <h2 class="compare-title">商品参数对比</h2>
        <div class="compare-actions">
          <span class="compare-tip">差异项已高亮，相同参数置灰</span>
          <el-button size="small" text @click="clearAll">清空对比</el-button>
        </div>
      </div>

      <div class="compare-grid" :style="{ '--cols': data.products.length }">
        <div class="cg-corner">参数</div>
        <div v-for="p in data.products" :key="p.id" class="cg-product">
          <div class="cg-img" @click="$router.push(`/product/${p.id}`)">
            <LazyImg :src="p.mainImage" class="prod-img" alt="" />
          </div>
          <div class="cg-name" @click="$router.push(`/product/${p.id}`)">{{ p.name }}</div>
          <div class="cg-price">{{ p.price }}</div>
          <el-tag v-if="!p.onSale" size="small" type="info" effect="plain" round>已下架</el-tag>
          <el-button size="small" text type="danger" class="cg-remove" @click="removeOne(p.id)"
            >移出对比</el-button
          >
        </div>

        <template v-for="row in data.rows" :key="row.key">
          <div class="cg-label" :class="{ diff: row.diff }">
            {{ row.label }}
            <el-tag v-if="row.diff" size="small" type="warning" effect="plain" round>差异</el-tag>
          </div>
          <div
            v-for="(v, i) in row.values"
            :key="row.key + '-' + i"
            class="cg-cell"
            :class="{ diff: row.diff }"
          >
            {{ v }}
          </div>
        </template>
      </div>
    </template>

    <el-empty v-else description="还没有选择对比商品（至少 2 件）">
      <el-button type="primary" @click="$router.push('/products')">去挑选商品</el-button>
    </el-empty>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { productCompare } from '@/api/product'
import { getCompareIds, removeCompare, clearCompare } from '@/utils/compare'
import LazyImg from '@/components/LazyImg.vue'

const route = useRoute()
const router = useRouter()
const loading = ref(true)
const data = ref(null)
const errorMsg = ref('')

function idsFromRoute() {
  const raw = String(route.query.ids || '').trim()
  const ids = raw
    .split(',')
    .map((s) => Number(s.trim()))
    .filter((x) => x > 0)
  return ids.length >= 2 ? ids.slice(0, 4) : getCompareIds()
}

async function load(ids) {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await productCompare(ids)
    data.value = res.data || null
  } catch (e) {
    data.value = null
    errorMsg.value = e?.message || '对比加载失败'
  } finally {
    loading.value = false
  }
}

async function removeOne(id) {
  const ids = removeCompare(id)
  if (ids.length < 2) {
    data.value = null
    errorMsg.value = '少于 2 件商品，已退出对比'
    router.replace({ query: {} })
    return
  }
  await load(ids)
  router.replace({ query: { ids: ids.join(',') } })
}

async function clearAll() {
  clearCompare()
  data.value = null
  errorMsg.value = '对比列表已清空'
  router.replace({ query: {} })
}

onMounted(() => {
  const ids = idsFromRoute()
  if (ids.length < 2) {
    loading.value = false
    data.value = null
    return
  }
  load(ids)
})
</script>

<style scoped>
.compare-page {
  padding-top: 8px;
}
.breadcrumb {
  margin-bottom: 16px;
}
.compare-loading {
  min-height: 200px;
}
.compare-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}
.compare-title {
  font-size: 18px;
  margin: 0;
}
.compare-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}
.compare-tip {
  font-size: 12px;
  color: var(--text-3);
}
.compare-grid {
  display: grid;
  grid-template-columns: 110px repeat(var(--cols), minmax(0, 1fr));
  border: 1px solid var(--border-1);
  border-radius: 12px;
  overflow: hidden;
  background: var(--surface-0, #fff);
}
.cg-corner {
  background: var(--surface-2, #f5f7fa);
  font-size: 13px;
  color: var(--text-2);
  padding: 14px 12px;
  display: flex;
  align-items: center;
}
.cg-product {
  padding: 14px 12px;
  border-left: 1px solid var(--border-1);
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: flex-start;
}
.cg-img {
  width: 100%;
  height: 110px;
  border-radius: 8px;
  overflow: hidden;
  cursor: pointer;
  background: var(--surface-2, #f5f7fa);
}
.cg-img :deep(.prod-img) {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.cg-name {
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
  cursor: pointer;
}
.cg-name:hover {
  color: var(--brand-accent);
}
.cg-price {
  font-size: 16px;
  font-weight: 700;
  color: var(--brand-price);
}
.cg-remove {
  padding: 0;
}
.cg-label {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 12px;
  font-size: 13px;
  color: var(--text-2);
  background: var(--surface-2, #f5f7fa);
  border-top: 1px solid var(--border-1);
}
.cg-label.diff {
  color: var(--text-1);
  font-weight: 600;
}
.cg-cell {
  padding: 10px 12px;
  font-size: 13px;
  border-top: 1px solid var(--border-1);
  border-left: 1px solid var(--border-1);
  color: var(--text-3);
}
.cg-cell.diff {
  color: var(--text-1);
  background: #fffaf0;
}
@media (max-width: 768px) {
  .compare-grid {
    grid-template-columns: 84px repeat(var(--cols), minmax(0, 1fr));
    overflow-x: auto;
  }
  .cg-img {
    height: 72px;
  }
}
</style>
