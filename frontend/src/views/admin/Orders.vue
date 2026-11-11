<template>
  <div class="admin-orders">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="orderNo"
            clearable
            placeholder="订单号（精确）"
            style="width: 210px"
            @keyup.enter="reload"
            @clear="reload"
          />
          <el-select
            v-model="statusFilter"
            clearable
            placeholder="全部状态"
            style="width: 130px"
            @change="reload"
          >
            <el-option v-for="s in STATUS_OPTIONS" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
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
          <el-date-picker
            v-model="dateRange"
            type="datetimerange"
            range-separator="至"
            start-placeholder="下单开始"
            end-placeholder="下单结束"
            value-format="YYYY-MM-DD HH:mm:ss"
            style="width: 360px"
            @change="reload"
          />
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
            共 <b>{{ total }}</b> 笔订单
            <span v-if="filtersActive" class="filter-hint">（已按筛选条件查询）</span>
          </span>
          <span class="hint">全平台订单 · 收货信息默认脱敏，查看明文会写入操作审计</span>
        </div>

        <el-table v-loading="loading" :data="rows" stripe class="order-table">
          <el-table-column label="订单号" min-width="190">
            <template #default="{ row }">
              <div class="cell-order-no">{{ row.orderNo }}</div>
              <div class="cell-sub">{{ fmtTime(row.createdAt) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="商家" min-width="140">
            <template #default="{ row }">
              {{ row.merchantName || (row.merchantId ? `商家 #${row.merchantId}` : '--') }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110" align="center">
            <template #default="{ row }">
              <el-tag :type="statusType(row.status)" size="small" effect="plain" round>
                {{ row.statusText || row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="类型" width="100" align="center">
            <template #default="{ row }">{{ row.orderTypeText || '--' }}</template>
          </el-table-column>
          <el-table-column label="实付" width="110" align="right">
            <template #default="{ row }">
              <span class="price">¥{{ money(row.payAmount) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="收货人" width="100">
            <template #default="{ row }">{{ row.receiverName || '--' }}</template>
          </el-table-column>
          <el-table-column label="联系电话" width="130">
            <template #default="{ row }">{{ row.receiverPhone || '--' }}</template>
          </el-table-column>
          <el-table-column label="收货地址（脱敏）" min-width="180">
            <template #default="{ row }">{{ row.receiverAddress || '--' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty
              :description="filtersActive ? '没有符合筛选条件的订单' : '暂无订单数据'"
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

    <el-drawer v-model="drawerVisible" title="订单详情" size="720px" @closed="onDrawerClosed">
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
            <el-button size="small" :loading="detailLoading" @click="loadDetail(detailOrderNo)">
              重新加载
            </el-button>
          </div>
        </el-alert>

        <template v-else-if="detail">
          <section class="detail-section">
            <h4 class="section-title">基本信息</h4>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
              <el-descriptions-item label="状态">
                <el-tag :type="statusType(detail.status)" size="small" effect="plain" round>
                  {{ detail.statusText || detail.status }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="商家">
                {{ detail.merchantName || (detail.merchantId ? `商家 #${detail.merchantId}` : '--') }}
              </el-descriptions-item>
              <el-descriptions-item label="类型">{{ detail.orderTypeText || '--' }}</el-descriptions-item>
              <el-descriptions-item label="下单时间">{{ fmtTime(detail.createdAt) }}</el-descriptions-item>
              <el-descriptions-item label="支付时间">{{ fmtTime(detail.payTime) }}</el-descriptions-item>
              <el-descriptions-item label="发货时间">{{ fmtTime(detail.shipTime) }}</el-descriptions-item>
              <el-descriptions-item label="收货时间">{{ fmtTime(detail.receiveTime) }}</el-descriptions-item>
              <el-descriptions-item label="买家备注" :span="2">
                {{ detail.remark || '无' }}
              </el-descriptions-item>
            </el-descriptions>
          </section>

          <section class="detail-section">
            <div class="section-head">
              <h4 class="section-title">收货信息</h4>
              <el-button
                v-if="!revealData"
                size="small"
                type="primary"
                plain
                :loading="revealLoading"
                @click="revealReceiver"
              >
                查看收货人明文
              </el-button>
              <el-tag v-else type="warning" size="small" effect="plain">已展示明文（已记审计）</el-tag>
            </div>
            <el-descriptions :column="1" border size="small">
              <el-descriptions-item label="收货人">{{ receiverOf('receiverName') }}</el-descriptions-item>
              <el-descriptions-item label="联系电话">{{ receiverOf('receiverPhone') }}</el-descriptions-item>
              <el-descriptions-item label="收货地址">{{ receiverOf('receiverAddress') }}</el-descriptions-item>
            </el-descriptions>
            <p v-if="revealData" class="reveal-tip">
              明文查看已写入操作审计（场景：管理端订单查看），操作留痕不可删除。
            </p>
          </section>

          <section class="detail-section">
            <h4 class="section-title">商品与优惠分摊</h4>
            <el-table :data="detail.items || []" size="small" border>
              <el-table-column label="商品" min-width="180">
                <template #default="{ row }">
                  <div class="cell-product">
                    <el-image :src="withImageVersion(row.productImage)" fit="cover" class="cell-img" lazy>
                      <template #error>
                        <div class="cell-img-fallback">无图</div>
                      </template>
                    </el-image>
                    <div class="cell-main">
                      <div class="cell-name">{{ row.productName || '--' }}</div>
                      <div class="cell-sub">{{ row.specName || '默认规格' }}</div>
                    </div>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="单价" width="90" align="right">
                <template #default="{ row }">¥{{ money(row.price) }}</template>
              </el-table-column>
              <el-table-column label="数量" width="70" align="center">
                <template #default="{ row }">x{{ row.quantity }}</template>
              </el-table-column>
              <el-table-column label="小计" width="100" align="right">
                <template #default="{ row }">¥{{ money(row.subtotal) }}</template>
              </el-table-column>
              <el-table-column label="优惠分摊" width="110" align="right">
                <template #default="{ row }">
                  <span :class="{ deduction: Number(row.discountAmount) > 0 }">
                    {{ row.discountAmount == null ? '—' : `-¥${money(row.discountAmount)}` }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
          </section>

          <section class="detail-section">
            <h4 class="section-title">金额明细</h4>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="商品总额">¥{{ money(detail.totalAmount) }}</el-descriptions-item>
              <el-descriptions-item label="运费">¥{{ money(detail.freightAmount) }}</el-descriptions-item>
              <el-descriptions-item label="优惠券">-¥{{ money(detail.couponDiscount) }}</el-descriptions-item>
              <el-descriptions-item label="会员优惠">-¥{{ money(detail.memberDiscount) }}</el-descriptions-item>
              <el-descriptions-item label="积分抵扣">
                -¥{{ money(detail.pointsDiscount) }}
                <span v-if="detail.pointsUsed" class="cell-sub">（{{ detail.pointsUsed }} 积分）</span>
              </el-descriptions-item>
              <el-descriptions-item label="实付">
                <span class="price">¥{{ money(detail.payAmount) }}</span>
              </el-descriptions-item>
            </el-descriptions>
          </section>

          <section class="detail-section">
            <h4 class="section-title">支付与退款</h4>
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="支付时间">{{ fmtTime(detail.payTime) }}</el-descriptions-item>
              <el-descriptions-item label="退款状态">
                {{ detail.refundStatusText || '无退款' }}
              </el-descriptions-item>
              <el-descriptions-item label="退款金额">¥{{ money(detail.refundAmount) }}</el-descriptions-item>
              <el-descriptions-item label="部分退款">¥{{ money(detail.partialRefundAmount) }}</el-descriptions-item>
            </el-descriptions>
          </section>

          <section class="detail-section">
            <h4 class="section-title">物流轨迹</h4>
            <el-descriptions :column="2" border size="small" class="logistics-meta">
              <el-descriptions-item label="配送方式">{{ detail.deliveryModeText || '--' }}</el-descriptions-item>
              <el-descriptions-item label="配送渠道">
                {{ detail.deliveryChannel === 'PLATFORM' ? '平台运力' : '商家自配送' }}
              </el-descriptions-item>
              <el-descriptions-item label="运单号">{{ detail.waybillNo || '--' }}</el-descriptions-item>
              <el-descriptions-item label="骑手">{{ detail.riderName || '--' }}</el-descriptions-item>
            </el-descriptions>
            <el-timeline v-if="logisticsSteps.length" class="timeline">
              <el-timeline-item
                v-for="(step, idx) in logisticsSteps"
                :key="idx"
                :timestamp="step.time || ''"
                :type="idx === logisticsSteps.length - 1 ? 'success' : 'primary'"
              >
                {{ step.text }}
              </el-timeline-item>
            </el-timeline>
            <el-empty v-else description="暂无物流轨迹" :image-size="56" />
          </section>

          <section class="detail-section">
            <h4 class="section-title">售后记录</h4>
            <el-table v-if="detail.aftersaleTickets && detail.aftersaleTickets.length" :data="detail.aftersaleTickets" size="small" border>
              <el-table-column label="工单号" min-width="160" prop="ticketNo" />
              <el-table-column label="类型" width="100">
                <template #default="{ row }">{{ row.typeText || row.type }}</template>
              </el-table-column>
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <el-tag size="small" effect="plain">{{ row.statusText || row.status }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="商品" min-width="120">
                <template #default="{ row }">{{ row.productName || '--' }}</template>
              </el-table-column>
              <el-table-column label="申请金额" width="100" align="right">
                <template #default="{ row }">¥{{ money(row.applyAmount) }}</template>
              </el-table-column>
              <el-table-column label="申请时间" width="150">
                <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="原因" min-width="140" show-overflow-tooltip>
                <template #default="{ row }">{{ row.reason || '--' }}</template>
              </el-table-column>
            </el-table>
            <el-empty v-else description="暂无售后记录" :image-size="56" />
          </section>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminMerchants,
  adminOrderDetail,
  adminOrderPage,
  adminRevealOrderReceiver
} from '@/api/admin'
import { humanError } from '@/utils/error'
import { withImageVersion } from '@/utils/productImage'

const STATUS_OPTIONS = [
  { value: 'CREATED', label: '待支付' },
  { value: 'PAID', label: '已支付' },
  { value: 'SHIPPED', label: '已发货' },
  { value: 'DELIVERED', label: '已收货' },
  { value: 'COMPLETED', label: '已完成' },
  { value: 'CANCELLED', label: '已取消' }
]

const orderNo = ref('')
const statusFilter = ref('')
const merchantFilter = ref('')
const dateRange = ref(null)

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
const detailOrderNo = ref('')
const revealData = ref(null)
const revealLoading = ref(false)

const filtersActive = computed(
  () =>
    !!orderNo.value.trim() ||
    statusFilter.value !== '' ||
    merchantFilter.value !== '' ||
    (Array.isArray(dateRange.value) && dateRange.value.length === 2)
)

const logisticsSteps = computed(() => {
  const d = detail.value
  if (!d) return []
  const steps = []
  if (d.createdAt) steps.push({ time: fmtTime(d.createdAt), text: '订单创建' })
  if (d.payTime) steps.push({ time: fmtTime(d.payTime), text: '支付成功' })
  if (d.shipTime) {
    steps.push({
      time: fmtTime(d.shipTime),
      text: `已发货${d.waybillNo ? `（运单 ${d.waybillNo}）` : ''}`
    })
  }
  if (d.receiveTime) steps.push({ time: fmtTime(d.receiveTime), text: '确认收货' })
  if (d.status === 'CANCELLED') {
    steps.push({ time: '', text: `订单已取消${d.cancelReason ? `：${d.cancelReason}` : ''}` })
  }
  return steps
})

function money(v) {
  return v == null ? '--' : Number(v).toFixed(2)
}

/** 时间兼容字符串与 Jackson 数组两种序列化形态 */
function fmtTime(v) {
  if (!v) return '--'
  if (Array.isArray(v)) {
    const [y, m, d, h = 0, mi = 0, s = 0] = v
    const p = (n) => String(n).padStart(2, '0')
    return `${y}-${p(m)}-${p(d)} ${p(h)}:${p(mi)}:${p(s)}`
  }
  return String(v).replace('T', ' ')
}

function statusType(status) {
  return {
    CREATED: 'warning',
    PAID: 'primary',
    SHIPPED: 'info',
    DELIVERED: 'success',
    COMPLETED: 'success',
    CANCELLED: 'danger'
  }[status] || 'info'
}

/** 筛选条件：列表与导出共用同一套入参 */
function queryParams(extra = {}) {
  const range = Array.isArray(dateRange.value) ? dateRange.value : []
  return {
    orderNo: orderNo.value.trim() || undefined,
    status: statusFilter.value || undefined,
    merchantId: merchantFilter.value === '' ? undefined : merchantFilter.value,
    startTime: range[0] || undefined,
    endTime: range[1] || undefined,
    ...extra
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
    const res = await adminOrderPage(queryParams({ page: page.value, size: size.value }))
    const data = res.data || {}
    rows.value = Array.isArray(data.records) ? data.records : []
    total.value = Number(data.total || 0)
  } catch (e) {
    // 接口失败走错误态，不落到空态
    rows.value = []
    total.value = 0
    errorText.value = humanError(e, '订单列表加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function reload() {
  page.value = 1
  load()
}

function resetFilters() {
  orderNo.value = ''
  statusFilter.value = ''
  merchantFilter.value = ''
  dateRange.value = null
  reload()
}

async function openDetail(row) {
  drawerVisible.value = true
  await loadDetail(row.orderNo)
}

async function loadDetail(no) {
  if (!no) return
  detailOrderNo.value = no
  detailLoading.value = true
  detailError.value = ''
  detail.value = null
  revealData.value = null
  try {
    const res = await adminOrderDetail(no)
    detail.value = res.data || null
    if (!detail.value) {
      detailError.value = '订单详情为空'
    }
  } catch (e) {
    detailError.value = humanError(e, '订单详情加载失败，请稍后重试')
  } finally {
    detailLoading.value = false
  }
}

function onDrawerClosed() {
  detail.value = null
  detailError.value = ''
  revealData.value = null
  detailOrderNo.value = ''
}

/** 明文只来自揭示接口，直接展示原始值，不做二次脱敏 */
function receiverOf(field) {
  if (revealData.value) return revealData.value[field] || '--'
  return detail.value?.[field] || '--'
}

async function revealReceiver() {
  if (!detail.value) return
  let reason = ''
  try {
    const { value } = await ElMessageBox.prompt(
      '请填写查看收货人明文的业务原因（至少 2 个字），本次查看会写入操作审计。',
      '查看收货人明文',
      {
        confirmButtonText: '确认查看',
        cancelButtonText: '取消',
        inputPlaceholder: '如：用户来电核对配送地址',
        inputValidator: (v) => (v && v.trim().length >= 2) || '原因至少 2 个字'
      }
    )
    reason = value.trim()
  } catch (e) {
    return
  }
  revealLoading.value = true
  try {
    const res = await adminRevealOrderReceiver(detail.value.orderNo, reason)
    revealData.value = res.data || null
    ElMessage.success('已展示明文，并写入操作审计')
  } catch (e) {
    ElMessage.error(humanError(e, '查看明文失败，请稍后重试'))
  } finally {
    revealLoading.value = false
  }
}

/** 导出当前筛选条件下的全部订单（与列表同一套筛选参数） */
async function exportCsv() {
  if (loading.value) return
  loading.value = true
  errorText.value = ''
  try {
    const exportSize = 200
    const all = []
    let current = 1
    let pages = 1
    do {
      const res = await adminOrderPage(queryParams({ page: current, size: exportSize }))
      const data = res.data || {}
      all.push(...(Array.isArray(data.records) ? data.records : []))
      pages = Number(data.pages || 1)
      current += 1
    } while (current <= pages && current <= 50)

    const header = ['订单号', '商家', '状态', '类型', '实付金额', '收货人', '联系电话', '收货地址', '下单时间']
    const lines = all.map((r) => [
      r.orderNo || '',
      r.merchantName || (r.merchantId ? `商家 #${r.merchantId}` : ''),
      r.statusText || r.status || '',
      r.orderTypeText || '',
      money(r.payAmount),
      r.receiverName || '',
      r.receiverPhone || '',
      r.receiverAddress || '',
      fmtTime(r.createdAt)
    ])
    const csv = [header, ...lines]
      .map((cols) => cols.map((c) => `"${String(c).replace(/"/g, '""')}"`).join(','))
      .join('\r\n')
    const blob = new Blob([`\ufeff${csv}`], { type: 'text/csv;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `平台订单_${new Date().toISOString().slice(0, 10)}.csv`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success(`已导出 ${all.length} 笔订单`)
  } catch (e) {
    ElMessage.error(humanError(e, '导出失败，请稍后重试'))
  } finally {
    loading.value = false
  }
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
.cell-order-no {
  font-weight: 600;
  color: var(--text-1);
  word-break: break-all;
}
.cell-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.price {
  font-weight: 600;
  color: var(--brand-accent-deep);
}
.deduction {
  color: var(--el-color-danger);
}
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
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
.reveal-tip {
  margin: 8px 0 0;
  font-size: var(--fs-xs);
  color: var(--el-color-warning);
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
.logistics-meta {
  margin-bottom: 12px;
}
.timeline {
  padding: 4px 0 0 4px;
}
</style>
