<template>
  <div class="admin-risk-events">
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
      title="风控主体默认脱敏展示；查看明文属高权限动作，将写入审计日志"
      class="privacy-alert"
    />

    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <span class="section-title">风控总览</span>
          <el-radio-group v-model="statsDays" @change="onDaysChange">
            <el-radio-button :value="1">近 1 天</el-radio-button>
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
          </el-radio-group>
          <el-select
            v-model="statsScene"
            placeholder="全部场景"
            clearable
            style="width: 140px"
            @change="loadStats"
          >
            <el-option v-for="s in SCENES" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
        </div>
        <div class="toolbar-right">
          <span v-if="lastUpdated" class="hint">更新于 {{ lastUpdated }}</span>
          <el-button @click="openAuditLogs">明文查看记录</el-button>
          <el-button :loading="statsLoading" @click="refreshStats">刷新统计</el-button>
        </div>
      </div>

      <el-alert
        v-if="statsError"
        type="error"
        :closable="false"
        show-icon
        :title="statsError"
        class="result-alert"
      />

      <div class="kpi-grid" v-loading="statsLoading">
        <el-card shadow="hover" class="stat-card" @click="quickDecision('')">
          <div class="stat-body">
            <div class="stat-label">事件总量</div>
            <div class="stat-value">{{ stats.total || 0 }}</div>
            <div class="stat-sub">统计窗口内全部判定记录（含放行）；点击查看全部</div>
          </div>
        </el-card>
        <el-card shadow="hover" class="stat-card pass" @click="quickDecision('PASS')">
          <div class="stat-body">
            <div class="stat-label">放行 <span class="stat-code">PASS</span></div>
            <div class="stat-value">{{ stats.passCount || 0 }}</div>
            <div class="stat-sub">判定为放行的条数；点击只看放行</div>
          </div>
        </el-card>
        <el-card shadow="hover" class="stat-card reject" @click="quickDecision('REJECT')">
          <div class="stat-body">
            <div class="stat-label">拒绝 <span class="stat-code">REJECT</span></div>
            <div class="stat-value">{{ stats.rejectCount || 0 }}</div>
            <div class="stat-sub">判定为拦截的条数；点击只看拒绝</div>
          </div>
        </el-card>
        <el-card shadow="hover" class="stat-card review" @click="quickDecision('REVIEW')">
          <div class="stat-body">
            <div class="stat-label">待复核 <span class="stat-code">REVIEW</span></div>
            <div class="stat-value">{{ stats.pendingReviewCount || 0 }}</div>
            <div class="stat-sub">
              尚未人工确认的条数；窗口内待复核共 {{ stats.reviewCount || 0 }} 条，已复核
              {{ stats.reviewedCount || 0 }} 条
            </div>
          </div>
        </el-card>
      </div>

      <div class="meta-note">
        口径说明：评分为 0–100 的可疑度参考值（规则命中权重累加），越高越可疑；放行 = 不拦截，
        拒绝 = 直接拦截，待复核 = 规则拿不准、需要人工确认。统计以当前「近 N 天」为窗口（含今天），
        实时查询风控事件表、无缓存；占比 = 该分组条数 ÷ 窗口内事件总量。上方统计的场景筛选独立于下方明细列表。
      </div>

      <el-tabs v-model="groupTab" class="group-tabs">
        <el-tab-pane label="按场景" name="scene">
          <el-table :data="stats.byScene || []" border stripe size="small">
            <el-table-column label="场景" min-width="180">
              <template #default="{ row }">{{ sceneLabel(row.key) }}</template>
            </el-table-column>
            <el-table-column prop="count" label="事件数" width="120" align="right" />
            <el-table-column label="占比" min-width="220">
              <template #default="{ row }">
                <el-progress
                  :percentage="percent(row.count)"
                  :stroke-width="10"
                  :show-text="false"
                />
              </template>
            </el-table-column>
            <el-table-column label="占比值" width="90" align="right">
              <template #default="{ row }">{{ percent(row.count) }}%</template>
            </el-table-column>
          </el-table>
          <el-empty
            v-if="!(stats.byScene || []).length"
            description="该窗口内没有可统计的场景：可放宽到近 30 天，或清除场景筛选"
          />
        </el-tab-pane>
        <el-tab-pane label="按规则" name="rule">
          <el-table :data="stats.byRule || []" border stripe size="small">
            <el-table-column prop="key" label="规则码" min-width="220" />
            <el-table-column prop="count" label="事件数" width="120" align="right" />
            <el-table-column label="占比" min-width="220">
              <template #default="{ row }">
                <el-progress
                  :percentage="percent(row.count)"
                  :stroke-width="10"
                  :show-text="false"
                />
              </template>
            </el-table-column>
            <el-table-column label="占比值" width="90" align="right">
              <template #default="{ row }">{{ percent(row.count) }}%</template>
            </el-table-column>
          </el-table>
          <el-empty
            v-if="!(stats.byRule || []).length"
            description="该窗口内没有命中任何风控规则：可放宽时间范围后重试"
          />
        </el-tab-pane>
        <el-tab-pane label="按决策" name="decision">
          <el-table :data="stats.byDecision || []" border stripe size="small">
            <el-table-column label="决策" min-width="180">
              <template #default="{ row }">
                <el-tooltip :content="'决策码：' + (row.key || '—')" placement="top">
                  <el-tag :type="decisionType(row.key)" size="small">
                    {{ decisionLabel(row.key) }}
                  </el-tag>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column prop="count" label="事件数" width="120" align="right" />
            <el-table-column label="占比" min-width="220">
              <template #default="{ row }">
                <el-progress
                  :percentage="percent(row.count)"
                  :stroke-width="10"
                  :show-text="false"
                />
              </template>
            </el-table-column>
            <el-table-column label="占比值" width="90" align="right">
              <template #default="{ row }">{{ percent(row.count) }}%</template>
            </el-table-column>
          </el-table>
          <el-empty
            v-if="!(stats.byDecision || []).length"
            description="该窗口内没有判定记录：风控事件由秒杀、领券、登录、注册场景实时写入"
          />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-card shadow="never" class="list-card">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-radio-group v-model="decision" @change="loadEvents(1, true)">
            <el-radio-button value="">全部</el-radio-button>
            <el-radio-button value="REJECT">拒绝</el-radio-button>
            <el-radio-button value="PASS">放行</el-radio-button>
            <el-radio-button value="REVIEW">待复核</el-radio-button>
          </el-radio-group>
          <el-tag
            v-if="subjectId"
            closable
            type="warning"
            effect="plain"
            class="subject-chip"
            @close="clearSubject"
          >
            只看主体 {{ subjectLabel(subjectType) }} · {{ subjectId }}
          </el-tag>
        </div>
        <div class="toolbar-right">
          <el-select
            v-model="scene"
            placeholder="全部场景"
            clearable
            style="width: 130px"
            @change="loadEvents(1, true)"
          >
            <el-option v-for="s in SCENES" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
          <el-select
            v-model="subjectType"
            placeholder="全部主体"
            clearable
            style="width: 120px"
            @change="loadEvents(1, true)"
          >
            <el-option v-for="s in SUBJECT_TYPES" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
          <el-input
            v-model="ruleCode"
            placeholder="规则码精确筛选"
            clearable
            style="width: 170px"
            @keyup.enter="loadEvents(1, true)"
            @clear="loadEvents(1, true)"
          />
          <el-button :loading="eventsLoading" @click="loadEvents(1, true)">查询</el-button>
          <el-button text @click="resetFilters">重置</el-button>
        </div>
      </div>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <div class="result-bar">
        <span class="result-count">
          {{ decisionLabel(decision || 'ALL') }} · 近 {{ statsDays }} 天 · 结果
          <b>{{ total }}</b> 条
        </span>
        <span class="hint">明细与统计共用「近 N 天」窗口；统计面板的场景筛选不作用于明细</span>
      </div>

      <el-table ref="listRef" :data="events" v-loading="eventsLoading" border stripe>
        <el-table-column label="时间" min-width="155">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="场景" width="100">
          <template #default="{ row }">{{ sceneLabel(row.scene) }}</template>
        </el-table-column>
        <el-table-column label="主体" min-width="210">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ subjectLabel(row.subjectType) }}</el-tag>
            <span class="subject-id">{{ row.subjectId || '--' }}</span>
            <span class="mask-tip">默认脱敏</span>
          </template>
        </el-table-column>
        <el-table-column label="手机号" width="125">
          <template #default="{ row }">{{ row.userPhone || '—' }}</template>
        </el-table-column>
        <el-table-column label="规则码" min-width="170">
          <template #default="{ row }">
            <span class="rule-code">{{ row.ruleCode || '--' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="决策" width="100" align="center">
          <template #default="{ row }">
            <el-tooltip :content="'决策码：' + (row.decision || '—')" placement="top">
              <el-tag :type="decisionType(row.decision)" size="small">
                {{ decisionLabel(row.decision) }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="证据" min-width="280" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="evidence">{{ row.evidence || '--' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="复核" min-width="180">
          <template #default="{ row }">
            <template v-if="row.reviewed">
              <el-tag type="success" size="small">已复核</el-tag>
              <div class="cell-sub">
                {{ row.reviewedByName || '—' }} · {{ formatTime(row.reviewedAt) }}
              </div>
              <el-tooltip :content="row.reviewConclusion || '—'" placement="top">
                <div class="cell-sub ellipsis">结论：{{ row.reviewConclusion || '—' }}</div>
              </el-tooltip>
            </template>
            <el-tag v-else-if="row.decision === 'REVIEW'" type="warning" size="small" effect="plain">
              待复核
            </el-tag>
            <span v-else class="cell-sub">无需复核</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.decision === 'REVIEW' && !row.reviewed"
              link
              type="success"
              @click="openReview(row)"
            >
              标记已复核
            </el-button>
            <el-button link type="primary" @click="openUnmask(row)">查看明文</el-button>
            <el-button
              v-if="row.subjectId"
              link
              type="warning"
              @click="viewSubjectHistory(row)"
            >
              同主体
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-wrap">
            <el-empty description="当前条件下没有风控事件" />
            <div class="cell-sub empty-tip">
              风控事件在秒杀、领券、登录、注册场景实时写入。可放宽时间窗口、清空场景 / 主体 / 决策筛选后重试；
              如果长时间为空，请确认对应业务是否真实发生过。
            </div>
            <div class="empty-actions">
              <el-button v-if="decision || scene || subjectType || ruleCode || subjectId" @click="resetFilters">
                清除筛选
              </el-button>
              <el-button type="primary" plain @click="expandWindow">放宽到近 30 天</el-button>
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

      <div class="meta-note">
        动作说明：「查看明文」会记录操作人、原因与时间到明文查看记录，可点右上角查看；
        「同主体」按当前事件的场景与主体 ID 过滤历史，用于判断是否重复命中。
      </div>
    </el-card>

    <!-- 标记已复核：复核结论落库，列表显示复核人 / 时间 -->
    <el-dialog v-model="reviewVisible" title="标记风控事件已复核" width="560px" append-to-body>
      <div v-if="reviewRow" class="review-body">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="事件编号">#{{ reviewRow.id }}</el-descriptions-item>
          <el-descriptions-item label="场景">{{ sceneLabel(reviewRow.scene) }}</el-descriptions-item>
          <el-descriptions-item label="主体">{{ subjectLabel(reviewRow.subjectType) }}</el-descriptions-item>
          <el-descriptions-item label="评分">{{ reviewRow.score ?? '—' }} / 100</el-descriptions-item>
          <el-descriptions-item label="命中规则" :span="2">
            {{ reviewRow.ruleCode || '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="证据" :span="2">
            {{ reviewRow.evidence || '—' }}
          </el-descriptions-item>
        </el-descriptions>
        <div class="review-guide">
          请填写你的判断依据（至少 2 个字，最多 200 字）：例如「已电话联系用户，确认为本人操作」或
          「设备与常用地不符，已冻结账号并通知改密」。结论只做人工确认留痕，不会改写原始判定和评分。
        </div>
        <el-input
          v-model="reviewConclusion"
          type="textarea"
          :rows="3"
          maxlength="200"
          show-word-limit
          placeholder="请填写复核结论，例如：确认为本人操作，放行；或：疑似盗号，已通知用户改密"
          class="review-input"
        />
        <div class="cell-sub">提交后本行会显示复核人、时间与结论，顶部「待复核」同步减一。</div>
      </div>
      <template #footer>
        <el-button @click="reviewVisible = false">取消</el-button>
        <el-button type="primary" :loading="reviewSubmitting" @click="submitReview">确认复核</el-button>
      </template>
    </el-dialog>

    <!-- 查看明文（高权限，写审计日志） -->
    <el-dialog v-model="unmaskVisible" title="风控事件明文" width="620px" append-to-body>
      <template v-if="unmaskData">
        <el-descriptions :column="1" border size="small" class="unmask-desc">
          <el-descriptions-item label="事件编号">
            #{{ unmaskRow?.id }} · {{ sceneLabel(unmaskRow?.scene) }}
          </el-descriptions-item>
          <el-descriptions-item label="主体">
            {{ subjectLabel(unmaskData.subjectType) }} · {{ unmaskData.subjectId || '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="手机号">{{ unmaskData.userPhone || '—' }}</el-descriptions-item>
          <el-descriptions-item label="证据">{{ unmaskData.evidence || '—' }}</el-descriptions-item>
        </el-descriptions>
        <el-alert type="warning" :closable="false" show-icon class="unmask-audit">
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

    <!-- 明文查看记录 -->
    <el-dialog v-model="auditVisible" title="明文查看记录" width="780px" append-to-body>
      <el-table
        :data="auditLogs"
        v-loading="auditLoading"
        border
        stripe
        size="small"
        empty-text="暂无明文查看记录：只有点过「查看明文」才会在这里留痕"
      >
        <el-table-column label="场景" width="110">
          <template #default="{ row }">{{ auditSceneLabel(row.scene) }}</template>
        </el-table-column>
        <el-table-column prop="target" label="对象" min-width="160" />
        <el-table-column prop="reason" label="原因" min-width="200" show-overflow-tooltip />
        <el-table-column prop="operatorName" label="操作人" width="110" />
        <el-table-column label="时间" min-width="160">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="auditPage"
        :page-size="auditSize"
        :total="auditTotal"
        layout="total, prev, pager, next"
        class="pager"
        @current-change="loadAuditLogs"
      />
      <div class="meta-note">
        记录口径：每次查看明文都会写入一条审计（操作人、对象、原因、时间），按时间倒序分页展示，不可删除。
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminPrivacyAuditLogs,
  adminRiskEvents,
  adminRiskEventReview,
  adminRiskEventStats,
  adminUnmask
} from '@/api/admin'
import { RISK_DECISION, RISK_SCENE, RISK_SUBJECT_TYPE } from '@/utils/labels'
import { humanError } from '@/utils/error'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const route = useRoute()

// 历史上存在但未进公共字典的场景，用中文兜底，避免把英文码暴露给业务管理员
const EXTRA_SCENES = { PRICE_CHANGE: '改价', STORE: '门店', COST: '成本', COMPETITOR: '竞品' }
const EXTRA_SUBJECTS = { STORE: '门店', PRODUCT: '商品' }

const SCENES = ['SECKILL', 'COUPON_CLAIM', 'LOGIN', 'REGISTER', 'PRICE_CHANGE', 'STORE'].map((value) => ({
  value,
  label: RISK_SCENE[value] || EXTRA_SCENES[value]
}))
const SUBJECT_TYPES = ['USER', 'DEVICE', 'IP'].map((value) => ({
  value,
  label: RISK_SUBJECT_TYPE[value]
}))
const DECISION_TYPES = { PASS: 'success', REJECT: 'danger', REVIEW: 'warning' }

function sceneLabel(code) {
  if (!code) return '—'
  return RISK_SCENE[code] || EXTRA_SCENES[code] || '其他场景'
}
function subjectLabel(code) {
  if (!code) return '—'
  return RISK_SUBJECT_TYPE[code] || EXTRA_SUBJECTS[code] || '其他主体'
}
function decisionLabel(code) {
  if (!code || code === 'ALL') return '全部决策'
  return RISK_DECISION[code] || '其他决策'
}
function decisionType(code) {
  return DECISION_TYPES[code] || 'info'
}

/* ---------- 统计 ---------- */
const statsDays = ref(7)
const statsScene = ref('')
const statsLoading = ref(false)
const groupTab = ref('scene')
const statsError = ref('')
const listRef = ref(null)
const errorText = ref('')
const lastUpdated = ref('')
const stats = reactive({
  total: 0,
  passCount: 0,
  rejectCount: 0,
  reviewCount: 0,
  pendingReviewCount: 0,
  reviewedCount: 0,
  byScene: [],
  byRule: [],
  byDecision: []
})

const overviewType = computed(() => {
  if (stats.pendingReviewCount > 0) return 'warning'
  if (stats.rejectCount > 0) return 'info'
  return 'success'
})
const overviewText = computed(() => {
  if (statsLoading.value && !stats.total) return `正在统计近 ${statsDays.value} 天风控事件…`
  if (statsError.value) return '统计加载失败，可点右上角「刷新统计」重试'
  const pending = stats.pendingReviewCount || 0
  const review = stats.reviewCount || 0
  const suffix = pending > 0
    ? `其中 ${pending} 条待人工复核，请优先点「标记已复核」并填写结论。`
    : review > 0
      ? `待复核 ${review} 条均已完成人工确认。`
      : '当前没有待复核事件。'
  return `近 ${statsDays.value} 天共 ${stats.total || 0} 条风控事件：拒绝 ${stats.rejectCount || 0} 条、放行 ${stats.passCount || 0} 条；${suffix}`
})

function percent(count) {
  const total = Number(stats.total) || 0
  if (!total) return 0
  return Math.round((Number(count || 0) / total) * 1000) / 10
}

async function loadStats() {
  statsLoading.value = true
  statsError.value = ''
  try {
    const res = await adminRiskEventStats({
      days: statsDays.value,
      scene: statsScene.value || undefined
    })
    const d = res.data || {}
    stats.total = d.total || 0
    stats.passCount = d.passCount || 0
    stats.rejectCount = d.rejectCount || 0
    stats.reviewCount = d.reviewCount || 0
    stats.pendingReviewCount = d.pendingReviewCount || 0
    stats.reviewedCount = d.reviewedCount || 0
    stats.byScene = d.byScene || []
    stats.byRule = d.byRule || []
    stats.byDecision = d.byDecision || []
    lastUpdated.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  } catch (e) {
    statsError.value = humanError(e, '风控统计加载失败，请稍后重试')
    stats.total = 0
    stats.passCount = 0
    stats.rejectCount = 0
    stats.reviewCount = 0
    stats.pendingReviewCount = 0
    stats.reviewedCount = 0
    stats.byScene = []
    stats.byRule = []
    stats.byDecision = []
  } finally {
    statsLoading.value = false
  }
}

/** 顶部「刷新统计」：刷新后把事件表带到视口，统计与明细都看得见 */
async function refreshStats() {
  await loadStats()
  await scrollToResult(listRef)
}

function onDaysChange() {
  loadStats()
  loadEvents(1)
}

/* ---------- 事件明细 ---------- */
const events = ref([])
const eventsLoading = ref(false)
const decision = ref(route.query.decision || '')
const scene = ref('')
const subjectType = ref('')
const subjectId = ref('')
const ruleCode = ref('')
const page = ref(1)
const size = ref(20)
const total = ref(0)

async function loadEvents(targetPage, shouldScroll = false) {
  if (targetPage) page.value = targetPage
  eventsLoading.value = true
  errorText.value = ''
  try {
    const res = await adminRiskEvents({
      scene: scene.value || undefined,
      subjectType: subjectType.value || undefined,
      subjectId: subjectId.value || undefined,
      ruleCode: ruleCode.value || undefined,
      decision: decision.value || undefined,
      days: statsDays.value,
      page: page.value,
      size: size.value
    })
    events.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    errorText.value = humanError(e, '风控事件加载失败，请稍后重试')
    events.value = []
    total.value = 0
  } finally {
    eventsLoading.value = false
  }
  // 仅用户主动筛选/查询时滚动到事件表
  if (shouldScroll) await scrollToResult(listRef)
}

function quickDecision(target) {
  decision.value = target
  loadEvents(1, true)
}

/** 按当前事件的场景 + 主体 ID 看历史命中 */
async function viewSubjectHistory(row) {
  scene.value = row.scene || ''
  subjectType.value = row.subjectType || ''
  subjectId.value = row.subjectId || ''
  decision.value = ''
  await loadEvents(1, true)
}

function clearSubject() {
  subjectId.value = ''
  loadEvents(1, true)
}

function resetFilters() {
  decision.value = ''
  scene.value = ''
  subjectType.value = ''
  subjectId.value = ''
  ruleCode.value = ''
  loadEvents(1, true)
}

function expandWindow() {
  statsDays.value = 30
  loadStats()
  loadEvents(1, true)
}

/* ---------- 查看明文（仅 ADMIN，写审计日志） ---------- */
const unmaskVisible = ref(false)
const unmaskRow = ref(null)
const unmaskData = ref(null)

async function openUnmask(row) {
  let reason = ''
  try {
    const { value } = await ElMessageBox.prompt(
      `查看风控事件 #${row.id} 的明文主体与手机号。请填写查看原因（必填，最多 100 字），本次查看将写入审计日志。`,
      '查看明文',
      {
        confirmButtonText: '确认查看',
        cancelButtonText: '取消',
        inputType: 'textarea',
        inputValue: '排查风控告警',
        inputPlaceholder: '如：排查风控告警',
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
    const res = await adminUnmask({ scene: 'RISK_EVENT', id: row.id, reason })
    unmaskRow.value = row
    unmaskData.value = res.data || null
    unmaskVisible.value = true
  } catch (e) {
    ElMessage.error(humanError(e, '查看明文失败，请稍后重试'))
  }
}

/* ---------- 标记已复核 ---------- */
const reviewVisible = ref(false)
const reviewRow = ref(null)
const reviewConclusion = ref('')
const reviewSubmitting = ref(false)

function openReview(row) {
  reviewRow.value = row
  reviewConclusion.value = ''
  reviewVisible.value = true
}

async function submitReview() {
  const row = reviewRow.value
  const conclusion = reviewConclusion.value.trim()
  if (!row) return
  if (conclusion.length < 2) {
    ElMessage.warning('请填写至少 2 个字的复核结论，说明你的判断依据')
    return
  }
  reviewSubmitting.value = true
  try {
    const res = await adminRiskEventReview(row.id, conclusion)
    const data = res.data || {}
    // 就地更新当前行，不重载列表；复核人 / 时间 / 结论以接口返回为准
    row.reviewed = true
    row.reviewedByName =
      data.reviewedByName ||
      data.reviewerName ||
      userStore.userInfo?.nickname ||
      userStore.userInfo?.username ||
      '当前账号'
    row.reviewedAt = data.reviewedAt || new Date().toISOString()
    row.reviewConclusion = data.reviewConclusion || conclusion
    // 顶部统计同步：待复核减一、已复核加一，与后端口径一致
    stats.pendingReviewCount = Math.max(0, (stats.pendingReviewCount || 0) - 1)
    stats.reviewedCount = (stats.reviewedCount || 0) + 1
    reviewVisible.value = false
    ElMessage.success(`事件 #${row.id} 已复核，结论已留痕`)
  } catch (e) {
    ElMessage.error(humanError(e, '标记复核失败，请稍后重试'))
  } finally {
    reviewSubmitting.value = false
  }
}

/* ---------- 明文查看记录 ---------- */
const auditVisible = ref(false)
const auditLoading = ref(false)
const auditLogs = ref([])
const auditPage = ref(1)
const auditSize = ref(10)
const auditTotal = ref(0)

const AUDIT_SCENE_LABELS = { RISK_EVENT: '风控事件', ORDER: '订单' }
function auditSceneLabel(code) {
  return AUDIT_SCENE_LABELS[code] || '其他场景'
}

async function loadAuditLogs(targetPage) {
  if (targetPage) auditPage.value = targetPage
  auditLoading.value = true
  try {
    const res = await adminPrivacyAuditLogs({ page: auditPage.value, size: auditSize.value })
    auditLogs.value = res.data.records || []
    auditTotal.value = res.data.total || 0
  } catch (e) {
    auditLogs.value = []
    auditTotal.value = 0
    ElMessage.error(humanError(e, '加载明文查看记录失败，请稍后重试'))
  } finally {
    auditLoading.value = false
  }
}

function openAuditLogs() {
  auditVisible.value = true
  loadAuditLogs(1)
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
  line-height: 1.5;
}
.overview-alert,
.privacy-alert {
  margin-bottom: 14px;
}
.cell-sub {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.4;
}
.cell-sub.ellipsis {
  max-width: 170px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.stat-code {
  margin-left: 4px;
  font-family: var(--font-mono, monospace);
  font-size: 10px;
  color: var(--text-4);
  opacity: 0.75;
}
.review-input {
  margin-top: 8px;
}
.review-guide {
  margin-top: 14px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.review-body .cell-sub {
  margin-top: 8px;
}
.mask-tip {
  margin-left: 6px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.unmask-desc {
  margin-bottom: 12px;
}
.unmask-audit {
  margin-top: 4px;
}
.result-alert {
  margin-bottom: 10px;
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}
.stat-card {
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s;
}
.stat-card :deep(.el-card__body) {
  padding: 18px 20px;
}
.stat-label {
  color: var(--text-4);
  font-size: var(--fs-sm);
  margin-bottom: 6px;
}
.stat-value {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.2;
}
.stat-sub {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.4;
}
.stat-card.pass {
  border-color: var(--el-color-success-light-7);
}
.stat-card.pass .stat-value {
  color: var(--el-color-success);
}
.stat-card.reject {
  border-color: var(--el-color-danger-light-7);
}
.stat-card.reject .stat-value {
  color: var(--el-color-danger);
}
.stat-card.review {
  border-color: var(--el-color-warning-light-7);
}
.stat-card.review .stat-value {
  color: var(--el-color-warning);
}
.meta-note {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--el-border-color-lighter);
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.group-tabs {
  margin-top: 16px;
}
.list-card {
  margin-top: 16px;
}
.subject-chip {
  max-width: 320px;
}
.subject-id {
  margin-left: 8px;
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-xs);
  color: var(--text-2);
  word-break: break-all;
}
.rule-code {
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.evidence {
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.result-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
  padding: 8px 12px;
  background: var(--el-fill-color-lighter);
  border-radius: 4px;
}
.result-count {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.empty-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
}
.empty-tip {
  max-width: 560px;
  text-align: center;
  line-height: 1.6;
}
.empty-actions {
  display: flex;
  gap: 10px;
}
.pager {
  margin-top: 14px;
  justify-content: flex-end;
}
@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 640px) {
  .kpi-grid {
    grid-template-columns: 1fr;
  }
}
</style>
