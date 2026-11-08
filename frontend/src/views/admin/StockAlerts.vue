<template>
  <div class="admin-stock-alerts">
    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="statusFilter" @change="load(1, true)">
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

      <el-alert
        v-if="lastResult"
        :type="lastResult.type"
        show-icon
        :closable="true"
        class="result-alert"
        @close="lastResult = null"
      >
        <template #title>{{ lastResult.title }}</template>
        <div class="cell-sub">{{ lastResult.detail }} · {{ lastResult.at }}</div>
      </el-alert>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <el-table
        ref="resultRef"
        :data="rows"
        v-loading="loading"
        border
        stripe
        :empty-text="statusFilter ? '当前状态下暂无库存预警' : '暂无库存预警数据'"
      >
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
        <el-table-column label="商品" min-width="240">
          <template #default="{ row }">
            <div class="prod">
              <LazyImg :src="row.productImage" class="prod-img" alt="" />
              <span>{{ row.productName }}</span>
            </div>
            <el-button
              link
              type="primary"
              size="small"
              :disabled="!row.productId"
              @click="goProduct(row)"
            >
              查看商品
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="当前库存（件）" width="110" align="center">
          <template #default="{ row }">
            <span class="stock-low">{{ row.currentStock }}</span>
          </template>
        </el-table-column>
        <el-table-column label="预警阈值（件）" width="115" align="center">
          <template #default="{ row }">
            <span v-if="row.alertType === 'EXPIRING'" class="threshold">{{ row.remark || '-' }}</span>
            <span v-else class="threshold">≤ {{ row.alertThreshold }}</span>
          </template>
        </el-table-column>
        <el-table-column label="日均销量（件/天）" width="125" align="center">
          <template #default="{ row }">
            <span>{{ row.avgDaily != null ? row.avgDaily : '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="预计断货（按近 14 天日均）" min-width="180">
          <template #default="{ row }">
            <span :class="{ danger: row.daysToStockout != null && row.daysToStockout < 7 }">
              {{ row.stockoutHint || '-' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ row.statusText || statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处置" min-width="220">
          <template #default="{ row }">
            <template v-if="row.status === 'HANDLED'">
              <div class="handle-main">
                <el-tag size="small" type="success" effect="plain">{{ row.handledActionText || '已处理' }}</el-tag>
                <span v-if="row.handledQuantity != null" class="handle-qty">+{{ row.handledQuantity }} 件</span>
                <span v-if="row.handledRefNo" class="handle-ref">{{ row.handledRefNo }}</span>
              </div>
              <div class="handle-meta">
                <span v-if="row.handledByName">{{ row.handledByName }}</span>
                <span v-if="row.handledAt">{{ formatTime(row.handledAt) }}</span>
              </div>
              <div v-if="row.handledRemark" class="handle-remark">{{ row.handledRemark }}</div>
            </template>
            <span v-else class="done">—</span>
          </template>
        </el-table-column>
        <el-table-column label="预警时间" min-width="165">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="96" align="center" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="openHandle(row)">
              处理
            </el-button>
            <span v-else class="done">已处理</span>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="emptyText">
            <el-button v-if="statusFilter === 'PENDING'" @click="switchFilter('')">
              查看全部预警
            </el-button>
            <el-button v-else-if="statusFilter === 'HANDLED'" @click="switchFilter('PENDING')">
              返回待处理
            </el-button>
            <el-button type="primary" :loading="scanning" @click="doScan">立即巡检</el-button>
          </el-empty>
        </template>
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

    <el-dialog v-model="handleVisible" title="处置库存预警" width="540px" :close-on-click-modal="false">
      <div v-if="handleRow" class="handle-head">
        <div>商品：<b>{{ handleRow.productName }}</b>
          <el-button
            link
            type="primary"
            size="small"
            :disabled="!handleRow.productId"
            @click="goProduct(handleRow)"
          >
            查看商品
          </el-button>
        </div>
        <div>
          当前库存：<span class="stock-low">{{ handleRow.currentStock }}</span> 件
          ｜ 预警：{{ handleRow.alertTypeText || '低库存' }}
          <template v-if="handleRow.alertType !== 'EXPIRING'">（阈值 ≤ {{ handleRow.alertThreshold }} 件）</template>
        </div>
      </div>

      <el-form label-width="104px" style="margin-top: 12px">
        <el-form-item label="处置方式">
          <el-radio-group v-model="handleForm.action">
            <el-radio-button value="RESTOCK">补货</el-radio-button>
            <el-radio-button value="ADJUST_THRESHOLD">调整阈值</el-radio-button>
            <el-radio-button value="OFF_SHELF">下架商品</el-radio-button>
            <el-radio-button value="EXPIRING_PROMO">临期促销</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <template v-if="handleForm.action === 'RESTOCK'">
          <el-form-item label="补货数量">
            <el-input-number v-model="handleForm.quantity" :min="1" :max="99999" style="width: 100%" />
          </el-form-item>
          <el-form-item v-if="handleSuppliers.length" label="供应商">
            <el-select
              v-model="handleForm.supplierId"
              clearable
              filterable
              placeholder="可选，关联供应商档案"
              style="width: 100%"
            >
              <el-option
                v-for="s in handleSupplierOptions"
                :key="s.id"
                :label="s.expired ? `${s.name}（资质过期）` : s.name"
                :value="s.id"
                :disabled="s.expired"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="采购单价">
            <el-input-number
              v-model="handleForm.unitPrice"
              :min="0"
              :precision="2"
              placeholder="不填按最近采购价/成本价"
              style="width: 100%"
            />
          </el-form-item>
          <p class="handle-tip">提交后立即生成采购单并入库，库存、成本价与批次到期日同步更新。</p>
        </template>

        <template v-else-if="handleForm.action === 'ADJUST_THRESHOLD'">
          <el-form-item label="新预警阈值">
            <el-input-number v-model="handleForm.threshold" :min="1" :max="9999" style="width: 100%" />
          </el-form-item>
          <p class="handle-tip">库存低于该阈值时重新触发低库存预警。</p>
        </template>

        <template v-else-if="handleForm.action === 'OFF_SHELF'">
          <p class="handle-tip">下架后前台该商品不可购买，可再次上架。</p>
        </template>

        <template v-else-if="handleForm.action === 'EXPIRING_PROMO'">
          <el-form-item label="促销方式">
            <el-radio-group v-model="handleForm.promoMode">
              <el-radio value="RATE">折扣</el-radio>
              <el-radio value="PRICE">临期价</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="handleForm.promoMode === 'RATE'" label="折扣率">
            <el-input-number
              v-model="handleForm.discountRate"
              :min="0.1"
              :max="0.9"
              :step="0.1"
              :precision="1"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item v-else label="临期价">
            <el-input-number v-model="handleForm.promoPrice" :min="0.01" :precision="2" style="width: 100%" />
          </el-form-item>
          <p class="handle-tip">促销后会写入价格变更记录，可在「价格变更记录」回溯。</p>
        </template>

        <el-form-item label="备注">
          <el-input
            v-model="handleForm.remark"
            type="textarea"
            :rows="2"
            maxlength="200"
            show-word-limit
            placeholder="处置说明（可选）"
          />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="handleError"
        type="error"
        :closable="false"
        show-icon
        :title="handleError"
        class="result-alert"
      />

      <template #footer>
        <el-button @click="handleVisible = false">取消</el-button>
        <el-button type="primary" :loading="handleLoading" @click="submitHandle">确认处置</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { stockAlertPage, handleStockAlert } from '@/api/stockAlert'
import { adminRunStockScan } from '@/api/admin'
import { supplierList } from '@/api/merchant'
import { useUserStore } from '@/stores/user'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'
import LazyImg from '@/components/LazyImg.vue'

const userStore = useUserStore()
const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('PENDING')
const resultRef = ref(null)
const errorText = ref('')

const statusTypeMap = { PENDING: 'warning', HANDLED: 'success', IGNORED: 'info' }
const statusTextMap = { PENDING: '待处理', HANDLED: '已处理', IGNORED: '已忽略' }
function statusType(s) {
  return statusTypeMap[s] || 'info'
}
function statusText(s) {
  return statusTextMap[s] || s || '状态未知'
}

const lastResult = ref(null)

const emptyText = computed(() => {
  if (statusFilter.value === 'PENDING') return '当前没有待处理预警；可查看全部或立即巡检'
  if (statusFilter.value === 'HANDLED') return '还没有已处理记录；可返回待处理列表'
  return '全平台暂无库存预警，库存处于健康水位'
})

function switchFilter(value) {
  statusFilter.value = value
  load(1, true)
}

function goProduct(row) {
  if (!row || !row.productId) {
    ElMessage.warning('该预警未关联商品，无法跳转')
    return
  }
  window.open(`/product/${row.productId}`, '_blank', 'noopener')
}

function nowText() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} `
    + `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

async function load(p, shouldScroll = false) {
  if (p) page.value = p
  loading.value = true
  errorText.value = ''
  try {
    const params = { page: page.value, size: size.value }
    if (statusFilter.value) params.status = statusFilter.value
    const res = await stockAlertPage(params)
    rows.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    errorText.value = humanError(e, '库存预警加载失败，请稍后重试')
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
  // 仅用户主动筛选/巡检后滚动到结果区
  if (shouldScroll) await scrollToResult(resultRef)
}

/* ---------------- 处置弹窗 ---------------- */
const handleVisible = ref(false)
const handleLoading = ref(false)
const handleRow = ref(null)
const handleSuppliers = ref([])
const handleForm = ref({
  action: 'RESTOCK',
  quantity: 10,
  supplierId: null,
  unitPrice: null,
  threshold: 10,
  promoMode: 'RATE',
  discountRate: 0.7,
  promoPrice: null,
  remark: ''
})
const handleSupplierOptions = computed(() =>
  handleSuppliers.value.map((s) => ({ ...s, expired: s.qualificationStatus === 'EXPIRED' }))
)
const handleError = ref('')

function openHandle(row) {
  handleRow.value = row
  handleSuppliers.value = []
  handleError.value = ''
  handleForm.value = {
    action: 'RESTOCK',
    quantity: Math.max(10, (row.alertThreshold || 0) * 2 - (row.currentStock || 0)),
    supplierId: null,
    unitPrice: null,
    threshold: row.alertThreshold || 10,
    promoMode: 'RATE',
    discountRate: 0.7,
    promoPrice: null,
    remark: ''
  }
  handleVisible.value = true
  loadHandleSuppliers()
}

/** 供应商档案仅商家身份可读取；管理员无该权限时退化为纯数量输入，不阻塞处置 */
async function loadHandleSuppliers() {
  if (userStore.role !== 'MERCHANT') return
  try {
    const res = await supplierList()
    handleSuppliers.value = res.data || []
  } catch (e) {
    handleSuppliers.value = []
  }
}

function actionPayload() {
  const f = handleForm.value
  const payload = { action: f.action, remark: f.remark }
  if (f.action === 'RESTOCK') {
    payload.quantity = f.quantity
    if (f.supplierId) payload.supplierId = f.supplierId
    if (f.unitPrice != null) payload.unitPrice = f.unitPrice
  } else if (f.action === 'ADJUST_THRESHOLD') {
    payload.threshold = f.threshold
  } else if (f.action === 'EXPIRING_PROMO') {
    if (f.promoMode === 'RATE') payload.discountRate = f.discountRate
    else payload.promoPrice = f.promoPrice
  }
  return payload
}

async function submitHandle() {
  if (!handleRow.value) return
  handleLoading.value = true
  handleError.value = ''
  try {
    const form = { ...handleForm.value }
    const target = handleRow.value
    const res = await handleStockAlert(target.id, actionPayload())
    const d = res.data || {}
    // 就地回写结果，不立刻重载列表，避免“点完看不到结果”
    const row = rows.value.find((r) => r.id === d.id || r.id === target.id)
    if (row) {
      row.status = 'HANDLED'
      row.statusText = '已处理'
      row.handledActionText = d.actionText || '已处理'
      row.handledQuantity = d.action === 'RESTOCK' ? form.quantity : null
      row.handledRefNo = d.purchaseNo || null
      row.handledByName = userStore.userInfo?.nickname || userStore.userInfo?.username || null
      row.handledAt = nowText()
      row.handledRemark = form.remark || null
      if (d.stock != null) row.currentStock = d.stock
      if (d.alertThreshold != null) row.alertThreshold = d.alertThreshold
    }
    lastResult.value = {
      type: 'success',
      title: `${d.actionText || '处置完成'}：${target.productName}`,
      detail: d.message || '处置已生效',
      at: nowText()
    }
    handleVisible.value = false
    ElMessage.success(d.message || '处置完成')
    await scrollToResult(resultRef)
  } catch (e) {
    handleError.value = e?.response?.data?.message || e?.message || '处置失败，请稍后重试'
  } finally {
    handleLoading.value = false
  }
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
    await load(1, true)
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
      { prop: (r) => r.handledActionText || (r.status === 'HANDLED' ? '已处理' : ''), label: '处置方式' },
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
.result-alert {
  margin-bottom: 10px;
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
.cell-sub {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.5;
}
.handle-head {
  font-size: var(--fs-base);
  color: var(--text-2);
  line-height: 1.8;
}
.handle-tip {
  margin: 0 0 8px 104px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.handle-main {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.handle-qty {
  color: var(--brand-green);
  font-weight: 600;
}
.handle-ref {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.handle-meta {
  display: flex;
  gap: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}
.handle-remark {
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-top: 2px;
}
</style>
