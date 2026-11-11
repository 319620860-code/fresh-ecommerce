<template>
  <div class="admin-inventory">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="keyword"
            clearable
            placeholder="商品名称"
            style="width: 200px"
            @keyup.enter="reload"
            @clear="reload"
          />
          <el-select
            v-model="merchantFilter"
            clearable
            filterable
            placeholder="全部商家"
            style="width: 170px"
            @change="reload"
          >
            <el-option v-for="m in merchantOptions" :key="m.id" :label="m.name" :value="m.id" />
          </el-select>
          <el-checkbox v-model="lowOnly" @change="reload">只看缺货/低库存</el-checkbox>
          <el-button type="primary" :loading="loading" @click="reload">查询</el-button>
          <el-button text @click="resetFilters">重置</el-button>
        </div>
        <span class="hint">全平台库存 · 临期口径 D-3（今天 ~ 今天+3 天）</span>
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
          <span>共 <b>{{ total }}</b> 个商品</span>
          <span v-if="filtersActive" class="hint">已按筛选条件查询</span>
        </div>

        <el-table v-loading="loading" :data="rows" stripe>
          <el-table-column label="商品" min-width="230">
            <template #default="{ row }">
              <div class="cell-product">
                <el-image :src="withImageVersion(row.productImage)" fit="cover" class="cell-img" lazy>
                  <template #error>
                    <div class="cell-img-fallback">无图</div>
                  </template>
                </el-image>
                <div class="cell-main">
                  <div class="cell-name">{{ row.productName || '--' }}</div>
                  <div class="cell-sub">{{ row.merchantName || (row.merchantId ? `商家 #${row.merchantId}` : '--') }}</div>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="库存量" width="100" align="right">
            <template #default="{ row }">
              <span class="stock-num">{{ row.stock }}</span>
            </template>
          </el-table-column>
          <el-table-column label="可售批次合计" width="130" align="right">
            <template #default="{ row }">{{ row.sellableBatchQty }}</template>
          </el-table-column>
          <el-table-column label="临期批次(D-3)" width="130" align="center">
            <template #default="{ row }">
              <el-tag v-if="row.nearExpiryBatchCount > 0" type="warning" size="small" effect="plain" round>
                {{ row.nearExpiryBatchCount }}
              </el-tag>
              <span v-else class="cell-sub">0</span>
            </template>
          </el-table-column>
          <el-table-column label="库存状态" width="140" align="center">
            <template #default="{ row }">
              <el-tag v-if="row.outOfStock" type="danger" size="small" effect="plain" round>缺货</el-tag>
              <el-tag v-else-if="row.lowStock" type="warning" size="small" effect="plain" round>低库存</el-tag>
              <span v-else class="cell-sub">正常</span>
            </template>
          </el-table-column>
          <el-table-column label="预警阈值" width="100" align="right">
            <template #default="{ row }">{{ row.alertThreshold }}</template>
          </el-table-column>
          <el-table-column label="最早到期日" width="120">
            <template #default="{ row }">{{ row.expiryDate || '--' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="openDetail(row)">批次/流水</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty
              :description="filtersActive ? '没有符合筛选条件的商品' : '暂无库存数据'"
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

    <el-drawer v-model="drawerVisible" title="库存详情" size="760px" @closed="onDrawerClosed">
      <div v-loading="detailLoading" class="drawer-body">
        <el-alert
          v-if="detailError"
          type="error"
          :closable="false"
          show-icon
          :title="detailError"
          class="detail-alert"
        >
          <div class="error-actions">
            <el-button size="small" :loading="detailLoading" @click="loadDetail(detailProductId)">
              重新加载
            </el-button>
          </div>
        </el-alert>

        <template v-else-if="detail && detail.product">
          <section class="detail-section">
            <h4 class="section-title">{{ detail.product.productName }}</h4>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="商家">
                {{ detail.product.merchantName || (detail.product.merchantId ? `商家 #${detail.product.merchantId}` : '--') }}
              </el-descriptions-item>
              <el-descriptions-item label="库存状态">
                <el-tag v-if="detail.product.outOfStock" type="danger" size="small" effect="plain" round>缺货</el-tag>
                <el-tag v-else-if="detail.product.lowStock" type="warning" size="small" effect="plain" round>低库存</el-tag>
                <span v-else class="cell-sub">正常</span>
              </el-descriptions-item>
              <el-descriptions-item label="库存量">{{ detail.product.stock }}</el-descriptions-item>
              <el-descriptions-item label="可售批次合计">{{ detail.product.sellableBatchQty }}</el-descriptions-item>
              <el-descriptions-item label="临期批次(D-3)">{{ detail.product.nearExpiryBatchCount }}</el-descriptions-item>
              <el-descriptions-item label="预警阈值">{{ detail.product.alertThreshold }}</el-descriptions-item>
              <el-descriptions-item label="最早到期日">{{ detail.product.expiryDate || '--' }}</el-descriptions-item>
              <el-descriptions-item label="商品状态">
                {{ detail.product.status === 1 ? '上架中' : '已下架' }}
              </el-descriptions-item>
            </el-descriptions>
          </section>

          <section class="detail-section">
            <h4 class="section-title">批次明细</h4>
            <el-table v-if="detail.batches && detail.batches.length" :data="detail.batches" size="small" border>
              <el-table-column label="批次号" min-width="160" prop="batchNo" show-overflow-tooltip />
              <el-table-column label="采购单价" width="100" align="right">
                <template #default="{ row }">¥{{ money(row.unitCost) }}</template>
              </el-table-column>
              <el-table-column label="入库时间" width="150">
                <template #default="{ row }">{{ fmtTime(row.stockedAt) }}</template>
              </el-table-column>
              <el-table-column label="到期日" width="105">
                <template #default="{ row }">
                  <span>{{ row.expiresAt || '--' }}</span>
                  <span v-if="row.daysLeft != null && row.daysLeft >= 0 && row.daysLeft <= 3" class="cell-sub">
                    （{{ row.daysLeft }}天）
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="可用量" width="80" align="right">
                <template #default="{ row }">{{ row.availableQty }}</template>
              </el-table-column>
              <el-table-column label="已售量" width="80" align="right">
                <template #default="{ row }">{{ row.soldQty }}</template>
              </el-table-column>
              <el-table-column label="状态" width="90" align="center">
                <template #default="{ row }">
                  <el-tag :type="batchTagType(row.statusText)" size="small" effect="plain" round>
                    {{ row.statusText }}
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>
            <el-empty v-else description="暂无批次记录" :image-size="56" />
          </section>

          <section class="detail-section">
            <div class="section-head">
              <h4 class="section-title">库存流水</h4>
              <span class="hint">按时间倒序</span>
            </div>
            <el-table v-if="detail.logs && detail.logs.records && detail.logs.records.length" :data="detail.logs.records" size="small" border>
              <el-table-column label="时间" width="150">
                <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="业务类型" width="110">
                <template #default="{ row }">{{ row.bizTypeText || row.bizType || '--' }}</template>
              </el-table-column>
              <el-table-column label="变动" width="90" align="right">
                <template #default="{ row }">
                  <span :class="row.changeQty >= 0 ? 'qty-in' : 'qty-out'">
                    {{ row.changeQty >= 0 ? `+${row.changeQty}` : row.changeQty }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="库存变化" width="120" align="center">
                <template #default="{ row }">{{ row.beforeStock }} → {{ row.afterStock }}</template>
              </el-table-column>
              <el-table-column label="操作人" width="110">
                <template #default="{ row }">{{ row.operatorName || '系统' }}</template>
              </el-table-column>
              <el-table-column label="关联单号" min-width="140" show-overflow-tooltip>
                <template #default="{ row }">{{ row.bizNo || '--' }}</template>
              </el-table-column>
              <el-table-column label="备注" min-width="140" show-overflow-tooltip>
                <template #default="{ row }">{{ row.remark || '--' }}</template>
              </el-table-column>
            </el-table>
            <el-empty v-else description="暂无库存流水" :image-size="56" />

            <div v-if="detail.logs && detail.logs.total > 0" class="pager log-pager">
              <el-pagination
                v-model:current-page="logPage"
                v-model:page-size="logSize"
                :total="Number(detail.logs.total || 0)"
                :page-sizes="[10, 20, 50]"
                layout="total, sizes, prev, pager, next"
                background
                small
                @current-change="loadDetail(detailProductId)"
                @size-change="onLogSizeChange"
              />
            </div>
          </section>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { adminInventoryDetail, adminInventoryPage, adminMerchants } from '@/api/admin'
import { humanError } from '@/utils/error'
import { withImageVersion } from '@/utils/productImage'

const keyword = ref('')
const merchantFilter = ref('')
const lowOnly = ref(false)

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)
const errorText = ref('')

