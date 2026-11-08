<template>
  <div class="admin-interventions">
    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <el-tab-pane label="用户介入工单" name="tickets">
          <div class="toolbar">
            <el-radio-group v-model="ticketStatus" @change="loadTickets(true)">
              <el-radio-button value="ACTIVE">处理中</el-radio-button>
              <el-radio-button value="RESOLVED_REFUND">已退款</el-radio-button>
              <el-radio-button value="REJECTED">已驳回</el-radio-button>
              <el-radio-button value="">全部</el-radio-button>
            </el-radio-group>
            <div class="toolbar-right">
              <span class="hint">平台 24 小时处理时限；逾期未处理的工单会标红</span>
              <el-button @click="loadTickets(true)">刷新</el-button>
            </div>
          </div>

          <el-alert
            v-if="ticketError"
            type="error"
            :closable="false"
            show-icon
            :title="ticketError"
            class="result-alert"
          />

          <el-table
            ref="ticketsRef"
            :data="tickets"
            v-loading="ticketLoading"
            border
            stripe
            empty-text="暂无介入工单"
          >
            <el-table-column label="工单" min-width="160">
              <template #default="{ row }">
                <div class="cell-strong">{{ row.ticketNo }}</div>
                <div class="cell-sub">{{ row.sourceText }}</div>
              </template>
            </el-table-column>
            <el-table-column label="类型" min-width="130">
              <template #default="{ row }">
                <el-tag size="small" effect="plain">{{ row.typeText }}</el-tag>
                <div v-if="row.type === 'DELAY'" class="cell-sub">超时 {{ row.delayMinutes }} 分钟</div>
              </template>
            </el-table-column>
            <el-table-column label="订单 / 实付" min-width="170">
              <template #default="{ row }">
                <div class="cell-strong">{{ row.orderNo }}</div>
                <div class="cell-sub">
                  {{ row.orderStatusText }} · ¥{{ format(row.orderPayAmount) }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="用户 / 商家" min-width="160">
              <template #default="{ row }">
                <div>{{ row.userName || '--' }} <span class="cell-sub">{{ row.userPhone }}</span></div>
                <div class="cell-sub">{{ row.merchantName }}</div>
              </template>
            </el-table-column>
            <el-table-column label="收货人 / 电话" width="170">
              <template #default="{ row }">
                <div>
                  {{ row.receiverName || '--' }}
                  <el-button link type="primary" size="small" @click="openUnmask(row)">明文</el-button>
                </div>
                <div class="cell-sub">{{ row.receiverPhone || '--' }}</div>
              </template>
            </el-table-column>
            <el-table-column label="平台核算" width="100" align="right">
              <template #default="{ row }">
                <span class="amount">¥{{ format(row.refundAmount) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="120">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)" size="small">{{ row.statusText }}</el-tag>
                <el-tag v-if="row.overdue" type="danger" size="small" style="margin-left: 4px"
                  >已逾期</el-tag
                >
              </template>
            </el-table-column>
            <el-table-column label="时限 / 已等待" min-width="150">
              <template #default="{ row }">
                <div>{{ row.slaDeadline || '--' }}</div>
                <div class="cell-sub">已等待 {{ row.ageMinutes }} 分钟</div>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90" align="center" fixed="right">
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
        </el-tab-pane>

        <el-tab-pane label="SLA 履约告警" name="sla">
          <div class="toolbar">
            <el-radio-group v-model="slaStatus" @change="loadSla(true)">
              <el-radio-button value="PENDING">待处理</el-radio-button>
              <el-radio-button value="URGED">已责令</el-radio-button>
              <el-radio-button value="HANDLED">已处理</el-radio-button>
              <el-radio-button value="">全部</el-radio-button>
            </el-radio-group>
            <div class="toolbar-right">
              <span class="hint">定时任务每 5 分钟扫描一次在途超时订单；处理须选择处理方式并留痕说明</span>
              <el-button :loading="slaScanning" @click="runSlaScan">立即扫描</el-button>
              <el-button @click="loadSla(true)">刷新</el-button>
            </div>
          </div>
          <el-alert
            v-if="slaError"
            type="error"
            :closable="false"
            show-icon
            :title="slaError"
            class="result-alert"
          />
          <el-table
            ref="slaRef"
            :data="slaAlerts"
            v-loading="slaLoading"
            border
            stripe
            empty-text="暂无 SLA 告警"
          >
            <el-table-column prop="orderNo" label="订单号" min-width="180" />
            <el-table-column label="订单状态" width="100">
              <template #default="{ row }">{{ row.orderStatusText || '--' }}</template>
            </el-table-column>
            <el-table-column label="预计送达" min-width="165">
              <template #default="{ row }">{{ row.expectedArrivalTime || '--' }}</template>
            </el-table-column>
            <el-table-column label="超时" width="100" align="center">
              <template #default="{ row }">
                <span class="overdue">{{ row.overdueMinutes }} 分钟</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="slaStatusType(row.status)" size="small">
                  {{ slaStatusText(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="处理方式" width="110">
              <template #default="{ row }">
                <el-tag v-if="row.handleAction" :type="slaActionType(row.handleAction)" size="small" effect="plain">
                  {{ slaActionText(row.handleAction) }}
                </el-tag>
                <span v-else class="cell-sub">--</span>
              </template>
            </el-table-column>
            <el-table-column label="处理说明 / 处理人" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">
                <span v-if="row.handleRemark">{{ row.handleRemark }}</span>
                <span v-else class="cell-sub">--</span>
                <div v-if="row.handledBy" class="cell-sub">{{ row.handledBy }}</div>
              </template>
            </el-table-column>
            <el-table-column label="告警时间" min-width="165">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="处理时间" min-width="165">
              <template #default="{ row }">{{ formatTime(row.handledAt, '--') }}</template>
            </el-table-column>
            <el-table-column label="操作" width="100" align="center" fixed="right">
              <template #default="{ row }">
                <el-button v-if="row.status !== 'HANDLED'" link type="primary" @click="openSlaHandle(row)"
                  >处理</el-button
                >
                <span v-else class="cell-sub">已处理</span>
              </template>
            </el-table-column>
          </el-table>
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

    <!-- 处理 SLA 告警（闭环：处理方式 + 处理说明 + 真实副作用） -->
    <el-dialog v-model="slaVisible" title="处理 SLA 履约告警" width="600px" append-to-body>
      <template v-if="slaRow">
        <el-descriptions :column="1" border size="small" class="handle-desc">
          <el-descriptions-item label="订单">
            {{ slaRow.orderNo }}（{{ slaRow.orderStatusText || '状态未知' }}）
          </el-descriptions-item>
          <el-descriptions-item label="履约情况">
            预计送达 {{ slaRow.expectedArrivalTime || '--' }}，已超时
            <span class="overdue">{{ slaRow.overdueMinutes }} 分钟</span>
            <el-tag v-if="slaRow.status === 'URGED'" type="warning" size="small" style="margin-left: 8px"
              >已责令商家</el-tag
            >
          </el-descriptions-item>
          <el-descriptions-item label="联系人">
            {{ slaRow.receiverName || '--' }} {{ slaRow.receiverPhone }}
          </el-descriptions-item>
          <el-descriptions-item v-if="slaRow.handleRemark" label="上次处理">
            {{ slaActionText(slaRow.handleAction) }}：{{ slaRow.handleRemark }}（{{ slaRow.handledBy }}）
          </el-descriptions-item>
        </el-descriptions>

        <el-form label-width="96px" class="handle-form">
          <el-form-item label="处理方式">
            <el-radio-group v-model="slaForm.action">
              <el-radio value="URGE" :disabled="slaRow.status !== 'PENDING'">责令商家限时处理</el-radio>
              <el-radio value="COMPENSATE">平台主动赔付</el-radio>
              <el-radio value="CLOSE">关闭告警</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="处理说明" required>
            <el-input
              v-model="slaForm.remark"
              type="textarea"
              :rows="3"
              maxlength="500"
              show-word-limit
              :placeholder="slaRemarkPlaceholder"
            />
          </el-form-item>
        </el-form>

        <el-alert
          v-if="slaForm.action === 'URGE'"
          type="warning"
          :closable="false"
          show-icon
          title="商家会收到 24 小时限时处理通知，告警转「已责令」；商家在商家端处理完成后标记已处理"
        />
        <el-alert
          v-else-if="slaForm.action === 'COMPENSATE'"
          type="info"
          :closable="false"
          show-icon
          title="按「超时必赔」链路赔付（退配送费/发补偿券），幂等防重不会重复扣付；赔付结果会通知用户与商家"
        />
        <el-alert
          v-else
          type="info"
          :closable="false"
          show-icon
          title="仅关闭告警，不做任何赔付或通知；适用于误报或订单已恢复履约"
        />
      </template>
      <template #footer>
        <el-button @click="slaVisible = false">取消</el-button>
        <el-button type="primary" :loading="slaSubmitting" @click="submitSlaHandle">确认处理</el-button>
      </template>
    </el-dialog>

    <!-- 查看明文（高权限，写审计日志） -->
    <el-dialog v-model="unmaskVisible" title="收货人明文" width="600px" append-to-body>
      <template v-if="unmaskData">
        <el-descriptions :column="1" border size="small" class="handle-desc">
          <el-descriptions-item label="订单号">{{ unmaskData.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="收货人">{{ unmaskData.receiverName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="联系电话">{{ unmaskData.receiverPhone || '—' }}</el-descriptions-item>
          <el-descriptions-item label="完整地址">{{ unmaskData.receiverAddress || '—' }}</el-descriptions-item>
        </el-descriptions>
        <el-alert type="warning" :closable="false" show-icon>
          <template #title>
            本次查看已记录审计：操作人 {{ unmaskData.operatorName || '—' }} / 时间
            {{ formatTime(unmaskData.createdAt) }} / 编号 {{ unmaskData.auditId }}
          </template>
        </el-alert>
      </template>
      <template #footer>
        <el-button type="primary" @click="unmaskVisible = false">关闭</el-button>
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
  adminRunSlaScan,
  adminUnmask
} from '@/api/admin'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'

const tab = ref('tickets')
const ticketStatus = ref('ACTIVE')
const tickets = ref([])
const ticketLoading = ref(false)
const ticketsRef = ref(null)
const ticketError = ref('')
const slaStatus = ref('PENDING')
const slaAlerts = ref([])
const slaLoading = ref(false)
const slaRef = ref(null)
const slaError = ref('')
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

async function loadTickets(shouldScroll = false) {
  ticketLoading.value = true
  ticketError.value = ''
  try {
    const res = await adminPlatformTickets(
      ticketStatus.value ? { status: ticketStatus.value } : {}
    )
    tickets.value = res.data || []
  } catch (e) {
    ticketError.value = humanError(e, '平台工单加载失败，请稍后重试')
    tickets.value = []
  } finally {
    ticketLoading.value = false
  }
  // 仅用户主动筛选/刷新时滚动到工单表
  if (shouldScroll) await scrollToResult(ticketsRef)
}

async function loadSla(shouldScroll = false) {
  slaLoading.value = true
  slaError.value = ''
  try {
    const res = await adminSlaAlerts(slaStatus.value ? { status: slaStatus.value } : {})
    slaAlerts.value = res.data || []
  } catch (e) {
    slaError.value = humanError(e, '履约告警加载失败，请稍后重试')
    slaAlerts.value = []
  } finally {
    slaLoading.value = false
  }
  // 仅用户主动筛选/刷新时滚动到 SLA 告警表
  if (shouldScroll) await scrollToResult(slaRef)
}

async function runSlaScan() {
  slaScanning.value = true
  try {
    const res = await adminRunSlaScan()
    ElMessage.success(`本轮新增 ${Number(res.data) || 0} 条 SLA 告警`)
    await loadSla()
    // 扫描完成后把最新告警表带入视口
    await scrollToResult(slaRef)
  } catch (e) {
    slaError.value = humanError(e, '告警扫描失败，请稍后重试')
  } finally {
    slaScanning.value = false
  }
}

function onTabChange(name) {
  if (name === 'tickets') loadTickets(true)
  else loadSla(true)
}

/* ---------- SLA 告警闭环处理 ---------- */
const slaVisible = ref(false)
const slaRow = ref(null)
const slaSubmitting = ref(false)
const slaForm = ref({ action: 'URGE', remark: '' })

const SLA_STATUS = {
  PENDING: { text: '待处理', type: 'warning' },
  URGED: { text: '已责令', type: 'primary' },
  HANDLED: { text: '已处理', type: 'success' }
}
const SLA_ACTION = {
  URGE: { text: '责令商家', type: 'warning' },
  COMPENSATE: { text: '主动赔付', type: 'danger' },
  CLOSE: { text: '关闭告警', type: 'info' }
}
const slaStatusText = (s) => SLA_STATUS[s]?.text || s
const slaStatusType = (s) => SLA_STATUS[s]?.type || 'info'
const slaActionText = (a) => SLA_ACTION[a]?.text || a
const slaActionType = (a) => SLA_ACTION[a]?.type || 'info'

const slaRemarkPlaceholder = computed(() => {
  if (slaForm.value.action === 'URGE') return '如：已警告商家履约风险，请 24 小时内联系用户并给出补送方案'
  if (slaForm.value.action === 'COMPENSATE') return '如：用户等待超 2 小时且商家无响应，平台按超时必赔执行赔付'
  return '关闭理由（至少 4 个字），如：误报 / 订单已送达，无需处理'
})

function openSlaHandle(row) {
  slaRow.value = row
  // 已责令的告警不能再重复责令，默认转主动赔付
  slaForm.value = { action: row.status === 'URGED' ? 'COMPENSATE' : 'URGE', remark: '' }
  slaVisible.value = true
}

async function submitSlaHandle() {
  const f = slaForm.value
  const min = f.action === 'CLOSE' ? 4 : 2
  if (!f.remark || f.remark.trim().length < min) {
    ElMessage.warning(`请填写处理说明（至少 ${min} 个字）`)
    return
  }
  const tips = {
    URGE: `确认责令商家限时处理订单 ${slaRow.value.orderNo} 的超时告警？`,
    COMPENSATE: `确认对订单 ${slaRow.value.orderNo} 执行平台赔付？赔付幂等，不会重复扣付。`,
    CLOSE: `确认关闭订单 ${slaRow.value.orderNo} 的超时告警？`
  }
  await ElMessageBox.confirm(tips[f.action], '请确认', { type: 'warning' })
  slaSubmitting.value = true
  try {
    const res = await adminHandleSlaAlert(slaRow.value.id, {
      action: f.action,
      remark: f.remark.trim()
    })
    ElMessage.success(res.data || '处理完成')
    slaVisible.value = false
    await loadSla()
  } catch (e) {
    /* 响应拦截器已提示错误 */
  } finally {
    slaSubmitting.value = false
  }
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

/* ---------- 查看明文（仅 ADMIN，写审计日志） ---------- */
const unmaskVisible = ref(false)
const unmaskData = ref(null)

async function openUnmask(row) {
  if (!row.orderNo) {
    ElMessage.warning('该工单缺少订单号，暂无法查看明文')
    return
  }
  let reason = ''
  try {
    const { value } = await ElMessageBox.prompt(
      `查看工单 ${row.ticketNo} 关联订单 ${row.orderNo} 的收货人明文信息。请填写查看原因（必填，最多 100 字），本次查看将写入审计日志。`,
      '查看明文',
      {
        confirmButtonText: '确认查看',
        cancelButtonText: '取消',
        inputType: 'textarea',
        inputValue: '排查风控告警',
        inputPlaceholder: '如：核实平台介入工单收货信息',
        inputValidator: (v) => {
          const s = String(v || '').trim()
          if (!s) return '请填写查看原因'
          if (s.length > 100) return '查看原因最多 100 字'
          return true
        }
      }
    )
    reason = String(value).trim()
  } catch (e) {
    return
  }
  try {
    const res = await adminUnmask({ scene: 'ORDER', id: row.orderNo, reason })
    unmaskData.value = res.data || null
    unmaskVisible.value = true
  } catch (e) {
    ElMessage.error(humanError(e, '查看明文失败，请稍后重试'))
  }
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
.result-alert {
  margin-bottom: 10px;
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
