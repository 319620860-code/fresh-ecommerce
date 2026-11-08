<template>
  <div class="admin-competitor">
    <el-alert type="info" :closable="false" show-icon class="compliance-alert">
      <template #title>
        来源：公开页面采集；采集时间：{{ complianceCapturedAt }}；仅用于内部价格比对，不对外展示、不用于转售
      </template>
    </el-alert>

    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-select
            v-model="competitorFilter"
            placeholder="全部竞品"
            clearable
            style="width: 160px"
            @change="loadBatches(true)"
          >
            <el-option v-for="c in COMPETITORS" :key="c.value" :label="c.label" :value="c.value" />
          </el-select>
          <el-button :loading="loadingBatches" @click="loadBatches(true)">刷新</el-button>
        </div>
        <div class="toolbar-right">
          <span class="hint">
            空成功（errcode=0 但 data 为空）单独计数，永不并入成功；差额非 0 或空成功 &gt; 0 判 DEGRADED
          </span>
          <el-button type="primary" plain :loading="seeding" @click="doSeed">导入首批实测数据</el-button>
        </div>
      </div>

      <el-alert
        v-if="batchError"
        type="error"
        :closable="false"
        show-icon
        :title="batchError"
        class="result-alert"
      />

      <el-table
        ref="batchRef"
        :data="batches"
        v-loading="loadingBatches"
        border
        stripe
        :row-class-name="batchRowClass"
        empty-text="暂无竞品批次"
      >
        <el-table-column label="批次" min-width="230">
          <template #default="{ row }">
            <div class="cell-strong">{{ row.batchKey }}</div>
            <div class="cell-sub">
              {{ row.source || '--' }} · 证据 {{ row.evidenceLevel || '--' }} · 探测
              {{ row.endpointCount ?? '--' }} 次
            </div>
          </template>
        </el-table-column>
        <el-table-column label="竞品" width="110">
          <template #default="{ row }">{{ competitorLabel(row.competitor) }}</template>
        </el-table-column>
        <el-table-column label="采集时间" min-width="150">
          <template #default="{ row }">{{ formatTime(row.capturedAt) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-tooltip
              :content="row.statusReason || '无状态说明'"
              placement="top"
              :show-after="200"
            >
              <el-tag :type="row.status === 'DEGRADED' ? 'danger' : 'success'" size="small">
                {{ row.status === 'DEGRADED' ? 'DEGRADED' : 'OK' }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="门店 / SKU" width="110" align="center">
          <template #default="{ row }">{{ row.storeCount ?? 0 }} / {{ row.skuCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="上报 / 实采" width="120" align="center">
          <template #default="{ row }">
            <span>{{ row.reportedTotal ?? '—' }}</span>
            <span class="slash">/</span>
            <span>{{ row.actualCount ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="差额" width="90" align="center">
          <template #default="{ row }">
            <span :class="{ 'diff-bad': row.diff != null && row.diff !== 0 }">
              {{ row.diff == null ? '—' : row.diff }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="成功" width="80" align="center">
          <template #default="{ row }">
            <span class="success-count">{{ row.successCount ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="空成功" width="90" align="center">
          <template #default="{ row }">
            <el-tag v-if="(row.emptySuccessCount || 0) > 0" type="warning" size="small" effect="plain">
              {{ row.emptySuccessCount }}
            </el-tag>
            <span v-else class="cell-sub">0</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">
              {{ selectedId === row.id ? '刷新详情' : '查看详情' }}
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无竞品批次，可点击右上角「导入首批实测数据」" />
        </template>
      </el-table>
    </el-card>

    <el-card v-if="selectedId" ref="detailRef" shadow="never" class="detail-card">
      <template #header>
        <div class="detail-header">
          <span class="detail-title">批次详情 · {{ detail?.batch?.batchKey || `#${selectedId}` }}</span>
          <el-button text @click="closeDetail">收起</el-button>
        </div>
      </template>

      <el-alert
        v-if="detailError"
        type="error"
        :closable="false"
        show-icon
        :title="detailError"
        class="result-alert"
      />

      <div v-loading="detailLoading">
        <template v-if="detail">
          <el-alert
            v-if="detail.batch.status === 'DEGRADED'"
            type="warning"
            show-icon
            :closable="false"
            class="degraded-alert"
            :title="`该批次为 DEGRADED，不可作为对照基线：${detail.batch.statusReason || '存在口径不一致'}`"
          />
          <el-descriptions :column="4" border size="small" class="batch-desc">
            <el-descriptions-item label="竞品">
              {{ competitorLabel(detail.batch.competitor) }}
            </el-descriptions-item>
            <el-descriptions-item label="采集时间">
              {{ formatTime(detail.batch.capturedAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="上报总数">
              {{ detail.batch.reportedTotal ?? '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="实采总数">
              {{ detail.batch.actualCount ?? 0 }}
            </el-descriptions-item>
            <el-descriptions-item label="差额">
              <span :class="{ 'diff-bad': detail.batch.diff != null && detail.batch.diff !== 0 }">
                {{ detail.batch.diff == null ? '—' : detail.batch.diff }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="成功（不含空成功）">
              {{ detail.batch.successCount ?? 0 }}
            </el-descriptions-item>
            <el-descriptions-item label="空成功（单独计数）">
              <el-tag
                v-if="(detail.batch.emptySuccessCount || 0) > 0"
                type="warning"
                size="small"
                effect="plain"
              >
                {{ detail.batch.emptySuccessCount }}
              </el-tag>
              <span v-else>0</span>
            </el-descriptions-item>
            <el-descriptions-item label="门店 / SKU">
              {{ detail.batch.storeCount ?? 0 }} / {{ detail.batch.skuCount ?? 0 }}
            </el-descriptions-item>
            <el-descriptions-item label="状态原因" :span="4">
              {{ detail.batch.statusReason || '--' }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.batch.note" label="备注" :span="4">
              {{ detail.batch.note }}
            </el-descriptions-item>
          </el-descriptions>

          <el-tabs v-model="detailTab" class="detail-tabs" @tab-change="onTabChange">
            <el-tab-pane label="城市 × 业态对账" name="reconcile">
              <div class="tab-hint">
                对账行 {{ detail.cityReconcile?.length || 0 }} 条；上报数与实采数不一致
                {{ mismatchCount }} 条。业态 ALL 为城市合计行。
              </div>
              <el-table :data="detail.cityReconcile || []" border stripe>
                <el-table-column prop="city" label="城市" width="120" />
                <el-table-column label="业态" width="120">
                  <template #default="{ row }">{{ formatLabel(row.storeFormat) }}</template>
                </el-table-column>
                <el-table-column label="上报数" width="120" align="center">
                  <template #default="{ row }">{{ row.reportedTotal ?? '—' }}</template>
                </el-table-column>
                <el-table-column label="实采数" width="120" align="center">
                  <template #default="{ row }">{{ row.actualCount ?? 0 }}</template>
                </el-table-column>
                <el-table-column label="差额" width="120" align="center">
                  <template #default="{ row }">
                    <span :class="{ 'diff-bad': isMismatch(row) }">{{ rowDiff(row) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="结论" min-width="120">
                  <template #default="{ row }">
                    <el-tag v-if="isMismatch(row)" type="danger" size="small" effect="plain">
                      不一致
                    </el-tag>
                    <el-tag
                      v-else-if="row.reportedTotal == null"
                      type="info"
                      size="small"
                      effect="plain"
                    >
                      无自报口径
                    </el-tag>
                    <el-tag v-else type="success" size="small" effect="plain">对账一致</el-tag>
                  </template>
                </el-table-column>
              </el-table>
              <el-empty
                v-if="!(detail.cityReconcile || []).length"
                description="该批次没有城市×业态对账行"
              />
            </el-tab-pane>

            <el-tab-pane label="门店快照" name="stores">
              <div class="toolbar tab-toolbar">
                <el-input
                  v-model="storeKeyword"
                  placeholder="门店名关键词"
                  clearable
                  style="width: 200px"
                  @keyup.enter="loadStores(1, true)"
                  @clear="loadStores(1, true)"
                />
                <el-select
                  v-model="storeCity"
                  placeholder="全部城市"
                  clearable
                  style="width: 140px"
                  @change="loadStores(1, true)"
                >
                  <el-option v-for="c in cityOptions" :key="c" :label="c" :value="c" />
                </el-select>
                <el-button :loading="storeLoading" @click="loadStores(1, true)">查询</el-button>
              </div>
              <el-alert
                v-if="storeError"
                type="error"
                :closable="false"
                show-icon
                :title="storeError"
                class="result-alert"
              />
              <el-table
                ref="storesRef"
                :data="stores"
                v-loading="storeLoading"
                border
                stripe
                empty-text="暂无符合条件的数据"
              >
                <el-table-column prop="city" label="城市" width="110" />
                <el-table-column label="业态" width="100">
                  <template #default="{ row }">{{ formatLabel(row.storeFormat) }}</template>
                </el-table-column>
                <el-table-column prop="storeName" label="门店" min-width="180" />
                <el-table-column prop="address" label="地址" min-width="240" show-overflow-tooltip />
                <el-table-column label="坐标" width="170">
                  <template #default="{ row }">
                    {{ row.latitude != null ? row.latitude : '—' }},
                    {{ row.longitude != null ? row.longitude : '—' }}
                  </template>
                </el-table-column>
                <el-table-column label="线上营业" width="150">
                  <template #default="{ row }">
                    {{ shortTime(row.onlineStart) }} - {{ shortTime(row.onlineEnd) }}
                  </template>
                </el-table-column>
              </el-table>
              <el-pagination
                v-model:current-page="storePage"
                :page-size="storeSize"
                :total="storeTotal"
                layout="total, prev, pager, next"
                class="pager"
                @current-change="loadStores"
              />
            </el-tab-pane>

            <el-tab-pane label="SKU 样本" name="skus">
              <div v-loading="skuSummaryLoading" class="sku-summary">
                <el-card shadow="never" class="summary-card">
                  <div class="summary-label">样本 SKU 数</div>
                  <div class="summary-value">
                    {{ skuSummary.sampleCount }}<span class="summary-sub"> / 共 {{ skuSummary.total }}</span>
                  </div>
                </el-card>
                <el-card shadow="never" class="summary-card">
                  <div class="summary-label">覆盖一级类目</div>
                  <div class="summary-value">{{ skuSummary.categories.length }}</div>
                </el-card>
                <el-card shadow="never" class="summary-card">
                  <div class="summary-label">整体均价</div>
                  <div class="summary-value">¥{{ money(skuSummary.avgPrice) }}</div>
                </el-card>
                <el-card shadow="never" class="summary-card">
                  <div class="summary-label">最低 / 最高价</div>
                  <div class="summary-value summary-range">
                    ¥{{ money(skuSummary.minPrice) }} – ¥{{ money(skuSummary.maxPrice) }}
                  </div>
                </el-card>
              </div>
              <div class="tab-hint">按一级类目聚合，统计基于样本（接口单页上限 100 条）</div>
              <el-table
                :data="skuSummary.categories"
                border
                size="small"
                class="sku-category-table"
                empty-text="暂无可聚合的类目数据"
              >
                <el-table-column prop="category" label="一级类目" min-width="140" />
                <el-table-column prop="count" label="SKU 数" width="90" align="right" />
                <el-table-column label="均价" width="110" align="right">
                  <template #default="{ row }">¥{{ money(row.avgPrice) }}</template>
                </el-table-column>
                <el-table-column label="价格区间（最低–最高）" min-width="200">
                  <template #default="{ row }">
                    ¥{{ money(row.minPrice) }} – ¥{{ money(row.maxPrice) }}
                  </template>
                </el-table-column>
              </el-table>

              <div class="toolbar tab-toolbar">
                <el-input
                  v-model="skuKeyword"
                  placeholder="SKU 名称关键词"
                  clearable
                  style="width: 200px"
                  @keyup.enter="loadSkus(true)"
                  @clear="loadSkus(true)"
                />
                <el-input
                  v-model="skuStoreName"
                  placeholder="来源门店"
                  clearable
                  style="width: 200px"
                  @keyup.enter="loadSkus(true)"
                  @clear="loadSkus(true)"
                />
                <el-button :loading="skuLoading" @click="loadSkus(true)">查询</el-button>
              </div>
              <el-alert
                v-if="skuError"
                type="error"
                :closable="false"
                show-icon
                :title="skuError"
                class="result-alert"
              />
              <div class="tab-hint">仅展示抽样明细（前 20 条），完整数据仅用于内部比对</div>
              <el-table
                ref="skusRef"
                :data="skus"
                v-loading="skuLoading"
                border
                stripe
                empty-text="暂无符合条件的数据"
              >
                <el-table-column label="竞品" width="100">
                  <template #default="{ row }">{{ competitorLabel(row.competitor) }}</template>
                </el-table-column>
                <el-table-column prop="storeName" label="来源门店" min-width="150" show-overflow-tooltip />
                <el-table-column prop="categoryName" label="分类" width="120" />
                <el-table-column prop="skuName" label="商品" min-width="180" show-overflow-tooltip />
                <el-table-column prop="specText" label="规格" width="130" show-overflow-tooltip />
                <el-table-column label="现价" width="100" align="right">
                  <template #default="{ row }">
                    <span class="price">¥{{ money(row.price) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="原价" width="100" align="right">
                  <template #default="{ row }">¥{{ money(row.originalPrice) }}</template>
                </el-table-column>
                <el-table-column label="采集时间" min-width="150">
                  <template #default="{ row }">{{ formatTime(row.capturedAt) }}</template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
          </el-tabs>
        </template>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminCompetitorBatches,
  adminCompetitorBatchDetail,
  adminCompetitorSeed,
  adminCompetitorStores,
  adminCompetitorSkus
} from '@/api/admin'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'

const COMPETITORS = [
  { value: 'QIFRESH', label: '七鲜' },
  { value: 'DINGDONG', label: '叮咚买菜' },
  { value: 'PUPU', label: '朴朴超市' },
  { value: 'HEMA', label: '盒马' },
  { value: 'SAMS', label: '山姆' }
]
const FORMAT_LABELS = { SUPERMARKET: '超市', LIFE: '生活', ALL: '合计' }

function competitorLabel(code) {
  return COMPETITORS.find((c) => c.value === code)?.label || code || '--'
}
function formatLabel(code) {
  return FORMAT_LABELS[code] || code || '--'
}
function money(v) {
  return v == null ? '—' : Number(v).toFixed(2)
}
function shortTime(v) {
  if (!v) return '--'
  return String(v).slice(0, 5)
}

/* ---------- 批次列表 ---------- */
const competitorFilter = ref('')
const batches = ref([])
const loadingBatches = ref(false)
const seeding = ref(false)
const batchRef = ref(null)
const batchError = ref('')

async function loadBatches(shouldScroll = false) {
  loadingBatches.value = true
  batchError.value = ''
  try {
    const res = await adminCompetitorBatches(competitorFilter.value || undefined)
    batches.value = res.data || []
    if (selectedId.value && !batches.value.some((b) => b.id === selectedId.value)) {
      closeDetail()
    }
  } catch (e) {
    batchError.value = '加载失败：' + (e.response?.data?.message || e.message)
    batches.value = []
  } finally {
    loadingBatches.value = false
  }
  // 仅用户主动筛选/刷新时滚动到批次表
  if (shouldScroll) await scrollToResult(batchRef)
}

function batchRowClass({ row }) {
  return row.status === 'DEGRADED' ? 'degraded-row' : ''
}

async function doSeed() {
  await ElMessageBox.confirm(
    '将幂等导入 2026-11-07 首批实测数据（已存在的批次原样返回，不重复写入），确认执行？',
    '导入首批实测数据',
    { type: 'warning', confirmButtonText: '导入', cancelButtonText: '取消' }
  )
  seeding.value = true
  try {
    const res = await adminCompetitorSeed()
    ElMessage.success(`导入完成，当前返回 ${(res.data || []).length} 个批次`)
    await loadBatches()
    await scrollToResult(batchRef)
  } catch (e) {
    batchError.value = '导入失败：' + (e.response?.data?.message || e.message)
  } finally {
    seeding.value = false
  }
}

/* ---------- 批次详情 ---------- */
const selectedId = ref(null)
const detail = ref(null)
const detailLoading = ref(false)
const detailTab = ref('reconcile')
const detailRef = ref(null)
const detailError = ref('')

/** 顶部合规说明里的「当前批次」：优先选中批次，否则最新批次 */
const complianceCapturedAt = computed(() => {
  const batch = detail.value?.batch || batches.value[0]
  return batch && batch.capturedAt ? formatTime(batch.capturedAt) : '—'
})

const mismatchCount = computed(
  () => (detail.value?.cityReconcile || []).filter((row) => isMismatch(row)).length
)
const cityOptions = computed(() => {
  const set = new Set((detail.value?.cityReconcile || []).map((r) => r.city).filter(Boolean))
  ;(stores.value || []).forEach((r) => r.city && set.add(r.city))
  return Array.from(set)
})

function isMismatch(row) {
  return row.reportedTotal != null && row.reportedTotal !== row.actualCount
}
function rowDiff(row) {
  if (row.reportedTotal == null) return '—'
  return Number(row.reportedTotal) - Number(row.actualCount || 0)
}

async function openDetail(row) {
  selectedId.value = row.id
  detailTab.value = 'reconcile'
  detail.value = null
  stores.value = []
  skus.value = []
  storeTotal.value = 0
  storeKeyword.value = ''
  storeCity.value = ''
  skuKeyword.value = ''
  skuStoreName.value = ''
  skuSummary.value = {
    sampleCount: 0,
    total: 0,
    avgPrice: null,
    minPrice: null,
    maxPrice: null,
    categories: []
  }
  await Promise.all([loadDetail(), loadStores(1), loadSkus(), loadSkuSummary()])
  // 详情卡片渲染在批次表下方，点击后直接带过去
  await scrollToResult(detailRef)
}

function closeDetail() {
  selectedId.value = null
  detail.value = null
  stores.value = []
  skus.value = []
}

async function loadDetail() {
  if (!selectedId.value) return
  detailLoading.value = true
  detailError.value = ''
  try {
    const res = await adminCompetitorBatchDetail(selectedId.value)
    detail.value = res.data || null
  } catch (e) {
    detailError.value = '加载失败：' + (e.response?.data?.message || e.message)
    detail.value = null
  } finally {
    detailLoading.value = false
  }
}

function onTabChange(name) {
  if (name === 'stores' && !stores.value.length) loadStores(1)
  if (name === 'skus' && !skuSummary.value.categories.length) loadSkuSummary()
}

/* ---------- 门店快照 ---------- */
const stores = ref([])
const storeLoading = ref(false)
const storeKeyword = ref('')
const storeCity = ref('')
const storePage = ref(1)
const storeSize = ref(10)
const storeTotal = ref(0)
const storesRef = ref(null)
const storeError = ref('')

async function loadStores(page, shouldScroll = false) {
  if (!selectedId.value) return
  if (page) storePage.value = page
  storeLoading.value = true
  storeError.value = ''
  try {
    const res = await adminCompetitorStores({
      batchId: selectedId.value,
      keyword: storeKeyword.value || undefined,
      city: storeCity.value || undefined,
      page: storePage.value,
      size: storeSize.value
    })
    stores.value = res.data.records || []
    storeTotal.value = res.data.total || 0
  } catch (e) {
    storeError.value = '加载失败：' + (e.response?.data?.message || e.message)
    stores.value = []
    storeTotal.value = 0
  } finally {
    storeLoading.value = false
  }
  // 门店查询后滚动到门店快照表
  if (shouldScroll) await scrollToResult(storesRef)
}

/* ---------- SKU 样本 ---------- */
const skus = ref([])
const skuLoading = ref(false)
const skuKeyword = ref('')
const skuStoreName = ref('')
const skuSize = ref(20)
const skusRef = ref(null)
const skuError = ref('')

const skuSummaryLoading = ref(false)
const skuSummary = ref({
  sampleCount: 0,
  total: 0,
  avgPrice: null,
  minPrice: null,
  maxPrice: null,
  categories: []
})

/** 拉取单页样本（上限 100 条）做类目聚合，避免全量明细铺满页面 */
async function loadSkuSummary() {
  if (!selectedId.value) return
  skuSummaryLoading.value = true
  try {
    const res = await adminCompetitorSkus({ batchId: selectedId.value, page: 1, size: 100 })
    const records = res.data.records || []
    const map = new Map()
    let sum = 0
    let min = null
    let max = null
    records.forEach((r) => {
      const p = Number(r.price)
      if (!Number.isFinite(p)) return
      sum += p
      if (min == null || p < min) min = p
      if (max == null || p > max) max = p
      const key = r.categoryName || '未分类'
      if (!map.has(key)) map.set(key, { category: key, count: 0, total: 0, minPrice: p, maxPrice: p })
      const c = map.get(key)
      c.count += 1
      c.total += p
      if (p < c.minPrice) c.minPrice = p
      if (p > c.maxPrice) c.maxPrice = p
    })
    skuSummary.value = {
      sampleCount: records.length,
      total: res.data.total || records.length,
      avgPrice: records.length ? sum / records.length : null,
      minPrice: min,
      maxPrice: max,
      categories: [...map.values()]
        .map((c) => ({
          category: c.category,
          count: c.count,
          avgPrice: c.total / c.count,
          minPrice: c.minPrice,
          maxPrice: c.maxPrice
        }))
        .sort((a, b) => b.count - a.count)
    }
  } catch (e) {
    skuSummary.value = {
      sampleCount: 0,
      total: 0,
      avgPrice: null,
      minPrice: null,
      maxPrice: null,
      categories: []
    }
  } finally {
    skuSummaryLoading.value = false
  }
}

async function loadSkus(shouldScroll = false) {
  if (!selectedId.value) return
  skuLoading.value = true
  skuError.value = ''
  try {
    const res = await adminCompetitorSkus({
      batchId: selectedId.value,
      keyword: skuKeyword.value || undefined,
      storeName: skuStoreName.value || undefined,
      page: 1,
      size: skuSize.value
    })
    skus.value = res.data.records || []
  } catch (e) {
    skuError.value = '加载失败：' + (e.response?.data?.message || e.message)
    skus.value = []
  } finally {
    skuLoading.value = false
  }
  // SKU 查询后滚动到 SKU 样本表
  if (shouldScroll) await scrollToResult(skusRef)
}

onMounted(loadBatches)
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  max-width: 520px;
  line-height: 1.5;
}
.result-alert {
  margin-bottom: 10px;
}
.compliance-alert {
  margin-bottom: 14px;
}
.sku-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}
.summary-card :deep(.el-card__body) {
  padding: 12px 16px;
}
.summary-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-bottom: 6px;
}
.summary-value {
  font-size: var(--fs-xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.3;
}
.summary-sub {
  font-size: var(--fs-xs);
  font-weight: 400;
  color: var(--text-4);
}
.summary-range {
  font-size: var(--fs-md);
}
.sku-category-table {
  margin-bottom: 6px;
}
.cell-strong {
  font-weight: 600;
  color: var(--text-1);
}
.cell-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}
.slash {
  margin: 0 4px;
  color: var(--text-4);
}
.success-count {
  color: var(--brand-green);
  font-weight: 600;
}
.diff-bad {
  color: var(--brand-price);
  font-weight: 700;
}
.detail-card {
  margin-top: 16px;
}
:deep(.degraded-row) {
  --el-table-tr-bg-color: var(--el-color-danger-light-9);
}
.detail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.detail-title {
  font-weight: 700;
  color: var(--text-1);
}
.degraded-alert {
  margin-bottom: 14px;
}
.batch-desc {
  margin-bottom: 8px;
}
.detail-tabs {
  margin-top: 6px;
}
.tab-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-bottom: 10px;
}
.tab-toolbar {
  justify-content: flex-start;
  margin-bottom: 12px;
}
.price {
  color: var(--brand-price);
  font-weight: 600;
}
.pager {
  margin-top: 14px;
  justify-content: flex-end;
}
</style>
