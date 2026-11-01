<template>
  <div class="admin-stock-alerts">
    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="statusFilter" @change="load(1)">
          <el-radio-button value="PENDING">待处理</el-radio-button>
          <el-radio-button value="HANDLED">已处理</el-radio-button>
          <el-radio-button value="">全部</el-radio-button>
        </el-radio-group>
        <div class="toolbar-right">
          <span class="hint">全平台库存预警：库存低于阈值、临近到期（7 天内）或进入到期当天最后 24 小时时自动出现；「预计断货」按近 14 天日均销量预测</span>
          <el-button :loading="scanning" @click="doScan">立即巡检</el-button>
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
        </div>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column label="类型" width="78" align="center">
          <template #default="{ row }">
            <el-tag
              :type="row.alertType === 'EXPIRING_URGENT' ? 'danger' : row.alertType === 'EXPIRING' ? 'warning' : 'info'"
              size="small"
              effect="plain"
            >
              {{ row.alertTypeText || '低库存' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="商品" min-width="210">
          <template #default="{ row }">
            <div class="prod">
              <LazyImg :src="row.productImage" class="prod-img" alt="" />
              <span>{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="当前库存" width="100" align="center">
          <template #default="{ row }">
            <span class="stock-low">{{ row.currentStock }}</span>
          </template>
        </el-table-column>
        <el-table-column label="预警阈值" width="100" align="center">
          <template #default="{ row }">
            <span v-if="row.alertType === 'EXPIRING'" class="threshold">{{ row.remark || '-' }}</span>
            <span v-else class="threshold">≤ {{ row.alertThreshold }}</span>
          </template>
        </el-table-column>
        <el-table-column label="日均销量" width="90" align="center">
          <template #default="{ row }">
            <span>{{ row.avgDaily != null ? row.avgDaily : '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="预计断货" min-width="160">
          <template #default="{ row }">
            <span :class="{ danger: row.daysToStockout != null && row.daysToStockout < 7 }">
              {{ row.stockoutHint || '-' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ row.statusText || row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="预警时间" min-width="165">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="96" align="center" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="onHandle(row)">
              处理
            </el-button>
            <span v-else class="done">已处理</span>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        style="margin-top: 16px; justify-content: flex-end"
        @current-change="load"
      />
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { stockAlertPage, handleStockAlert } from '@/api/stockAlert'
import { adminRunStockScan } from '@/api/admin'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'
import LazyImg from '@/components/LazyImg.vue'

const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('PENDING')

const statusTypeMap = { PENDING: 'warning', HANDLED: 'success', IGNORED: 'info' }
function statusType(s) {
  return statusTypeMap[s] || 'info'
}

async function load(p) {
  if (p) page.value = p
  loading.value = true
  try {
    const params = { page: page.value, size: size.value }
    if (statusFilter.value) params.status = statusFilter.value
    const res = await stockAlertPage(params)
    rows.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    console.warn('[admin/StockAlerts] 库存预警加载失败', e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

async function onHandle(row) {
  await ElMessageBox.confirm(`确认将「${row.productName}」的库存预警标记为已处理？`, '处理预警', {
    type: 'warning'
  })
  await handleStockAlert(row.id)
  ElMessage.success('已处理')
  load()
}

const scanning = ref(false)
async function doScan() {
  scanning.value = true
  try {
    const res = await adminRunStockScan()
    const d = res.data || {}
    ElMessage.success(
      `巡检完成：新增低库存 ${d.lowCreated || 0} 条、临期 ${d.expiringCreated || 0} 条、紧急临期 ${d.urgentCreated || 0} 条`
    )
    await load(1)
  } finally {
    scanning.value = false
  }
}

function doExport() {
  const n = exportCsv(
    '库存预警',
    [
      { prop: (r) => r.alertTypeText || '低库存', label: '类型' },
      { prop: 'productName', label: '商品' },
      { prop: 'currentStock', label: '当前库存' },
      { prop: 'alertThreshold', label: '预警阈值' },
      { prop: 'avgDaily', label: '日均销量' },
      { prop: 'daysToStockout', label: '预计可售天数' },
      { prop: 'stockoutHint', label: '断货提示' },
      { prop: (r) => r.statusText || r.status, label: '状态' },
      { prop: 'createdAt', label: '预警时间', format: formatTime }
    ],
    rows.value
  )
  ElMessage.success(`已导出 ${n} 条`)
}

onMounted(() => load(1))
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
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.prod {
  display: flex;
  align-items: center;
  gap: 8px;
}
.emoji {
  font-size: var(--fs-xl);
}

.prod-img {
  width: 36px;
  height: 36px;
  object-fit: contain;
  border-radius: 4px;
  display: block;
}
.stock-low {
  color: var(--brand-price);
  font-weight: 700;
}
.threshold {
  color: var(--text-4);
}
.danger {
  color: var(--brand-price);
  font-weight: 600;
}
.done {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
</style>
