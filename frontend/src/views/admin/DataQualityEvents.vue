<template>
  <div class="admin-data-quality">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <span class="section-title">事件总览</span>
          <el-tag v-if="stats.open > 0" type="warning" effect="plain" size="small">
            待处理 {{ stats.open }} 条
          </el-tag>
          <span class="hint">全库实时统计，刷新页面或处理事件后自动重算</span>
        </div>
        <div class="toolbar-right">
          <span v-if="lastUpdated" class="hint">更新于 {{ lastUpdated }}</span>
          <el-button :loading="scanLoading" @click="doScan">立即校验</el-button>
          <el-button :loading="statsLoading" @click="refreshAll">刷新</el-button>
        </div>
      </div>

      <el-alert
        :type="overviewType"
        :closable="false"
        show-icon
        :title="overviewText"
        class="result-alert"
      />

      <el-alert
        v-if="statsError"
        type="error"
        :closable="false"
        show-icon
        :title="statsError"
        class="result-alert"
      />

      <div class="kpi-grid" v-loading="statsLoading">
        <el-card
          shadow="hover"
          class="stat-card block"
          :class="{ active: severity === 'BLOCK' && status === 'OPEN' }"
          @click="quickFilter('BLOCK', 'OPEN')"
        >
          <div class="stat-body">
            <div class="stat-label">阻断 · 待处理</div>
            <div class="stat-value">{{ stats.blockOpen || 0 }}</div>
            <div class="stat-sub">未处理且级别为「阻断」，需立即修复；点击查看</div>
          </div>
        </el-card>
        <el-card
          shadow="hover"
          class="stat-card warn"
          :class="{ active: severity === 'WARN' && status === 'OPEN' }"
          @click="quickFilter('WARN', 'OPEN')"
        >
          <div class="stat-body">
            <div class="stat-label">警告 · 待处理</div>
            <div class="stat-value">{{ stats.warnOpen || 0 }}</div>
            <div class="stat-sub">未处理且级别为「警告」，建议当天跟进；点击查看</div>
          </div>
        </el-card>
        <el-card
          shadow="hover"
          class="stat-card info"
          :class="{ active: severity === 'INFO' && status === 'OPEN' }"
          @click="quickFilter('INFO', 'OPEN')"
        >
          <div class="stat-body">
            <div class="stat-label">提示 · 待处理</div>
            <div class="stat-value">{{ infoOpen }}</div>
            <div class="stat-sub">未处理且级别为「提示」，知悉即可；点击查看</div>
          </div>
        </el-card>
        <el-card
          shadow="hover"
          class="stat-card done"
          :class="{ active: status === 'HANDLED' }"
          @click="quickFilter('', 'HANDLED')"
        >
          <div class="stat-body">
            <div class="stat-label">已处理 / 已忽略</div>
            <div class="stat-value">{{ resolvedCount }}</div>
            <div class="stat-sub">事件总量 − 待处理量（含历史已解决）；点击查看</div>
          </div>
        </el-card>
        <el-card
          shadow="hover"
          class="stat-card total"
          :class="{ active: status === '' }"
          @click="quickFilter('', '')"
        >
          <div class="stat-body">
            <div class="stat-label">事件总量</div>
            <div class="stat-value">{{ stats.total || 0 }}</div>
            <div class="stat-sub">全库累计，含所有状态；点击查看全部</div>
          </div>
        </el-card>
      </div>

      <div class="domain-row">
        <span class="domain-label">场景分布（待处理 / 总量，点击筛选）</span>
        <el-tag
          v-for="d in stats.domains || []"
          :key="d.domain"
          effect="plain"
          class="domain-tag"
          :class="{ active: domain === d.domain }"
          @click="quickDomain(d.domain)"
        >
          {{ domainLabel(d.domain) }} {{ d.open }}/{{ d.total }}
        </el-tag>
        <span v-if="!(stats.domains || []).length" class="cell-sub">暂无数据</span>
      </div>

      <div class="meta-note">
        计数口径：待处理 = 状态为「待处理」的事件条数；阻断 / 警告 / 提示按级别再拆分；
        总量含已处理、已忽略与历史已解决。统计来自数据质量事件中心的实时查询（无缓存），
        每次进入页面、刷新或处理事件后都会重算。
      </div>
    </el-card>

    <el-card shadow="never" class="block-card">
      <template #header>
        <div class="block-header">
          <div class="block-title">
            <el-tag type="danger" size="small">阻断</el-tag>
            <span>待处理阻断项</span>
            <span class="cell-sub">固定置顶，不受下方筛选影响，不与提示级事件混排</span>
          </div>
          <el-button link :loading="blockLoading" @click="loadBlockOpen">刷新</el-button>
        </div>
      </template>

      <div v-loading="blockLoading">
        <el-table v-if="blockOpenRows.length" :data="blockOpenRows" border>
          <el-table-column label="时间" width="165">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="场景" width="100">
            <template #default="{ row }">{{ domainLabel(row.domain) }}</template>
          </el-table-column>
          <el-table-column label="规则" width="200">
            <template #default="{ row }">
              <el-tooltip :content="'规则码：' + (row.ruleCode || '—')" placement="top">
                <span class="rule-name">{{ ruleLabel(row.ruleCode) }}</span>
              </el-tooltip>
            </template>
          </el-table-column>
          <el-table-column label="定位 / 业务键" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="biz-cell">
                <span class="mono">{{ row.bizKey || '—' }}</span>
                <div v-if="bizTarget(row.bizKey)?.type === 'product'" class="biz-links">
                  <button type="button" class="link-btn" @click="openProduct(bizTarget(row.bizKey).id)">
                    查看商品
                  </button>
                  <button type="button" class="link-btn" @click="openPriceLogs(bizTarget(row.bizKey).id)">
                    改价历史
                  </button>
                </div>
                <button v-else type="button" class="link-btn" @click="copyBizKey(row.bizKey)">
                  复制定位键
                </button>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="detail" label="详情" min-width="300" show-overflow-tooltip />
          <el-table-column label="操作" width="200" align="center" fixed="right">
            <template #default="{ row }">
              <el-button size="small" type="primary" @click="doHandle(row, 'HANDLE')">标记已处理</el-button>
              <el-button size="small" @click="doHandle(row, 'IGNORE')">忽略</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-alert
          v-else-if="!blockLoading"
          type="success"
          show-icon
          :closable="false"
          title="当前没有「阻断 + 待处理」项"
          description="出现阻断级未处理事件时会在此卡片独立展示并置顶；最近一次校验可点右上角「立即校验」触发。"
        />
      </div>
    </el-card>

    <el-card shadow="never" class="list-card">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-select
            v-model="domain"
            placeholder="全部场景"
            clearable
            style="width: 120px"
            @change="loadEvents(1, true)"
          >
            <el-option v-for="d in DOMAINS" :key="d.value" :label="d.label" :value="d.value" />
          </el-select>
          <el-select
            v-model="severity"
            placeholder="全部级别"
            clearable
            style="width: 120px"
            @change="loadEvents(1, true)"
          >
            <el-option v-for="s in SEVERITY_OPTIONS" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
          <el-select
            v-model="status"
            style="width: 140px"
            @change="loadEvents(1, true)"
          >
            <el-option v-for="s in STATUS_OPTIONS" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
        </div>
        <div class="toolbar-right">
          <el-input
            v-model="ruleCode"
            placeholder="规则码精确筛选"
            clearable
            style="width: 190px"
            @keyup.enter="loadEvents(1, true)"
            @clear="loadEvents(1, true)"
          />
          <el-input
            v-model="keyword"
            placeholder="业务键 / 详情关键词"
            clearable
            style="width: 190px"
            @keyup.enter="loadEvents(1, true)"
            @clear="loadEvents(1, true)"
          />
          <el-button :loading="eventsLoading" @click="loadEvents(1, true)">查询</el-button>
          <el-button text @click="resetFilters">重置</el-button>
        </div>
      </div>

      <el-alert
        v-if="lastAction"
        :type="lastAction.type"
        :closable="true"
        show-icon
        :title="lastAction.text"
        class="result-alert"
        @close="lastAction = null"
      >
        <template #default>
          <el-button
            v-if="lastAction.jumpStatus"
            link
            type="primary"
            @click="jumpStatus(lastAction.jumpStatus)"
          >
            查看{{ statusLabel(lastAction.jumpStatus) }}事件
          </el-button>
        </template>
      </el-alert>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <el-table ref="eventsRef" :data="events" v-loading="eventsLoading" border stripe>
        <el-table-column label="时间" min-width="155">
          <template #default="{ row }">
            <div>{{ formatTime(row.createdAt) }}</div>
            <div class="cell-sub">事件日 {{ row.eventDay || '--' }}</div>
          </template>
        </el-table-column>
        <el-table-column label="场景" width="95">
          <template #default="{ row }">{{ domainLabel(row.domain) }}</template>
        </el-table-column>
        <el-table-column label="规则" min-width="170">
          <template #default="{ row }">
            <el-tooltip :content="'规则码：' + (row.ruleCode || '—')" placement="top">
              <span class="rule-name">{{ ruleLabel(row.ruleCode) }}</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="定位 / 业务键" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="biz-cell">
              <span class="mono">{{ row.bizKey || '—' }}</span>
              <div v-if="bizTarget(row.bizKey)?.type === 'product'" class="biz-links">
                <button type="button" class="link-btn" @click="openProduct(bizTarget(row.bizKey).id)">
                  查看商品
                </button>
                <button type="button" class="link-btn" @click="openPriceLogs(bizTarget(row.bizKey).id)">
                  改价历史
                </button>
              </div>
              <button v-else type="button" class="link-btn" @click="copyBizKey(row.bizKey)">
                复制定位键
              </button>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="级别" width="90" align="center">
          <template #default="{ row }">
            <el-tooltip :content="'级别码：' + (row.severity || '—') + ' · ' + severityMeaning(row.severity)" placement="top">
              <el-tag :type="severityType(row.severity)" size="small">
                {{ severityLabel(row.severity) }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tooltip :content="'状态码：' + (row.status || '—')" placement="top">
              <el-tag :type="statusType(row.status)" size="small" effect="plain">
                {{ statusLabel(row.status) }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="详情" min-width="300" show-overflow-tooltip />
        <el-table-column label="处理信息" width="150">
          <template #default="{ row }">
            <div>{{ row.handledByName || '—' }}</div>
            <div v-if="row.handledAt" class="cell-sub">{{ formatTime(row.handledAt) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" align="center" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 'OPEN'">
              <el-button size="small" type="primary" @click="doHandle(row, 'HANDLE')">标记已处理</el-button>
              <el-button size="small" @click="doHandle(row, 'IGNORE')">忽略</el-button>
            </template>
            <span v-else class="cell-sub">已闭环</span>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-wrap">
            <el-empty :description="emptyDescription" />
            <div class="empty-actions">
              <el-button v-if="hasFilter" @click="resetFilters">清除筛选</el-button>
              <el-button type="primary" plain :loading="scanLoading" @click="doScan">
                立即校验数据
              </el-button>
            </div>
            <div class="cell-sub empty-tip">
              校验会读取门店主数据、商品价格与秒杀库存三类来源，命中问题写回事件中心（同规则 + 同业务键 + 当天只记一条）。
            </div>
          </div>
        </template>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        class="pager"
        @current-change="loadEvents"
      />

      <div class="meta-note list-note">
        操作说明：「标记已处理」表示问题已修复；「忽略」表示误报或可接受，记录保留但不再计入待处理。
        处理会写入当前管理员与处理时间，且不可撤销。
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminDataQualityEvents,
  adminDataQualityHandle,
  adminDataQualityScan,
  adminDataQualityStats
} from '@/api/admin'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { DATA_QUALITY_DOMAIN, DATA_QUALITY_SEVERITY, DATA_QUALITY_STATUS } from '@/utils/labels'
import { humanError } from '@/utils/error'

const router = useRouter()

// 竞品域不在管理端可见面暴露（采集代码与 comp_* 表保留，仅不做导航/列表展示）
const DOMAINS = ['STORE', 'PRODUCT', 'ORDER', 'PRICE', 'STOCK', 'DELIVERY'].map(
  (value) => ({ value, label: DATA_QUALITY_DOMAIN[value] })
)
const SEVERITY_OPTIONS = ['BLOCK', 'WARN', 'INFO'].map((value) => ({
  value,
  label: DATA_QUALITY_SEVERITY[value]
}))
const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 'OPEN', label: DATA_QUALITY_STATUS.OPEN },
  { value: 'HANDLED', label: DATA_QUALITY_STATUS.HANDLED },
  { value: 'IGNORED', label: DATA_QUALITY_STATUS.IGNORED },
  { value: 'RESOLVED', label: DATA_QUALITY_STATUS.RESOLVED }
]
const SEVERITY_META = {
  BLOCK: { label: DATA_QUALITY_SEVERITY.BLOCK, type: 'danger', meaning: '数据不可信，需立即修复' },
  WARN: { label: DATA_QUALITY_SEVERITY.WARN, type: 'warning', meaning: '建议当天跟进' },
  INFO: { label: DATA_QUALITY_SEVERITY.INFO, type: 'info', meaning: '知悉即可' }
}
// 规则码 → 人话名称：非技术管理员只看这一列也能知道问题是什么
const RULE_LABELS = {
  SECKILL_STOCK_DIFF: '秒杀库存与可用库存不一致',
  STOCK_BATCH_DIFF: '批次库存与商品库存不一致',
  PRICE_BELOW_COST: '售价低于成本价',
  COORD_SWAPPED: '门店经纬度疑似互换',
  HOURS_EMPTY: '营业时间为空',
  RADIUS_MISSING: '配送半径缺失'
}

function domainLabel(code) {
  if (!code) return '—'
  return DATA_QUALITY_DOMAIN[code] || `其他场景（${code}）`
}
function severityLabel(code) {
  return SEVERITY_META[code]?.label || `未识别（${code || '—'}）`
}
function severityType(code) {
  return SEVERITY_META[code]?.type || 'info'
}
function severityMeaning(code) {
  return SEVERITY_META[code]?.meaning || '未识别的级别'
}
function statusLabel(code) {
  if (!code) return '—'
  return DATA_QUALITY_STATUS[code] || `未识别（${code}）`
}
function statusType(code) {
  if (code === 'OPEN') return 'warning'
  if (code === 'HANDLED' || code === 'RESOLVED') return 'success'
  return 'info'
}
function ruleLabel(code) {
  return RULE_LABELS[code] || '其他规则'
}

/* ---------- 统计 ---------- */
const statsLoading = ref(false)
const statsError = ref('')
const eventsRef = ref(null)
const errorText = ref('')
const lastUpdated = ref('')
const stats = reactive({
  total: 0,
  open: 0,
  blockOpen: 0,
  warnOpen: 0,
  domains: []
})

const infoOpen = computed(() =>
  Math.max((stats.open || 0) - (stats.blockOpen || 0) - (stats.warnOpen || 0), 0)
)
const resolvedCount = computed(() => Math.max((stats.total || 0) - (stats.open || 0), 0))
const overviewType = computed(() => {
  if (stats.blockOpen > 0) return 'error'
  if (stats.open > 0) return 'warning'
  return 'success'
})
const overviewText = computed(() => {
  if (statsLoading.value && !stats.total) return '正在统计数据质量事件…'
  if (statsError.value) return '统计加载失败，可点右上角「刷新」重试'
  if (!stats.total) {
    return '数据质量事件中心暂无记录：点「立即校验」扫描门店、价格、库存三类数据后，问题会写入这里。'
  }
  const info = Math.max((stats.open || 0) - (stats.blockOpen || 0) - (stats.warnOpen || 0), 0)
  return `当前共 ${stats.total} 条数据质量事件：待处理 ${stats.open || 0} 条（阻断 ${stats.blockOpen || 0} / 警告 ${stats.warnOpen || 0} / 提示 ${info}）。` +
    (stats.blockOpen > 0 ? '阻断项会导致前台数据不可信，建议先处理。' : '暂无阻断项，可按天跟进警告与提示。')
})

async function loadStats() {
  statsLoading.value = true
  statsError.value = ''
  try {
    const res = await adminDataQualityStats()
    const d = res.data || {}
    stats.total = d.total || 0
    stats.open = d.open || 0
    stats.blockOpen = d.blockOpen || 0
    stats.warnOpen = d.warnOpen || 0
    stats.domains = d.domains || []
    lastUpdated.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch (e) {
    statsError.value = humanError(e, '数据质量统计加载失败，请稍后重试')
    stats.total = 0
    stats.open = 0
    stats.blockOpen = 0
    stats.warnOpen = 0
    stats.domains = []
  } finally {
    statsLoading.value = false
  }
  await loadBlockOpen()
}

/* ---------- 待处理阻断项（固定置顶） ---------- */
const blockOpenRows = ref([])
const blockLoading = ref(false)

async function loadBlockOpen() {
  if (!stats.blockOpen) {
    blockOpenRows.value = []
    return
  }
  blockLoading.value = true
  try {
    const res = await adminDataQualityEvents({
      severity: 'BLOCK',
      status: 'OPEN',
      page: 1,
      size: 20
    })
    blockOpenRows.value = res.data.records || []
  } catch (e) {
    statsError.value = humanError(e, '阻断项加载失败，请稍后重试')
    blockOpenRows.value = []
  } finally {
    blockLoading.value = false
  }
}

/* ---------- 事件列表 ---------- */
const events = ref([])
const eventsLoading = ref(false)
const domain = ref('')
const severity = ref('')
const status = ref('OPEN')
const ruleCode = ref('')
const keyword = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)
const lastAction = ref(null)
const scanLoading = ref(false)

const hasFilter = computed(
  () =>
    !!domain.value ||
    !!severity.value ||
    status.value !== 'OPEN' ||
    !!ruleCode.value ||
    !!keyword.value
)
const emptyDescription = computed(() => {
  if (stats.total === 0) {
    return '事件中心还没有数据：可能存在尚未采集的问题，或今天还没有跑过校验'
  }
  if (hasFilter.value) {
    return '当前筛选条件下没有事件：可放宽级别 / 状态，或直接清除筛选'
  }
  return '当前没有待处理事件：已处理与已忽略的记录可在「全部状态」中查看'
})

async function loadEvents(targetPage, shouldScroll = false) {
  if (targetPage) page.value = targetPage
  eventsLoading.value = true
  errorText.value = ''
  try {
    const res = await adminDataQualityEvents({
      domain: domain.value || undefined,
      severity: severity.value || undefined,
      status: status.value || undefined,
      ruleCode: ruleCode.value || undefined,
      keyword: keyword.value || undefined,
      page: page.value,
      size: size.value
    })
    events.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    errorText.value = humanError(e, '数据质量事件加载失败，请稍后重试')
    events.value = []
    total.value = 0
  } finally {
    eventsLoading.value = false
  }
  if (shouldScroll) await scrollToResult(eventsRef)
}

function resetFilters() {
  domain.value = ''
  severity.value = ''
  status.value = 'OPEN'
  ruleCode.value = ''
  keyword.value = ''
  loadEvents(1, true)
}

function quickFilter(targetSeverity, targetStatus) {
  severity.value = targetSeverity
  status.value = targetStatus
  loadEvents(1, true)
}

function quickDomain(targetDomain) {
  domain.value = domain.value === targetDomain ? '' : targetDomain
  loadEvents(1, true)
}

function jumpStatus(targetStatus) {
  severity.value = ''
  status.value = targetStatus
  loadEvents(1, true)
}

/* ---------- 处理事件（真实写库） ---------- */
async function doHandle(row, action) {
  const actionLabel = action === 'HANDLE' ? '标记已处理' : '忽略（误报）'
  const resultLabel = action === 'HANDLE' ? '已处理' : '已忽略'
  let remark = ''
  try {
    const { value } = await ElMessageBox.prompt(
      `事件 #${row.id}（${ruleLabel(row.ruleCode)}）将标记为「${resultLabel}」。请填写处置说明` +
        (action === 'HANDLE' ? '（必填，说明怎么修的）' : '（选填，说明为何判定为误报）') +
        '，会写入当前管理员与处理时间，且不可撤销。',
      actionLabel,
      {
        type: 'warning',
        confirmButtonText: actionLabel,
        cancelButtonText: '取消',
        inputType: 'textarea',
        inputPlaceholder:
          action === 'HANDLE'
            ? '如：已把售价从 1.99 调回 3.99，成本 2.6 元'
            : '如：门店当日在装修，营业时间临时为空，属正常',
        inputValidator: (v) => {
          const s = String(v || '').trim()
          if (action === 'HANDLE' && s.length < 2) return '请填写至少 2 个字的处置说明'
          if (s.length > 200) return '处置说明最多 200 字'
          return true
        }
      }
    )
    remark = String(value || '').trim()
  } catch (e) {
    return
  }
  try {
    await adminDataQualityHandle(row.id, action, remark)
    ElMessage.success(`事件 #${row.id} ${resultLabel}`)
    lastAction.value = {
      type: 'success',
      text: `事件 #${row.id} 已${resultLabel}，待处理数已更新`,
      jumpStatus: action === 'HANDLE' ? 'HANDLED' : 'IGNORED'
    }
    await loadStats()
    await loadEvents()
    await scrollToResult(eventsRef)
  } catch (e) {
    ElMessage.error(humanError(e, '处理失败，请稍后重试'))
  }
}

/* ---------- 立即校验（真实触发扫描） ---------- */
async function doScan() {
  try {
    await ElMessageBox.confirm(
      '将重新扫描门店主数据、商品价格、秒杀库存三类来源；命中问题会写入事件中心' +
        '（同规则 + 同业务键 + 当天只记一条，不会重复堆积）。确认执行？',
      '立即校验',
      { type: 'info', confirmButtonText: '开始校验', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  scanLoading.value = true
  try {
    const res = await adminDataQualityScan()
    const d = res.data || {}
    const created = d.created || 0
    if (d.derived) {
      // Node Mock：事件由实时数据推导，扫描只做重新核算，不重复写入
      lastAction.value = {
        type: (d.open || 0) > 0 ? 'warning' : 'success',
        text:
          d.message ||
          `校验完成：当前实时推导出门店 ${d.store || 0} 条、价格 ${d.price || 0} 条、库存 ${d.seckill || 0} 条待处理问题。`,
        jumpStatus: (d.open || 0) > 0 ? 'OPEN' : ''
      }
    } else {
      lastAction.value = {
        type: created > 0 ? 'warning' : 'success',
        text:
          `校验完成：门店 ${d.store || 0} 条、价格 ${d.price || 0} 条、秒杀库存 ${d.seckill || 0} 条，` +
          `合计新增 ${created} 条。` +
          (created > 0 ? '新增问题已进入待处理列表。' : '本次未发现新的问题。'),
        jumpStatus: created > 0 ? 'OPEN' : ''
      }
    }
    await loadStats()
    await loadEvents(1)
    await scrollToResult(eventsRef)
  } catch (e) {
    ElMessage.error(humanError(e, '校验执行失败，请稍后重试'))
  } finally {
    scanLoading.value = false
  }
}

async function refreshAll() {
  await loadStats()
  await loadEvents(1)
  await scrollToResult(eventsRef)
}

/* ---------- 业务键定位 ---------- */
async function copyBizKey(bizKey) {
  try {
    await navigator.clipboard.writeText(bizKey)
    ElMessage.success('已复制：' + bizKey)
  } catch (e) {
    ElMessage.warning('浏览器不允许自动复制，请手动选择：' + bizKey)
  }
}

function openRoute(location) {
  const href = router.resolve(location).href
  window.open(href, '_blank')
}

// 业务键形如 product:12 / merchant:3 / seckill:5 / seckill-reconcile:5
function bizTarget(bizKey) {
  const m = /^(product|merchant|seckill|seckill-reconcile):(.+)$/.exec(bizKey || '')
  if (!m) return null
  return { type: m[1], id: m[2] }
}

// 只有商品有可直达的管理端页面（改价历史）与商城详情；其余类型不做假跳转
function openProduct(id) {
  openRoute(`/product/${id}`)
}
function openPriceLogs(id) {
  openRoute(`/admin/price-logs?productId=${id}`)
}

onMounted(() => {
  loadStats()
  loadEvents(1)
})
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
.section-title {
  font-weight: 700;
  color: var(--text-1);
}
.hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  max-width: 460px;
  line-height: 1.5;
}
.result-alert {
  margin-bottom: 10px;
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
}
.stat-card {
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s;
}
.stat-card :deep(.el-card__body) {
  padding: 16px 18px;
}
.stat-card.active {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 1px var(--el-color-primary) inset;
}
.stat-label {
  color: var(--text-4);
  font-size: var(--fs-xs);
  margin-bottom: 4px;
}
.stat-value {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.2;
}
.stat-sub {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.4;
}
.stat-card.block {
  border-color: var(--el-color-danger-light-7);
}
.stat-card.block .stat-value {
  color: var(--el-color-danger);
}
.stat-card.warn {
  border-color: var(--el-color-warning-light-7);
}
.stat-card.warn .stat-value {
  color: var(--el-color-warning);
}
.stat-card.info .stat-value {
  color: var(--text-2);
}
.stat-card.done {
  border-color: var(--el-color-success-light-7);
}
.stat-card.done .stat-value {
  color: var(--el-color-success);
}
.domain-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 14px;
}
.domain-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.domain-tag {
  cursor: pointer;
}
.domain-tag.active {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
}
.meta-note {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--el-border-color-lighter);
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.list-note {
  margin-top: 10px;
}
.block-card {
  margin-top: 16px;
  border-color: var(--el-color-danger-light-7);
}
.block-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.block-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 700;
  color: var(--text-1);
}
.list-card {
  margin-top: 16px;
}
.cell-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.mono {
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-xs);
  color: var(--text-2);
  word-break: break-all;
}
.rule-name {
  font-weight: 600;
  color: var(--text-1);
  cursor: help;
}
.biz-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.biz-links {
  display: flex;
  gap: 10px;
}
.link-btn {
  padding: 0;
  border: none;
  background: none;
  color: var(--el-color-primary);
  font-size: var(--fs-xs);
  cursor: pointer;
}
.link-btn:hover {
  text-decoration: underline;
}
.empty-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 8px 0;
}
.empty-actions {
  display: flex;
  gap: 10px;
}
.empty-tip {
  max-width: 520px;
  text-align: center;
  line-height: 1.6;
}
.pager {
  margin-top: 14px;
  justify-content: flex-end;
}
@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 720px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
