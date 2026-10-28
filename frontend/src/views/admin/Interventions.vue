<template>
  <div class="admin-interventions">
    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <el-tab-pane label="用户介入工单" name="tickets">
          <div class="toolbar">
            <el-radio-group v-model="ticketStatus" @change="loadTickets">
              <el-radio-button value="ACTIVE">处理中</el-radio-button>
              <el-radio-button value="RESOLVED_REFUND">已退款</el-radio-button>
              <el-radio-button value="REJECTED">已驳回</el-radio-button>
              <el-radio-button value="">全部</el-radio-button>
            </el-radio-group>
            <div class="toolbar-right">
              <span class="hint">平台 24 小时处理时限；逾期未处理的工单会标红</span>
              <el-button @click="loadTickets">刷新</el-button>
            </div>
          </div>

          <el-table :data="tickets" v-loading="ticketLoading" border stripe>
            <el-table-column label="工单" min-width="170">
              <template #default="{ row }">
                <div class="cell-strong">{{ row.ticketNo }}</div>
                <div class="cell-sub">{{ row.sourceText }}</div>
              </template>
            </el-table-column>
            <el-table-column label="类型" min-width="150">
              <template #default="{ row }">
                <el-tag size="small" effect="plain">{{ row.typeText }}</el-tag>
                <div v-if="row.type === 'DELAY'" class="cell-sub">超时 {{ row.delayMinutes }} 分钟</div>
              </template>
            </el-table-column>
            <el-table-column label="订单 / 实付" min-width="190">
              <template #default="{ row }">
                <div class="cell-strong">{{ row.orderNo }}</div>
                <div class="cell-sub">
                  {{ row.orderStatusText }} · ¥{{ format(row.orderPayAmount) }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="用户 / 商家" min-width="180">
              <template #default="{ row }">
                <div>{{ row.userName || '--' }} <span class="cell-sub">{{ row.userPhone }}</span></div>
                <div class="cell-sub">{{ row.merchantName }}</div>
              </template>
            </el-table-column>
            <el-table-column label="平台核算" width="110" align="right">
              <template #default="{ row }">
                <span class="amount">¥{{ format(row.refundAmount) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="140">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)" size="small">{{ row.statusText }}</el-tag>
                <el-tag v-if="row.overdue" type="danger" size="small" style="margin-left: 4px"
                  >已逾期</el-tag
                >
              </template>
            </el-table-column>
            <el-table-column label="时限 / 已等待" min-width="170">
              <template #default="{ row }">
                <div>{{ row.slaDeadline || '--' }}</div>
                <div class="cell-sub">已等待 {{ row.ageMinutes }} 分钟</div>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="100" align="center" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.active"
                  link
                  type="primary"
                  @click="openHandle(row)"
                  >处理</el-button
                >
                <span v-else class="cell-sub">已完结</span>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!ticketLoading && !tickets.length" description="暂无介入工单" />
        </el-tab-pane>

        <el-tab-pane label="SLA 履约告警" name="sla">
          <div class="toolbar">
            <el-radio-group v-model="slaStatus" @change="loadSla">
              <el-radio-button value="PENDING">待处理</el-radio-button>
              <el-radio-button value="HANDLED">已处理</el-radio-button>
              <el-radio-button value="">全部</el-radio-button>
            </el-radio-group>
            <div class="toolbar-right">
              <span class="hint">定时任务每 5 分钟扫描一次在途超时订单</span>
              <el-button :loading="slaScanning" @click="runSlaScan">立即扫描</el-button>
              <el-button @click="loadSla">刷新</el-button>
            </div>
          </div>
          <el-table :data="slaAlerts" v-loading="slaLoading" border stripe>
            <el-table-column prop="orderNo" label="订单号" min-width="190" />
            <el-table-column label="预计送达" min-width="170">
              <template #default="{ row }">{{ row.expectedArrivalTime || '--' }}</template>
            </el-table-column>
            <el-table-column label="超时" width="110" align="center">
              <template #default="{ row }">
                <span class="overdue">{{ row.overdueMinutes }} 分钟</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag :type="row.status === 'PENDING' ? 'warning' : 'success'" size="small">
                  {{ row.status === 'PENDING' ? '待处理' : '已处理' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="告警时间" min-width="170">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="处理时间" min-width="170">
              <template #default="{ row }">{{ formatTime(row.handledAt, '--') }}</template>
            </el-table-column>
            <el-table-column label="操作" width="100" align="center" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.status === 'PENDING'"
                  link
                  type="primary"
                  @click="handleSla(row)"
                  >处理</el-button
                >
                <span v-else class="cell-sub">已处理</span>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!slaLoading && !slaAlerts.length" description="暂无 SLA 告警" />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 处理介入工单 -->
    <el-dialog v-model="handleVisible" title="处理平台介入工单" width="600px" append-to-body>
      <template v-if="handleRow">
        <el-descriptions :column="1" border size="small" class="handle-desc">
          <el-descriptions-item label="工单号">{{ handleRow.ticketNo }}</el-descriptions-item>
          <el-descriptions-item label="订单">
            {{ handleRow.orderNo }}（{{ handleRow.orderStatusText }} · 实付
            ¥{{ format(handleRow.orderPayAmount) }}）
          </el-descriptions-item>
          <el-descriptions-item label="用户诉求">
            {{ handleRow.typeText }}：{{ handleRow.reason }}
          </el-descriptions-item>
          <el-descriptions-item label="联系人">
            {{ handleRow.receiverName || '--' }} {{ handleRow.receiverPhone }}
          </el-descriptions-item>
          <el-descriptions-item label="平台核算">
            ¥{{ format(handleRow.refundAmount) }}
          </el-descriptions-item>
        </el-descriptions>

        <el-form label-width="96px" class="handle-form">
          <el-form-item label="处理方式">
            <el-radio-group v-model="handleForm.action">
              <el-radio value="REFUND">平台先行退款</el-radio>
              <el-radio value="URGE">责令商家限时处理</el-radio>
              <el-radio value="REJECT">驳回介入</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item
            v-if="handleForm.action === 'REFUND' && needAmountInput"
            label="退款金额"
          >
            <el-input-number
              v-model="handleForm.refundAmount"
              :min="0.01"
              :precision="2"
              :step="5"
              style="width: 200px"
            />
            <span class="cell-sub" style="margin-left: 8px">该类型未自动核算，请人工填写</span>
          </el-form-item>
          <el-form-item label="处理说明" required>
            <el-input
              v-model="handleForm.remark"
              type="textarea"
              :rows="3"
              maxlength="500"
              show-word-limit
              :placeholder="remarkPlaceholder"
            />
          </el-form-item>
        </el-form>

        <el-alert
          v-if="handleForm.action === 'REFUND' && handleRow.type === 'REFUND_REJECTED'"
          type="warning"
          :closable="false"
          show-icon
          title="全额退款将取消订单并原路退回；部分退款只回补对应商品库存"
        />
        <el-alert
          v-else-if="handleForm.action === 'URGE'"
          type="info"
          :closable="false"
          show-icon
          title="责令后工单转为「已责令商家处理」，24 小时内商家未解决平台可再次直接判退"
        />
      </template>
      <template #footer>
        <el-button @click="handleVisible = false">取消</el-button>
        <el-button type="primary" :loading="handleSubmitting" @click="submitHandle">确认处理</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminPlatformTickets,
  adminPlatformHandle,
  adminSlaAlerts,
  adminHandleSlaAlert,
  adminRunSlaScan
} from '@/api/admin'
import { formatTime } from '@/utils/formatTime'

const tab = ref('tickets')
const ticketStatus = ref('ACTIVE')
const tickets = ref([])
const ticketLoading = ref(false)
const slaStatus = ref('PENDING')
const slaAlerts = ref([])
const slaLoading = ref(false)
const slaScanning = ref(false)

const handleVisible = ref(false)
const handleRow = ref(null)
const handleSubmitting = ref(false)
const handleForm = ref({ action: 'REFUND', remark: '', refundAmount: null })

const needAmountInput = computed(
  () => handleRow.value && !(Number(handleRow.value.refundAmount) > 0)
)
const remarkPlaceholder = computed(() => {
  if (handleForm.value.action === 'REFUND') return '如：平台核实商家超时未处理，判定先行退款'
  if (handleForm.value.action === 'URGE') return '如：请商家 2 小时内联系用户并给出补送方案'
  return '驳回理由（至少 4 个字），会展示给用户'
})

function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}
function statusType(s) {
  return (
    { PENDING: 'warning', PROCESSING: 'primary', RESOLVED_REFUND: 'success', REJECTED: 'info' }[s] ||
    'info'
  )
}

async function loadTickets() {
  ticketLoading.value = true
  try {
    const res = await adminPlatformTickets(
      ticketStatus.value ? { status: ticketStatus.value } : {}
    )
    tickets.value = res.data || []
  } catch (e) {
    tickets.value = []
  } finally {
    ticketLoading.value = false
  }
}

async function loadSla() {
  slaLoading.value = true
  try {
    const res = await adminSlaAlerts(slaStatus.value ? { status: slaStatus.value } : {})
    slaAlerts.value = res.data || []
  } catch (e) {
    slaAlerts.value = []
  } finally {
    slaLoading.value = false
  }
}

async function runSlaScan() {
  slaScanning.value = true
  try {
    const res = await adminRunSlaScan()
    ElMessage.success(`本轮新增 ${Number(res.data) || 0} 条 SLA 告警`)
    await loadSla()
  } catch (e) {
    console.warn('[admin/Interventions] SLA 扫描失败', e)
  } finally {
    slaScanning.value = false
  }
}

function onTabChange(name) {
  if (name === 'tickets') loadTickets()
  else loadSla()
}

function openHandle(row) {
  handleRow.value = row
  handleForm.value = {
    action: 'REFUND',
    remark: '',
    refundAmount: Number(row.refundAmount) > 0 ? Number(row.refundAmount) : null
  }
  handleVisible.value = true
}

async function submitHandle() {
  const f = handleForm.value
  if (!f.remark || f.remark.trim().length < 2) {
    ElMessage.warning('请填写处理说明')
    return
  }
  if (f.action === 'REFUND' && needAmountInput.value && !(Number(f.refundAmount) > 0)) {
    ElMessage.warning('请填写本次退款金额')
    return
  }
  const tips = {
    REFUND: `确认对订单 ${handleRow.value.orderNo} 执行平台退款？`,
    URGE: '确认责令商家限时处理？商家会收到平台提醒。',
    REJECT: '确认驳回本次介入？用户会收到驳回理由。'
  }
  await ElMessageBox.confirm(tips[f.action], '请确认', { type: 'warning' })
  handleSubmitting.value = true
  try {
    await adminPlatformHandle(handleRow.value.ticketNo, {
      action: f.action,
      remark: f.remark.trim(),
      refundAmount: f.action === 'REFUND' && needAmountInput.value ? f.refundAmount : undefined
    })
    ElMessage.success('处理完成')
    handleVisible.value = false
    await loadTickets()
  } catch (e) {
    /* 响应拦截器已提示错误 */
  } finally {
    handleSubmitting.value = false
  }
}

async function handleSla(row) {
  await ElMessageBox.confirm(`确认将订单 ${row.orderNo} 的 SLA 告警标记为已处理？`, '处理告警', {
    type: 'warning'
  })
  await adminHandleSlaAlert(row.id)
  ElMessage.success('已处理')
  await loadSla()
}

onMounted(loadTickets)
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
  gap: 10px;
}
.hint {
  font-size: 12px;
  color: var(--text-3, #909399);
}
.cell-strong {
  font-weight: 600;
}
.cell-sub {
  font-size: 12px;
  color: var(--text-3, #909399);
}
.amount {
  font-weight: 600;
  color: #e6a23c;
}
.overdue {
  color: #f56c6c;
  font-weight: 600;
}
.handle-desc {
  margin-bottom: 14px;
}
.handle-form {
  margin-top: 6px;
}
</style>
