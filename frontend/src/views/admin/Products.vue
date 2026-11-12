<template>
  <div class="admin-products">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="keyword"
            clearable
            placeholder="商品名称关键词"
            style="width: 200px"
            @keyup.enter="reload"
            @clear="reload"
          />
          <el-select
            v-model="merchantFilter"
            clearable
            placeholder="全部商家"
            style="width: 170px"
            @change="reload"
          >
            <el-option v-for="m in merchantOptions" :key="m.id" :label="m.name" :value="m.id" />
          </el-select>
          <el-select
            v-model="categoryFilter"
            clearable
            placeholder="全部分类"
            style="width: 160px"
            @change="reload"
          >
            <el-option v-for="c in categoryOptions" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
          <el-select
            v-model="statusFilter"
            clearable
            placeholder="全部状态"
            style="width: 120px"
            @change="reload"
          >
            <el-option :value="1" label="上架" />
            <el-option :value="0" label="下架" />
          </el-select>
          <el-select v-model="sort" style="width: 130px" @change="reload">
            <el-option value="" label="默认排序" />
            <el-option value="sales" label="销量优先" />
            <el-option value="price_asc" label="价格从低到高" />
            <el-option value="price_desc" label="价格从高到低" />
            <el-option value="new" label="最新上架" />
          </el-select>
          <el-button type="primary" :loading="loading" @click="reload">查询</el-button>
          <el-button text @click="resetFilters">重置</el-button>
        </div>
        <div class="toolbar-right">
          <el-button :disabled="!total || loading" @click="exportCsv">导出 CSV</el-button>
        </div>
      </div>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        class="result-alert"
        :title="errorText"
      >
        <div class="error-actions">
          <el-button size="small" :loading="loading" @click="load">重新加载</el-button>
        </div>
      </el-alert>

      <template v-else>
        <div class="result-bar">
          <span>
            共 <b>{{ total }}</b> 条商品
            <span v-if="filtersActive" class="filter-hint">（已按筛选条件查询）</span>
          </span>
          <span class="hint">全平台商品（含下架）· 服务端分页与筛选</span>
        </div>

        <el-table v-loading="loading" :data="rows" stripe class="product-table">
          <el-table-column label="商品" min-width="260">
            <template #default="{ row }">
              <div class="cell-product">
                <el-image :src="withImageVersion(row.mainImage)" fit="cover" class="cell-img" lazy>
                  <template #error>
                    <div class="cell-img-fallback">无图</div>
                  </template>
                </el-image>
                <div class="cell-main">
                  <div class="cell-name">{{ row.name || '--' }}</div>
                  <div class="cell-sub">#{{ row.id }}</div>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="商家" min-width="140">
            <template #default="{ row }">
              {{ row.merchantName || (row.merchantId ? `商家 #${row.merchantId}` : '--') }}
            </template>
          </el-table-column>
          <el-table-column label="分类" min-width="150">
            <template #default="{ row }">{{ row.categoryName || '--' }}</template>
          </el-table-column>
          <el-table-column label="售价" width="130" align="right">
            <template #default="{ row }">
              <div class="price">¥{{ money(row.price) }}</div>
              <el-tag v-if="row.discountPrice" type="danger" size="small" effect="plain" round>
                折扣 ¥{{ money(row.discountPrice) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="库存" width="90" align="right">
            <template #default="{ row }">{{ row.stock == null ? '--' : row.stock }}</template>
          </el-table-column>
          <el-table-column label="鲜度" width="90" align="center">
            <template #default="{ row }">
              <el-tag
                v-if="row.freshnessLevel"
                :type="freshnessType(row.freshnessLevel)"
                size="small"
                effect="plain"
                round
              >
                {{ freshnessText(row.freshnessLevel) }}
              </el-tag>
              <span v-else>--</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="170" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="goPriceLog(row.id)">改价</el-button>
              <el-switch
                :model-value="row.status === 1"
                :loading="statusLoadingId === row.id"
                :disabled="statusLoadingId !== null && statusLoadingId !== row.id"
                inline-prompt
                active-text="上架"
                inactive-text="下架"
                style="margin-left: 10px"
                @change="(val) => toggleStatus(row, val)"
              />
            </template>
          </el-table-column>
          <template #empty>
            <el-empty
              :description="filtersActive ? '没有符合筛选条件的商品' : '暂无商品数据'"
              :image-size="72"
            />
          </template>
        </el-table>

        <div class="pager">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="size"
            :total="total"
            :page-sizes="[10, 20, 50]"
            layout="total, sizes, prev, pager, next, jumper"
            background
            @current-change="load"
            @size-change="reload"
          />
        </div>
      </template>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminMerchants, adminProductPage, setAdminProductStatus } from '@/api/admin'
import { categoryTree } from '@/api/category'
import { humanError } from '@/utils/error'
import { withImageVersion } from '@/utils/productImage'

const router = useRouter()

const keyword = ref('')
const merchantFilter = ref('')
const categoryFilter = ref('')
const statusFilter = ref('')
const sort = ref('')

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const errorText = ref('')
const statusLoadingId = ref(null)

const merchantOptions = ref([])
const categoryOptions = ref([])

const filtersActive = computed(
  () =>
    !!keyword.value.trim() ||
    merchantFilter.value !== '' ||
    categoryFilter.value !== '' ||
    statusFilter.value !== ''
)

function money(v) {
  return v == null ? '--' : Number(v).toFixed(2)
}

function freshnessText(level) {
  return { FRESH: '生鲜', COLD: '冰鲜', FROZEN: '冷冻' }[level] || level
}

function freshnessType(level) {
  return { FRESH: 'success', COLD: 'primary', FROZEN: 'info' }[level] || 'info'
}

function goPriceLog(id) {
  router.push({ path: '/admin/price-logs', query: { productId: id } })
}

function queryParams(extra = {}) {
  return {
    keyword: keyword.value.trim() || undefined,
    merchantId: merchantFilter.value === '' ? undefined : merchantFilter.value,
    categoryId: categoryFilter.value === '' ? undefined : categoryFilter.value,
    status: statusFilter.value === '' ? undefined : statusFilter.value,
    sort: sort.value || undefined,
    ...extra
  }
}

async function loadCategories() {
  try {
    const res = await categoryTree()
    const tree = Array.isArray(res.data) ? res.data : []
    const options = []
    const walk = (nodes, isChild) => {
      nodes.forEach((n) => {
        // 子分类用全角空格做视觉缩进；写成 \u3000 转义，避免源码里的 U+3000 触发 lint
        options.push({ id: n.id, name: isChild ? `\u3000${n.name}` : n.name })
        if (Array.isArray(n.children) && n.children.length) walk(n.children, true)
      })
    }
    walk(tree, false)
    categoryOptions.value = options
  } catch (e) {
    categoryOptions.value = []
  }
}

async function loadMerchants() {
  try {
    const res = await adminMerchants({ page: 1, size: 100 })
    const records = res.data?.records || []
    merchantOptions.value = records.map((m) => ({ id: m.id, name: m.shopName || `商家 #${m.id}` }))
  } catch (e) {
    merchantOptions.value = []
  }
}

async function load() {
  loading.value = true
  errorText.value = ''
  try {
    const res = await adminProductPage(queryParams({ page: page.value, size: size.value }))
    const data = res.data || {}
    rows.value = Array.isArray(data.records) ? data.records : []
    total.value = Number(data.total || 0)
  } catch (e) {
    rows.value = []
    total.value = 0
    errorText.value = humanError(e, '商品列表加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

/** 条件变化回到第一页再查，避免停在高页码看到空列表 */
function reload() {
  page.value = 1
  load()
}

function resetFilters() {
  keyword.value = ''
  merchantFilter.value = ''
  categoryFilter.value = ''
  statusFilter.value = ''
  sort.value = ''
  reload()
}

async function toggleStatus(row, next) {
  const target = next ? 1 : 0
  if (target === 0) {
    try {
      await ElMessageBox.confirm(
        `确认下架「${row.name}」？下架后前台不可购买，在途订单照常履约。`,
        '下架商品',
        { type: 'warning', confirmButtonText: '确认下架', cancelButtonText: '取消' }
      )
    } catch (e) {
      return
    }
  }
  statusLoadingId.value = row.id
  try {
    const res = await setAdminProductStatus(row.id, target)
    row.status = target
    const inTransit = Number(res.data?.inTransitOrders || 0)
    if (target === 0 && inTransit > 0) {
      ElMessage.warning(`已下架，${inTransit} 笔在途订单将继续履约`)
    } else {
      ElMessage.success(target === 1 ? '已上架' : '已下架')
    }
    // 状态筛选下切换后该行已不属于当前结果集，重新拉取保持一致
    if (statusFilter.value !== '') await load()
  } catch (e) {
    ElMessage.error(humanError(e, '上下架操作失败，请稍后重试'))
  } finally {
    statusLoadingId.value = null
  }
}

/** 导出当前筛选条件下的全部商品（分页拉取，单次最多 10 页 / 1000 条） */
async function exportCsv() {
  if (loading.value) return
  loading.value = true
  errorText.value = ''
  try {
    const exportSize = 100
    const all = []
    let current = 1
    let pages = 1
    do {
      const res = await adminProductPage(queryParams({ page: current, size: exportSize }))
      const data = res.data || {}
      all.push(...(Array.isArray(data.records) ? data.records : []))
      pages = Number(data.pages || 1)
      current += 1
    } while (current <= pages && current <= 10)

    const header = ['商品ID', '商品名称', '商家', '分类', '售价', '折扣价', '库存', '鲜度', '状态']
    const lines = all.map((r) => [
      r.id,
      r.name || '',
      r.merchantName || (r.merchantId ? `商家 #${r.merchantId}` : ''),
      r.categoryName || '',
      money(r.price),
      r.discountPrice == null ? '' : money(r.discountPrice),
      r.stock == null ? '' : r.stock,
      r.freshnessLevel ? freshnessText(r.freshnessLevel) : '',
      r.status === 1 ? '上架' : '下架'
    ])
    const csv = [header, ...lines]
      .map((cols) => cols.map((c) => `"${String(c).replace(/"/g, '""')}"`).join(','))
      .join('\r\n')
    const blob = new Blob([`\ufeff${csv}`], { type: 'text/csv;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `平台商品_${new Date().toISOString().slice(0, 10)}.csv`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success(`已导出 ${all.length} 条商品`)
  } catch (e) {
    ElMessage.error(humanError(e, '导出失败，请稍后重试'))
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadCategories()
  loadMerchants()
  load()
})
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.toolbar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.result-alert {
  margin-bottom: 8px;
}
.error-actions {
  margin-top: 8px;
}
.result-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-bottom: 10px;
}
.result-bar b {
  color: var(--brand-green);
}
.filter-hint,
.hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.cell-product {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.cell-img {
  width: 40px;
  height: 40px;
  border-radius: 6px;
  flex: none;
  background: var(--bg-table-header);
}
.cell-img-fallback {
  width: 40px;
  height: 40px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--fs-xs);
  color: var(--text-4);
  background: var(--bg-table-header);
}
.cell-main {
  min-width: 0;
}
.cell-name {
  font-weight: 600;
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cell-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.price {
  font-weight: 600;
  color: var(--brand-accent-deep);
}
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
