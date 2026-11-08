<template>
  <div class="capacity-risks">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="merchantId"
            placeholder="商家 ID（可空）"
            clearable
            style="width: 180px"
            @keyup.enter="reload"
          />
          <el-button type="primary" plain @click="reload(true)">查询</el-button>
        </div>
        <div class="toolbar-right">
          <span class="hint">
            运力告警可按单补派或联系商家处置；承诺送达时间全程不变
          </span>
          <el-button :loading="refreshing" @click="refresh">重新复核运力</el-button>
        </div>
      </div>

      <el-alert
        :type="overviewType"
        :closable="false"
        show-icon
        :title="overviewText"
        class="notice"
      />

      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="这些订单仍保留原半小时达承诺，需运营主动干预（补派骑手或联系商家）"
        class="notice"
      />

      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="承诺送达时间全程不变：补派骑手、联系商家都不会改写承诺时间和配送模式；已超时只能与用户协商，不能靠改时间解决"
        class="notice"
      />

      <el-alert
        v-if="lastAction"
        :type="lastAction.type"
        show-icon
        :closable="true"
        class="notice"
        @close="lastAction = null"
      >
        <template #title>{{ lastAction.title }}</template>
        <div class="cell-sub">{{ lastAction.detail }} · {{ lastAction.at }}</div>
      </el-alert>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="notice"
      />

      <el-table
        ref="resultRef"
        v-loading="loading"
        :data="rows"
        border
        stripe
        size="small"
        empty-text="暂无运力风险订单"
      >
        <el-table-column prop="orderNo" label="订单号" min-width="180" />
        <el-table-column label="商家" min-width="160">
          <template #default="{ row }">
            <div>{{ row.merchantName || ('#' + row.merchantId) }}</div>
            <div v-if="row.merchantContactPhone" class="cell-sub">
              {{ row.merchantContactName || '联系人' }} {{ row.merchantContactPhone }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="订单状态" width="120">
          <template #default="{ row }">{{ row.statusText || orderStatusText(row.status) }}</template>
        </el-table-column>
        <el-table-column label="处置状态" width="140">
          <template #default="{ row }">
            <el-tag :type="dispositionType(row)" size="small">{{ dispositionText(row) }}</el-tag>
            <div v-if="dispositionAt(row)" class="cell-sub">{{ fmt(dispositionAt(row)) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="配送模式" width="110">
          <template #default="{ row }">
            {{ row.deliveryModeText || deliveryModeText(row.deliveryMode) }}
          </template>
        </el-table-column>
        <el-table-column label="承诺送达（全程不变）" width="190">
          <template #default="{ row }">
            <div>{{ fmt(row.expectedArrivalTime) }}</div>
            <el-tag size="small" type="info" effect="plain">全程不变</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="骑手" min-width="130">
          <template #default="{ row }">
            <div>{{ row.riderName || (row.riderId ? ('#' + row.riderId) : '未派单') }}</div>
            <div v-if="row.riderMaxLoad" class="cell-sub">
              负载 {{ row.riderLoad ?? 0 }}/{{ row.riderMaxLoad }} 单
            </div>
          </template>
        </el-table-column>
        <el-table-column label="风险原因" min-width="240">
          <template #default="{ row }">
            <el-tooltip
              v-if="row.capacityRiskReason"
              :content="'原因码：' + row.capacityRiskReason"
              placement="top"
            >
              <el-tag :type="riskTagType(row.capacityRiskReason)" size="small" effect="plain">
                {{ row.capacityRiskReasonLabel || riskReasonText(row.capacityRiskReason) }}
              </el-tag>
            </el-tooltip>
            <div class="cell-sub">{{ row.capacityRiskText || '—' }}</div>
            <div class="cell-sub">
              在线骑手 {{ row.onlineRiderCount ?? '—' }} 人 · 可派
              {{ row.freeRiderCount ?? '—' }} 人
            </div>
          </template>
        </el-table-column>
        <el-table-column label="风险时间" width="170">
          <template #default="{ row }">{{ fmt(row.capacityRiskAt) }}</template>
        </el-table-column>
        <el-table-column label="收货人" width="130">
          <template #default="{ row }">
            <span>{{ row.receiverName || '—' }}</span>
            <el-button link type="primary" size="small" @click="openUnmask(row)">明文</el-button>
          </template>
        </el-table-column>
        <el-table-column prop="receiverAddress" label="收货地址" min-width="220" show-overflow-tooltip />
        <el-table-column label="操作" width="260" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :disabled="row.disposition === 'ASSIGNED'"
              @click="openAssign(row)"
            >
              {{ row.disposition === 'ASSIGNED' ? '已重派' : '补派骑手' }}
            </el-button>
            <el-button link type="warning" @click="openContact(row)">
              {{ row.capacityRiskContactedAt ? '再次联系' : '联系商家' }}
            </el-button>
            <el-button link type="info" @click="openHandle(row)">标记已处理</el-button>
            <div class="cell-sub action-tip">
              有可派骑手先补派；无骑手可派→联系商家；仍无法履约→标记并写原因
            </div>
          </template>
        </el-table-column>

        <template #empty>
          <div class="empty-wrap">
            <el-empty :description="emptyText" />
            <div class="cell-sub empty-tip">
              风险单由系统按骑手在线数、负载与承诺送达时间实时判定；补派或标记处理后会自动移出列表。
              若刚调整过骑手状态，可点「重新复核运力」立即重算。
            </div>
            <div class="empty-actions">
              <el-button @click="reload(true)">重新查询</el-button>
              <el-button v-if="merchantId" type="primary" plain @click="clearMerchant">
                清除商家筛选
              </el-button>
              <el-button v-else type="primary" :loading="refreshing" @click="refresh">
                重新复核运力
              </el-button>
            </div>
          </div>
        </template>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="total"
          :page-sizes="[10, 20, 40, 80]"
          layout="total, sizes, prev, pager, next"
          @current-change="load"
          @size-change="reload"
        />
      </div>
    </el-card>

    <!-- 补派骑手 -->
    <el-dialog v-model="assignVisible" title="补派骑手" width="640px" append-to-body>
      <template v-if="assignRow">
        <el-descriptions :column="1" border size="small" class="dialog-desc">
          <el-descriptions-item label="订单号">{{ assignRow.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="商家">
            {{ assignRow.merchantName || ('#' + assignRow.merchantId) }}
          </el-descriptions-item>
          <el-descriptions-item label="风险原因">
            {{ assignRow.capacityRiskReasonLabel || riskReasonText(assignRow.capacityRiskReason) }}
            · {{ assignRow.capacityRiskText || '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="承诺送达">
            {{ fmt(assignRow.expectedArrivalTime) }}
            <el-tag size="small" type="info" effect="plain">全程不变</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="门店状态">
            {{ assignRow.merchantStatusText || '—' }}
            <span v-if="assignRow.merchantBusinessHours" class="cell-sub">
              （营业时段 {{ assignRow.merchantBusinessHours }}）
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="可派运力">
            在线 {{ assignRow.onlineRiderCount ?? '—' }} 人 / 可派
            {{ assignRow.freeRiderCount ?? '—' }} 人
          </el-descriptions-item>
        </el-descriptions>

        <el-alert
          v-if="assignRow.merchantAuditStatus && assignRow.merchantAuditStatus !== 'APPROVED'"
          type="error"
          :closable="false"
          show-icon
          title="门店当前不可调度（非营业状态），补派会失败；请先联系商家恢复营业"
          class="dialog-alert"
        />
        <el-alert
          v-if="isAssignTimeout"
          type="warning"
          :closable="false"
          show-icon
          title="该单承诺送达时间已超时：补派骑手不会改变承诺时间，请先与用户协商后再决定是否继续配送"
          class="dialog-alert"
        />
        <el-alert
          v-if="!ridersLoading && riderSelectable === 0"
          type="warning"
          :closable="false"
          show-icon
          title="没有在线且未满载的骑手，无法补派；请先联系商家安排骑手上线，或与用户协商改约"
          class="dialog-alert"
        />
        <el-alert
          v-if="assignError"
          type="error"
          :closable="false"
          show-icon
          :title="assignError"
          class="dialog-alert"
        />

        <el-table
          v-loading="ridersLoading"
          :data="riders"
          border
          size="small"
          highlight-current-row
          empty-text="本店暂未登记骑手"
          @row-click="onRiderRowClick"
        >
          <el-table-column width="46" align="center">
            <template #default="{ row }">
              <el-radio v-model="assignForm.riderId" :value="row.id" :disabled="!row.selectable" />
            </template>
          </el-table-column>
          <el-table-column prop="name" label="骑手" min-width="100" />
          <el-table-column prop="phone" label="电话" width="130" />
          <el-table-column label="负载" width="90" align="center">
            <template #default="{ row }">{{ row.load }}/{{ row.maxLoad }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag
                :type="row.selectable ? 'success' : (row.online ? 'warning' : 'info')"
                size="small"
              >
                {{ row.statusText }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="120">
            <template #default="{ row }">
              <span v-if="row.selectable" class="cell-sub">可补派</span>
              <span v-else class="cell-sub">{{ row.online ? '已满载，无法再派' : '已离线，无法派单' }}</span>
            </template>
          </el-table-column>
        </el-table>
      </template>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="assignSubmitting"
          :disabled="!assignForm.riderId || (!ridersLoading && riderSelectable === 0)"
          @click="submitAssign"
        >
          确认补派
        </el-button>
      </template>
    </el-dialog>

    <!-- 联系商家 -->
    <el-dialog v-model="contactVisible" title="联系商家" width="560px" append-to-body>
      <template v-if="contactRow">
        <el-descriptions :column="1" border size="small" class="dialog-desc">
          <el-descriptions-item label="订单号">{{ contactRow.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="商家">
            {{ contactRow.merchantName || ('#' + contactRow.merchantId) }}
          </el-descriptions-item>
          <el-descriptions-item label="联系人">
            {{ contactRow.merchantContactName || '未登记联系人' }}
          </el-descriptions-item>
          <el-descriptions-item label="联系电话">
            <span>{{ contactRow.merchantContactPhone || '未登记' }}</span>
            <template v-if="contactRow.merchantContactPhone">
              <el-button link type="primary" size="small" @click="dialPhone(contactRow.merchantContactPhone)">
                一键拨号
              </el-button>
              <el-button link type="primary" size="small" @click="copyText(contactRow.merchantContactPhone)">
                复制号码
              </el-button>
            </template>
          </el-descriptions-item>
          <el-descriptions-item label="承诺送达">
            {{ fmt(contactRow.expectedArrivalTime) }}
            <el-tag size="small" type="info" effect="plain">全程不变</el-tag>
          </el-descriptions-item>
        </el-descriptions>

        <el-form label-width="80px" class="dialog-form">
          <el-form-item label="备注">
            <el-input
              v-model="contactNote"
              type="textarea"
              :rows="2"
              maxlength="200"
              show-word-limit
              placeholder="选填，会随站内通知一起发给商家"
            />
          </el-form-item>
        </el-form>

        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="拨号/复制只便于联系门店；点「记录已联系并发通知」才会写入联系动作与时间，并在列表就地显示"
          class="dialog-alert"
        />

        <el-alert
          v-if="contactError"
          type="error"
          :closable="false"
          show-icon
          :title="contactError"
          class="dialog-alert"
        />

        <el-alert v-if="contactResult" type="success" :closable="false" show-icon class="dialog-alert">
          <template #title>已通知</template>
          <div class="cell-sub">
            店铺：{{ contactResult.shopName || '—' }} / 联系人：{{
              contactResult.contactName || '未登记联系人'
            }}
            / 电话：{{ contactResult.contactPhone || '未登记' }} / 时间：{{ contactResult.contactedAt }}
          </div>
        </el-alert>
      </template>
      <template #footer>
        <el-button v-if="!contactResult" @click="contactVisible = false">取消</el-button>
        <el-button v-if="contactResult" type="primary" @click="contactVisible = false">关闭</el-button>
        <el-button v-else type="primary" :loading="contactSubmitting" @click="submitContact">
          记录已联系并发通知
        </el-button>
      </template>
    </el-dialog>

    <!-- 标记已处理 -->
    <el-dialog v-model="handleVisible" title="标记已处理" width="560px" append-to-body>
      <template v-if="handleRow">
        <el-descriptions :column="1" border size="small" class="dialog-desc">
          <el-descriptions-item label="订单号">{{ handleRow.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="商家">
            {{ handleRow.merchantName || ('#' + handleRow.merchantId) }}
          </el-descriptions-item>
          <el-descriptions-item label="风险原因">
            {{ handleRow.capacityRiskText || handleRow.capacityRiskReason || '—' }}
          </el-descriptions-item>
        </el-descriptions>

        <el-form label-width="80px" class="dialog-form">
          <el-form-item label="处理备注">
            <el-input
              v-model="handleRemark"
              type="textarea"
              :rows="3"
              maxlength="200"
              show-word-limit
              placeholder="选填，会随处置记录留痕"
            />
          </el-form-item>
        </el-form>

        <el-alert
          v-if="handleError"
          type="error"
          :closable="false"
          show-icon
          :title="handleError"
          class="dialog-alert"
        />

        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="标记后该单移出风险列表；需要重新判定时可点顶部「重新复核运力」"
        />
      </template>
      <template #footer>
        <el-button @click="handleVisible = false">取消</el-button>
        <el-button type="primary" :loading="handleSubmitting" @click="submitHandle">确认处理</el-button>
      </template>
    </el-dialog>

    <!-- 查看明文（高权限，写审计日志） -->
    <el-dialog v-model="unmaskVisible" title="收货人明文" width="600px" append-to-body>
      <template v-if="unmaskData">
        <el-descriptions :column="1" border size="small" class="dialog-desc">
          <el-descriptions-item label="订单号">{{ unmaskData.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="收货人">{{ unmaskData.receiverName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="联系电话">{{ unmaskData.receiverPhone || '—' }}</el-descriptions-item>
          <el-descriptions-item label="完整地址">{{ unmaskData.receiverAddress || '—' }}</el-descriptions-item>
        </el-descriptions>
        <el-alert type="warning" :closable="false" show-icon>
          <template #title>
            本次查看已记录审计：操作人 {{ unmaskData.operatorName || '—' }} / 时间
            {{ fmt(unmaskData.createdAt) }} / 编号 {{ unmaskData.auditId }}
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
import { scrollToResult } from '@/utils/scrollToResult'
import { adminUnmask } from '@/api/admin'
import { CAPACITY_RISK_REASON, DELIVERY_MODE, ORDER_STATUS } from '@/utils/labels'
import { humanError } from '@/utils/error'
import {
  adminCapacityRisks,
  refreshCapacityRisks,
  capacityRiders,
  assignCapacityRider,
  contactCapacityMerchant,
  handleCapacityRisk
} from '@/api/capacityRisk'

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const merchantId = ref('')
const loading = ref(false)
const refreshing = ref(false)
const resultRef = ref(null)
const errorText = ref('')

const RISK_TAG_TYPE = {
  PLATFORM_UNAVAILABLE: 'danger',
  NO_RIDER: 'warning',
  OVERLOAD: 'danger',
  TIMEOUT: 'warning'
}

function orderStatusText(code) {
  if (!code) return '—'
  return ORDER_STATUS[code] || `未识别（${code}）`
}
function deliveryModeText(code) {
  if (!code) return '—'
  return DELIVERY_MODE[code] || `未识别（${code}）`
}
function riskReasonText(code) {
  if (!code) return '—'
  return CAPACITY_RISK_REASON[code] || `未识别（${code}）`
}
function riskTagType(code) {
  return RISK_TAG_TYPE[code] || 'info'
}

/* 处置状态：本页就地反映补派/联系结果，不依赖重新加载 */
function dispositionText(row) {
  if (row.disposition === 'ASSIGNED') return '已重派'
  if (row.capacityRiskContactedAt) return '已联系商家'
  return '风险中'
}
function dispositionType(row) {
  if (row.disposition === 'ASSIGNED') return 'success'
  if (row.capacityRiskContactedAt) return 'warning'
  return 'danger'
}
function dispositionAt(row) {
  return row.dispositionAt || row.capacityRiskContactedAt || null
}

const lastAction = ref(null)

const emptyText = computed(() => (merchantId.value
  ? '该商家暂无运力风险订单，可清除商家筛选查看全平台'
  : '当前没有运力风险订单：运力充足，或风险单已全部处置'))

const overviewType = computed(() => (total.value > 0 ? 'warning' : 'success'))
const overviewText = computed(() => {
  if (loading.value && !rows.value.length) return '正在复核半小时达运力…'
  if (errorText.value) return '运力风险加载失败，可点「重新复核运力」重试'
  if (!total.value) {
    return '当前没有运力风险订单：系统按骑手在线数、负载与承诺送达时间实时判定，可点「重新复核运力」刷新。'
  }
  const c = { NO_RIDER: 0, OVERLOAD: 0, PLATFORM_UNAVAILABLE: 0, TIMEOUT: 0 }
  rows.value.forEach((r) => {
    if (c[r.capacityRiskReason] != null) c[r.capacityRiskReason] += 1
  })
  return `当前共 ${total.value} 单半小时达运力风险（本页 ${rows.value.length} 单）：无可用骑手 ${c.NO_RIDER}、骑手超载 ${c.OVERLOAD}、平台不可用 ${c.PLATFORM_UNAVAILABLE}、已超时 ${c.TIMEOUT}。` +
    '建议先补派骑手；无骑手可派时联系商家协同，仍无法履约再标记处理并写明原因。'
})

const isAssignTimeout = computed(() => {
  const t = assignRow.value && assignRow.value.expectedArrivalTime
  return t ? new Date(String(t).replace(' ', 'T')).getTime() < Date.now() : false
})

function nowText() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} `
    + `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

function dialPhone(phone) {
  if (!phone) return
  window.location.href = `tel:${phone}`
}

async function copyText(text) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制：' + text)
  } catch (e) {
    ElMessage.warning('当前浏览器不允许自动复制，请手动选择号码')
  }
}

function fmt(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '—'
}

/** 统一错误文案：网络 / 权限 / 服务异常都转成人话，业务错误保留后端中文提示 */
function errMsg(e) {
  return humanError(e, '操作失败，请稍后重试')
}

async function load(shouldScroll = false) {
  loading.value = true
  errorText.value = ''
  try {
    const res = await adminCapacityRisks({
      merchantId: merchantId.value || undefined,
      page: page.value,
      size: size.value
    })
    rows.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    rows.value = []
    total.value = 0
    errorText.value = humanError(e, '运力风险加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
  // 仅用户主动查询/翻页时滚动到结果区
  if (shouldScroll) await scrollToResult(resultRef)
}

function reload(shouldScroll = false) {
  page.value = 1
  load(shouldScroll)
}

function clearMerchant() {
  merchantId.value = ''
  reload(true)
}

async function refresh() {
  refreshing.value = true
  try {
    const res = await refreshCapacityRisks(merchantId.value || undefined)
    ElMessage.success(res.data.message || '复核完成')
    await load()
    // 主动复核后把最新表格展示给用户
    await scrollToResult(resultRef)
  } catch (e) {
    ElMessage.error(humanError(e, '重新复核运力失败，请稍后重试'))
  } finally {
    refreshing.value = false
  }
}

/* ---------- 补派骑手 ---------- */
const assignVisible = ref(false)
const assignRow = ref(null)
const riders = ref([])
const ridersLoading = ref(false)
const riderSelectable = ref(0)
const assignForm = ref({ riderId: null })
const assignSubmitting = ref(false)
const assignError = ref('')

async function openAssign(row) {
  assignRow.value = row
  assignForm.value = { riderId: null }
  riders.value = []
  riderSelectable.value = 0
  assignError.value = ''
  assignVisible.value = true
  ridersLoading.value = true
  try {
    const res = await capacityRiders(row.merchantId)
    riders.value = res.data.records || []
    riderSelectable.value = Number(res.data.selectable) || 0
  } catch (e) {
    assignError.value = errMsg(e)
  } finally {
    ridersLoading.value = false
  }
}

function onRiderRowClick(row) {
  if (!row.selectable) return
  assignForm.value.riderId = row.id
}

async function submitAssign() {
  if (!assignForm.value.riderId) {
    ElMessage.warning('请选择要补派的骑手')
    return
  }
  assignSubmitting.value = true
  assignError.value = ''
  try {
    let res
    try {
      res = await assignCapacityRider(assignRow.value.orderNo, assignForm.value.riderId)
    } catch (e) {
      const msg = errMsg(e)
      // 超时单默认拦截：运营与用户协商确认后，才允许带 force 继续补派（承诺时间仍不改写）
      if (!String(msg || '').includes('已超时')) throw e
      let confirmed = false
      try {
        await ElMessageBox.confirm(
          '该单承诺送达时间已超时。补派骑手不会改变承诺时间，也不会让订单重新变成准时；请先与用户协商，确认后仍要派出骑手继续配送吗？',
          '该单已超时，确认继续补派？',
          { type: 'warning', confirmButtonText: '已与用户协商，继续补派', cancelButtonText: '取消' }
        )
        confirmed = true
      } catch {
        confirmed = false
      }
      if (!confirmed) return
      res = await assignCapacityRider(assignRow.value.orderNo, assignForm.value.riderId, true)
    }
    const d = res.data || {}
    assignVisible.value = false
    // 就地改写该行：风险中 → 已重派，不重新拉列表，便于用户看到动作结果
    const row = rows.value.find((r) => r.orderNo === d.orderNo)
    if (row) {
      row.disposition = 'ASSIGNED'
      row.dispositionAt = d.assignedAt || nowText()
      row.riderId = d.riderId
      row.riderName = d.riderName
      row.riderLoad = d.load
      row.riderMaxLoad = d.maxLoad
      row.freeRiderCount = Math.max(0, Number(row.freeRiderCount || 0) - 1)
    }
    lastAction.value = {
      type: 'success',
      title: `订单 ${d.orderNo} 已重派给 ${d.riderName}`,
      detail: `骑手负载 ${d.load}/${d.maxLoad} 单；承诺送达时间不变，该单已移出风险清单`,
      at: fmt(d.assignedAt)
    }
    ElMessage.success(d.message || '补派成功')
    await scrollToResult(resultRef)
  } catch (e) {
    assignError.value = errMsg(e)
    lastAction.value = null
  } finally {
    assignSubmitting.value = false
  }
}

/* ---------- 联系商家 ---------- */
const contactVisible = ref(false)
const contactRow = ref(null)
const contactNote = ref('')
const contactSubmitting = ref(false)
const contactError = ref('')
const contactResult = ref(null)

function openContact(row) {
  contactRow.value = row
  contactNote.value = ''
  contactError.value = ''
  contactResult.value = null
  contactVisible.value = true
}

async function submitContact() {
  contactSubmitting.value = true
  contactError.value = ''
  try {
    const note = contactNote.value.trim()
    const res = await contactCapacityMerchant(contactRow.value.orderNo, note || undefined)
    const d = res.data || {}
    const row = rows.value.find((r) => r.orderNo === d.orderNo)
    if (row) {
      row.capacityRiskContactedAt = d.contactedAt
      row.capacityRiskContactedAction = d.actionText || '已联系商家'
    }
    lastAction.value = {
      type: 'success',
      title: `已联系商家：${d.shopName || '—'}`,
      detail: `已发送站内通知${d.contactPhone ? `（门店电话 ${d.contactPhone}）` : ''}；承诺送达时间不变`,
      at: fmt(d.contactedAt)
    }
    contactResult.value = {
      shopName: d.shopName,
      contactName: d.contactName,
      contactPhone: d.contactPhone,
      contactedAt: fmt(d.contactedAt)
    }
    ElMessage.success(d.message || '已记录联系动作')
  } catch (e) {
    contactError.value = errMsg(e)
  } finally {
    contactSubmitting.value = false
  }
}

/* ---------- 标记已处理 ---------- */
const handleVisible = ref(false)
const handleRow = ref(null)
const handleRemark = ref('')
const handleSubmitting = ref(false)
const handleError = ref('')

function openHandle(row) {
  handleRow.value = row
  handleRemark.value = ''
  handleError.value = ''
  handleVisible.value = true
}

async function submitHandle() {
  handleSubmitting.value = true
  handleError.value = ''
  try {
    const remark = handleRemark.value.trim()
    const res = await handleCapacityRisk(handleRow.value.orderNo, remark || undefined)
    const d = res.data || {}
    handleVisible.value = false
    const idx = rows.value.findIndex((r) => r.orderNo === d.orderNo)
    if (idx >= 0) {
      rows.value.splice(idx, 1)
      total.value = Math.max(0, total.value - 1)
    }
    lastAction.value = {
      type: 'info',
      title: `订单 ${d.orderNo} 已标记处理`,
      detail: `${d.remark ? '备注：' + d.remark + '；' : ''}已移出风险清单，重新复核会按事实再判定`,
      at: fmt(d.handledAt)
    }
    ElMessage.success(d.message || '已标记处理')
    await scrollToResult(resultRef)
  } catch (e) {
    handleError.value = errMsg(e)
  } finally {
    handleSubmitting.value = false
  }
}

/* ---------- 查看明文（仅 ADMIN，写审计日志） ---------- */
const unmaskVisible = ref(false)
const unmaskData = ref(null)

async function openUnmask(row) {
  let reason = ''
  try {
    const { value } = await ElMessageBox.prompt(
      `查看订单 ${row.orderNo} 的收货人明文信息。请填写查看原因（必填，最多 100 字），本次查看将写入审计日志。`,
      '查看明文',
      {
        confirmButtonText: '确认查看',
        cancelButtonText: '取消',
        inputType: 'textarea',
        inputValue: '排查风控告警',
        inputPlaceholder: '如：排查运力风险需联系收货人',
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
    ElMessage.error('查看明文失败：' + errMsg(e))
  }
}

onMounted(load)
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
}
.notice {
  margin-bottom: 12px;
}
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
.cell-sub {
  font-size: 12px;
  color: var(--text-3, #909399);
}
.action-tip {
  margin-top: 6px;
  line-height: 1.4;
}
.empty-wrap {
  padding: 8px 0;
}
.empty-tip {
  max-width: 540px;
  margin: 0 auto 10px;
  text-align: center;
  line-height: 1.6;
}
.empty-actions {
  display: flex;
  justify-content: center;
  gap: 10px;
}
.dialog-desc {
  margin-bottom: 12px;
}
.dialog-form {
  margin-top: 4px;
}
.dialog-alert {
  margin-bottom: 12px;
}
</style>
