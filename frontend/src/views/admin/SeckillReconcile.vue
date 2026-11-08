<template>
  <div class="admin-seckill">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-radio-group v-model="mode" @change="onModeChange">
            <el-radio-button value="preview">实时预览</el-radio-button>
            <el-radio-button value="history">历史日报</el-radio-button>
          </el-radio-group>
          <template v-if="mode === 'history'">
            <el-radio-group v-model="days" @change="loadRows(true)">
              <el-radio-button :value="7">近 7 天</el-radio-button>
              <el-radio-button :value="14">近 14 天</el-radio-button>
              <el-radio-button :value="30">近 30 天</el-radio-button>
            </el-radio-group>
            <el-select
              v-model="activityId"
              placeholder="按活动下钻"
              clearable
              filterable
              style="width: 230px"
              @change="loadRows(true)"
            >
              <el-option
                v-for="a in activityOptions"
                :key="a.id"
                :label="a.label"
                :value="a.id"
              />
            </el-select>
          </template>
        </div>
        <div class="toolbar-right">
          <span class="hint">
            额度差 = 剩余 −（投放 − 成交）；流水差 = 成交 − 流水出库。两本账独立展示，不做合并总分
          </span>
          <el-button :loading="loading" @click="loadRows(true)">刷新</el-button>
          <el-button type="primary" :loading="runLoading" @click="doRun">立即对账</el-button>
        </div>
      </div>

      <el-alert
        :type="overviewType"
        :closable="false"
        show-icon
        :title="overviewText"
        class="overview-alert"
      />

      <el-alert
        type="info"
        :closable="false"
        show-icon
        class="rule-alert"
        title="两本账分开看：额度账 = 剩余 −（投放 − 成交）；流水账 = 成交 − 流水出库"
      >
        <template #default>
          额度差为正，说明实际剩余比“投放−成交”多（可能少核销）；为负则剩余偏少（可能超卖或重复扣减）。
          流水差为正，说明有成交没扣库存流水；为负说明扣了库存却没有对应成交。
          差异非零时先查 stock_log 还原每一笔出入库，再决定补账、回滚或忽略，不要先改数字。
        </template>
      </el-alert>

      <el-alert
        v-if="lastRun"
        type="success"
        show-icon
        :closable="true"
        class="run-alert"
        :title="runSummary"
        @close="lastRun = null"
      />

      <div class="summary-row">
        <el-tag effect="plain">活动 {{ summary.total }}</el-tag>
        <el-tag type="success" effect="plain">账实一致 {{ summary.ok }}</el-tag>
        <el-tag type="warning" effect="plain">轻微差异 {{ summary.warn }}</el-tag>
        <el-tag type="danger" effect="plain">严重差异 {{ summary.block }}</el-tag>
        <span class="cell-sub">{{ mode === 'preview' ? '实时计算，不写事件' : `近 ${days} 天已落库日报` }}</span>
      </div>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <el-table ref="rowRef" :data="rows" v-loading="loading" border stripe>
        <el-table-column label="日期" width="165">
          <template #default="{ row }">
            <div>{{ row.eventDay || '--' }}</div>
            <div v-if="row.createdAt" class="cell-sub">{{ formatTime(row.createdAt) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="活动" min-width="240">
          <template #default="{ row }">
            <div class="activity-title">{{ activityLabel(row) }}</div>
            <div class="cell-sub">
              活动 #{{ row.activityId ?? '--' }}
              <el-tag
                v-if="mode === 'history' && row.status"
                :type="statusType(row.status)"
                size="small"
                effect="plain"
                class="status-tag"
              >
                {{ statusTextOf(row) }}
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="投放基线（件）" width="120" align="right">
          <template #header>
            <el-tooltip content="活动创建时的发放上限（额度账的起点），单位：件" placement="top">
              <span>投放基线（件）</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">{{ row.initialStock ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="成交条数（单）" width="115" align="right">
          <template #header>
            <el-tooltip content="实际成功下单并扣减库存的条数，单位：单" placement="top">
              <span>成交条数（单）</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">{{ row.soldCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="当前剩余（件）" width="115" align="right">
          <template #header>
            <el-tooltip content="活动库存表当前的剩余数量，单位：件" placement="top">
              <span>当前剩余（件）</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">{{ row.remainingStock ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="流水出库（件）" width="115" align="right">
          <template #header>
            <el-tooltip content="stock_log 里实际记的出库数量，单位：件；用于核对成交是否真的扣了库存" placement="top">
              <span>流水出库（件）</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">
            <span class="cell-sub">{{ row.stockOutQty ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="额度差（件）" width="130" align="right">
          <template #header>
            <el-tooltip content="额度差 = 当前剩余 −（投放基线 − 成交条数）；正数表示剩余偏多，负数表示剩余偏少" placement="top">
              <span>额度差（件）</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">
            <div :class="diffClass(row.quotaDiff)">{{ signed(row.quotaDiff) }}</div>
            <div class="diff-text">{{ quotaTextOf(row) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="流水差（件）" width="130" align="right">
          <template #header>
            <el-tooltip content="流水差 = 成交条数 − 流水出库；正数表示有成交没扣库存，负数表示扣了库存没成交" placement="top">
              <span>流水差（件）</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">
            <div :class="diffClass(row.ledgerDiff)">{{ signed(row.ledgerDiff) }}</div>
            <div class="diff-text">{{ ledgerTextOf(row) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="分级" width="130" align="center">
          <template #header>
            <el-tooltip content="账账一致 / 单项差异需关注 / 多项差异需阻断；由后端按差异合计判定" placement="top">
              <span>分级</span>
            </el-tooltip>
          </template>
          <template #default="{ row }">
            <el-tag :type="gradeType(row.grade)" size="small">{{ gradeTextOf(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="两账差异说明" min-width="300" show-overflow-tooltip>
          <template #default="{ row }">{{ row.detail || detailOf(row) }}</template>
        </el-table-column>
        <el-table-column label="处置建议" min-width="280">
          <template #default="{ row }">
            <span :class="{ 'suggest-danger': row.grade !== 'OK' }">
              {{ row.suggestion || suggestionOf(row) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="row.activityId == null" @click="drill(row)">
              下钻
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-wrap">
            <el-empty
              :description="
                mode === 'preview'
                  ? '当前没有可对账的秒杀活动'
                  : '该时间范围 / 活动下没有历史对账日报'
              "
            />
            <div class="cell-sub empty-tip">
              预览模式读取正在进行的秒杀活动；历史模式读取已落库的日报。可先点「立即对账」生成当日结果，
              或放宽到近 30 天、清空活动筛选后重试。
            </div>
            <div class="empty-actions">
              <el-button :loading="runLoading" type="primary" plain @click="doRun">立即对账</el-button>
              <el-button v-if="mode === 'history' && (days !== 30 || activityId)" @click="expandHistory">
                放宽到近 30 天并清空活动
              </el-button>
              <el-button v-else @click="loadRows(true)">刷新</el-button>
            </div>
          </div>
        </template>
      </el-table>

      <div class="meta-note">
        差异处理建议：额度差偏多优先「回补库存 / 补券」，偏少先「冲正」账面再复核成交流水；
        流水差非 0 时先查库存流水是否有漏记，再决定冲正或忽略。确认为无影响时，在「数据质量事件」中
        以「忽略」登记原因，便于后续审计。本页的「立即对账」会重算并写入当日事件（同日活动幂等）。
      </div>
    </el-card>

    <!-- 下钻：列出当前可核对的两账构成 -->
    <el-dialog v-model="drillVisible" :title="drillTitle" width="680px" append-to-body>
      <div class="drill-head">
        <el-tag v-if="drillRow" :type="gradeType(drillRow.grade)" size="small">
          {{ gradeTextOf(drillRow) }}
        </el-tag>
        <span class="cell-sub">
          {{ drillRow?.eventDay || '当日' }} · 活动 #{{ drillRow?.activityId ?? '--' }}
        </span>
      </div>
      <el-table :data="drillLines" border size="small" class="drill-table">
        <el-table-column prop="item" label="核对项" width="130" />
        <el-table-column label="数值" width="110" align="right">
          <template #default="{ row }">
            <span :class="{ 'diff-bad': row.bad }">{{ row.value }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="note" label="口径 / 构成" min-width="320" />
      </el-table>
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        class="drill-alert"
        title="当前接口只返回活动级汇总，未返回逐单订单号与出库流水号，无法列出每一单的构成；上表是可核对的全部数据。"
      />
      <div class="cell-sub drill-tip">
        补齐逐单明细需后端在日报接口中增加：成交订单列表（订单号、数量、下单时间）与 stock_log
        明细（流水 id、数量、类型、时间）。
      </div>
      <template #footer>
        <el-button @click="viewDrillHistory">查看该活动历史日报</el-button>
        <el-button type="primary" @click="drillVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminSeckillReconcileHistory,
  adminSeckillReconcilePreview,
  adminSeckillReconcileRun
} from '@/api/admin'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { RECONCILE_GRADE, RECONCILE_STATUS } from '@/utils/labels'
import { humanError } from '@/utils/error'

const mode = ref('preview')
const days = ref(7)
const activityId = ref(null)
const activityOptions = ref([])

const rows = ref([])
const loading = ref(false)
const runLoading = ref(false)
const lastRun = ref(null)
const rowRef = ref(null)
const errorText = ref('')

const summary = computed(() => {
  const result = { total: rows.value.length, ok: 0, warn: 0, block: 0 }
  rows.value.forEach((row) => {
    if (row.grade === 'BLOCK') result.block += 1
    else if (row.grade === 'WARN') result.warn += 1
    else result.ok += 1
  })
  return result
})

const runSummary = computed(() => {
  const r = lastRun.value
  if (!r) return ''
  return `对账完成：扫描 ${r.scanned ?? 0} 个活动 · 账实一致 ${r.ok ?? 0} / 轻微差异 ${r.warn ?? 0} / 严重差异 ${r.block ?? 0} · 新增事件 ${r.created ?? 0} 条 · ${formatTime(r.ranAt)}`
})

const overviewType = computed(() => {
  if (summary.value.block > 0) return 'error'
  if (summary.value.warn > 0) return 'warning'
  return 'success'
})
const overviewText = computed(() => {
  if (loading.value && !rows.value.length) return '正在读取秒杀对账数据…'
  if (errorText.value) return '对账数据加载失败，可点右上角「刷新」重试'
  const scope = mode.value === 'preview' ? '实时预览' : `近 ${days.value} 天历史日报`
  if (!rows.value.length) {
    return `${scope}暂无对账记录：点「立即对账」生成当日结果，或切换模式 / 放宽时间范围后查看。`
  }
  const s = summary.value
  return `${scope}共 ${s.total} 个活动：账实一致 ${s.ok}、轻微差异 ${s.warn}、严重差异 ${s.block}。` +
    (s.block > 0
      ? '严重差异会写入数据质量阻断事件，请优先下钻核对。'
      : '当前没有严重差异，可按需下钻查看明细。')
})

function signed(value) {
  if (value == null) return '—'
  return value > 0 ? `+${value}` : `${value}`
}
function diffClass(value) {
  return value != null && value !== 0 ? 'diff-bad' : 'diff-ok'
}
function gradeType(grade) {
  if (grade === 'BLOCK') return 'danger'
  if (grade === 'WARN') return 'warning'
  return 'success'
}
function gradeLabel(code) {
  if (!code) return '—'
  return RECONCILE_GRADE[code] || `未识别（${code}）`
}
function gradeTextOf(row) {
  return row.gradeText || gradeLabel(row.grade)
}
function statusLabel(code) {
  if (!code) return '—'
  return RECONCILE_STATUS[code] || `未识别（${code}）`
}
const SECKILL_STATUS_TEXT = {
  ONGOING: '进行中',
  UPCOMING: '未开始',
  ENDED: '已结束',
  SOLD_OUT: '已售罄'
}
function statusTextOf(row) {
  return row.statusText || SECKILL_STATUS_TEXT[row.status] || statusLabel(row.status)
}
function statusType(code) {
  if (code === 'OPEN' || code === 'ONGOING') return 'warning'
  if (code === 'RESOLVED' || code === 'HANDLED') return 'success'
  return 'info'
}

/** 差异文案兜底：老数据没有 quotaDiffText 时按数值翻译，避免只给一个裸数字 */
function quotaTextOf(row) {
  if (row.quotaDiffText) return row.quotaDiffText
  const v = Number(row.quotaDiff || 0)
  return v === 0 ? '一致' : (v > 0 ? `多 ${v} 件` : `少 ${-v} 件`)
}
function ledgerTextOf(row) {
  if (row.ledgerDiffText) return row.ledgerDiffText
  const v = Number(row.ledgerDiff || 0)
  return v === 0 ? '一致' : (v > 0 ? `多 ${v} 件` : `少 ${-v} 件`)
}
function detailOf(row) {
  return `额度账：${row.quotaExplain || quotaTextOf(row)}；流水账：${row.ledgerExplain || ledgerTextOf(row)}`
}
function suggestionOf(row) {
  const q = Number(row.quotaDiff || 0)
  const l = Number(row.ledgerDiff || 0)
  if (q === 0 && l === 0) return '两账一致，无需处理；保持日常抽盘即可'
  const parts = []
  if (row.grade === 'BLOCK') parts.push('先暂停该活动并冻结剩余库存，避免差异扩大')
  if (q !== 0) parts.push('先查 stock_log 核对该活动的投放/成交/剩余流水，确认少记环节，再决定是否回滚额度')
  if (l !== 0) parts.push('核对成交单量与 stock_log 出库件数：出库偏少先补账，出库偏多先回滚多扣')
  parts.push('处理后在下一轮日报复核，差异归零再恢复售卖')
  return parts.join('；')
}

/** 历史行不带 title，从固定格式 detail 中还原活动名 */
function activityLabel(row) {
  if (row.title) return row.title
  const matched = /活动「([^」]*)」/.exec(row.detail || '')
  if (matched && matched[1]) return matched[1]
  return row.activityId == null ? '未知活动' : `活动 #${row.activityId}`
}

function syncActivityOptions(list) {
  const map = new Map(activityOptions.value.map((item) => [item.id, item]))
  list.forEach((row) => {
    if (row.activityId != null) {
      map.set(row.activityId, { id: row.activityId, label: activityLabel(row) })
    }
  })
  activityOptions.value = Array.from(map.values())
}

async function loadRows(shouldScroll = false) {
  loading.value = true
  errorText.value = ''
  try {
    if (mode.value === 'preview') {
      const res = await adminSeckillReconcilePreview()
      rows.value = res.data || []
      syncActivityOptions(rows.value)
    } else {
      const res = await adminSeckillReconcileHistory({
        days: days.value,
        activityId: activityId.value || undefined
      })
      rows.value = res.data || []
      syncActivityOptions(rows.value)
    }
  } catch (e) {
    errorText.value = humanError(e, '秒杀对账数据加载失败，请稍后重试')
    rows.value = []
  } finally {
    loading.value = false
  }
  // 仅用户主动刷新/筛选时滚动到结果表
  if (shouldScroll) await scrollToResult(rowRef)
}

function onModeChange() {
  activityId.value = null
  loadRows(true)
}

/* 下钻：展开该活动的两账构成（活动级汇总），不再只是切换筛选 */
const drillVisible = ref(false)
const drillRow = ref(null)
const drillTitle = computed(() =>
  drillRow.value ? `${activityLabel(drillRow.value)} · 对账构成` : '对账构成'
)
const drillLines = computed(() => {
  const row = drillRow.value
  if (!row) return []
  const initial = Number(row.initialStock || 0)
  const sold = Number(row.soldCount || 0)
  const remaining = Number(row.remainingStock || 0)
  const stockOut = Number(row.stockOutQty || 0)
  const expected = initial - sold
  const quotaDiff = row.quotaDiff == null ? remaining - expected : Number(row.quotaDiff)
  const ledgerDiff = row.ledgerDiff == null ? sold - stockOut : Number(row.ledgerDiff)
  return [
    { item: '投放基线', value: `${initial} 件`, note: '活动创建时的发放上限（额度账起点）' },
    { item: '成交条数', value: `${sold} 单`, note: '成功下单并扣减库存的订单条数' },
    { item: '应有剩余', value: `${expected} 件`, note: `投放基线 − 成交条数 = ${initial} − ${sold}` },
    { item: '实际剩余', value: `${remaining} 件`, note: '活动库存表当前剩余数量' },
    {
      item: '额度差',
      value: `${signed(quotaDiff)} 件`,
      note: row.quotaExplain || quotaTextOf(row),
      bad: quotaDiff !== 0
    },
    { item: '流水出库', value: `${stockOut} 件`, note: 'stock_log 中该活动实际出库数量' },
    {
      item: '流水差',
      value: `${signed(ledgerDiff)} 件`,
      note: row.ledgerExplain || ledgerTextOf(row),
      bad: ledgerDiff !== 0
    }
  ]
})

function drill(row) {
  if (row.activityId == null) return
  drillRow.value = row
  drillVisible.value = true
}

function viewDrillHistory() {
  const row = drillRow.value
  drillVisible.value = false
  if (!row) return
  activityId.value = row.activityId
  syncActivityOptions([row])
  if (mode.value !== 'history') mode.value = 'history'
  loadRows(true)
}

async function doRun() {
  try {
    await ElMessageBox.confirm(
      '将按当前活动重算额度账与流水账，并把差异写入数据质量事件（同日同活动幂等，不重复写入）。确认执行？',
      '立即对账',
      { type: 'warning', confirmButtonText: '执行对账', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  runLoading.value = true
  try {
    const res = await adminSeckillReconcileRun()
    lastRun.value = res.data || null
    ElMessage.success(
      `对账完成：扫描 ${lastRun.value?.scanned ?? 0} 个活动，新增事件 ${lastRun.value?.created ?? 0} 条`
    )
    await loadRows()
    // 对账完成后把最新结果表带入视口
    await scrollToResult(rowRef)
  } catch (e) {
    errorText.value = humanError(e, '对账失败，请稍后重试')
  } finally {
    runLoading.value = false
  }
}

function expandHistory() {
  days.value = 30
  activityId.value = null
  loadRows(true)
}

onMounted(loadRows)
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
  max-width: 420px;
  line-height: 1.5;
}
.run-alert {
  margin-bottom: 12px;
}
.overview-alert {
  margin-bottom: 12px;
}
.rule-alert {
  margin-bottom: 12px;
}
.meta-note {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--el-border-color-lighter);
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.empty-wrap {
  padding: 8px 0;
}
.empty-tip {
  max-width: 520px;
  margin: 0 auto 10px;
  text-align: center;
  line-height: 1.6;
}
.empty-actions {
  display: flex;
  justify-content: center;
  gap: 10px;
}
.result-alert {
  margin-bottom: 12px;
}
.summary-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.cell-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.activity-title {
  font-weight: 600;
  color: var(--text-1);
}
.status-tag {
  margin-left: 6px;
}
.diff-bad {
  color: var(--brand-price);
  font-weight: 700;
}
.diff-ok {
  color: var(--text-3);
}
.diff-text {
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.4;
  color: var(--text-3);
  white-space: normal;
}
.suggest-danger {
  color: var(--brand-price);
  font-weight: 600;
}
.drill-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.drill-table {
  margin-bottom: 12px;
}
.drill-alert {
  margin-bottom: 8px;
}
.drill-tip {
  line-height: 1.6;
}
</style>