const merchantOptions = ref([])

const drawerVisible = ref(false)
const detail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
const detailProductId = ref(null)
const logPage = ref(1)
const logSize = ref(10)

const filtersActive = computed(
  () => !!keyword.value.trim() || merchantFilter.value !== '' || lowOnly.value
)

function money(v) {
  return v == null ? '--' : Number(v).toFixed(2)
}

function fmtTime(v) {
  if (!v) return '--'
  if (Array.isArray(v)) {
    const [y, m, d, h = 0, mi = 0, s = 0] = v
    const p = (n) => String(n).padStart(2, '0')
    return `${y}-${p(m)}-${p(d)} ${p(h)}:${p(mi)}:${p(s)}`
  }
  return String(v).replace('T', ' ')
}

function batchTagType(statusText) {
  return { 可售: 'success', 已过期: 'warning', 已报废: 'info' }[statusText] || 'info'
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
    const res = await adminInventoryPage({
      keyword: keyword.value.trim() || undefined,
      merchantId: merchantFilter.value === '' ? undefined : merchantFilter.value,
      lowOnly: lowOnly.value ? true : undefined,
      page: page.value,
      size: size.value
    })
    const data = res.data || {}
    rows.value = Array.isArray(data.records) ? data.records : []
    total.value = Number(data.total || 0)
  } catch (e) {
    // 接口失败走错误态，不落到空态
    rows.value = []
    total.value = 0
    errorText.value = humanError(e, '库存列表加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function reload() {
  page.value = 1
  load()
}

function resetFilters() {
  keyword.value = ''
  merchantFilter.value = ''
  lowOnly.value = false
  reload()
}

function openDetail(row) {
  drawerVisible.value = true
  logPage.value = 1
  loadDetail(row.productId)
}

async function loadDetail(productId) {
  if (!productId) return
  detailProductId.value = productId
  detailLoading.value = true
  detailError.value = ''
  try {
    const res = await adminInventoryDetail(productId, {
      logPage: logPage.value,
      logSize: logSize.value
    })
    detail.value = res.data || null
    if (!detail.value || !detail.value.product) {
      detail.value = null
      detailError.value = '库存详情为空'
    }
  } catch (e) {
    detail.value = null
    detailError.value = humanError(e, '库存详情加载失败，请稍后重试')
  } finally {
    detailLoading.value = false
  }
}

function onLogSizeChange() {
  logPage.value = 1
  loadDetail(detailProductId.value)
}

function onDrawerClosed() {
  detail.value = null
  detailError.value = ''
  detailProductId.value = null
  logPage.value = 1
}

onMounted(() => {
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
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-bottom: 10px;
}
.result-bar b {
  color: var(--brand-green);
}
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
  width: 38px;
  height: 38px;
  border-radius: 6px;
  flex: none;
  background: var(--bg-table-header);
}
.cell-img-fallback {
  width: 38px;
  height: 38px;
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
.stock-num {
  font-weight: 700;
  color: var(--brand-green);
}
.qty-in {
  color: var(--el-color-success);
  font-weight: 600;
}
.qty-out {
  color: var(--el-color-danger);
  font-weight: 600;
}
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
.log-pager {
  margin-top: 8px;
}
.drawer-body {
  min-height: 200px;
}
.detail-alert {
  margin-bottom: 12px;
}
.detail-section {
  margin-bottom: 22px;
}
.section-title {
  margin: 0 0 10px;
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--text-1);
}
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
</style>
