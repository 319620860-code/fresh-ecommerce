<template>
  <div class="merchant-dashboard">
    <!-- 分层页签：经营看板（默认） / 销售趋势 / 配送设置，避免七个区段纵向堆叠整页下拉 -->
    <el-tabs v-model="dashTab" class="dash-tabs">
      <el-tab-pane label="经营看板" name="overview">
        <el-row :gutter="16">
          <el-col :span="6">
            <el-card shadow="hover" class="stat-card">
              <div class="stat-icon"><el-icon :size="22"><Box /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">今日订单</div>
                <div class="stat-value">{{ overview.todayOrderCount || 0 }}</div>
              </div>
            </el-card>
          </el-col>
          <el-col :span="6">
            <el-card shadow="hover" class="stat-card money">
              <div class="stat-icon"><el-icon :size="22"><Wallet /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">今日销售额(元)</div>
                <div class="stat-value money tabular-nums">{{ formatMoney(overview.todaySales) }}</div>
              </div>
            </el-card>
          </el-col>
          <el-col :span="6">
            <el-card shadow="hover" class="stat-card">
              <div class="stat-icon"><el-icon :size="22"><Goods /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">在售商品</div>
                <div class="stat-value">
                  {{ overview.onSaleProducts || 0
                  }}<span class="stat-sub">/ {{ overview.totalProducts || 0 }}</span>
                </div>
              </div>
            </el-card>
          </el-col>
          <el-col :span="6">
            <el-card
              shadow="hover"
              class="stat-card warn"
              style="cursor: pointer"
              @click="$router.push('/merchant/stock-alerts')"
            >
              <div class="stat-icon"><el-icon :size="22"><Bell /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">库存预警 ›</div>
                <div class="stat-value">{{ overview.lowStockCount || 0 }}</div>
              </div>
            </el-card>
          </el-col>
        </el-row>

        <el-row :gutter="16" class="dash-row">
          <!-- 履约 SLA（近 30 天）：按时率 / 迟到 / 在途超时 / 冷链按时率 -->
          <el-col :span="12">
            <el-card shadow="never" header="履约 SLA（近 30 天）">
              <el-row :gutter="16">
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num" :class="sla.onTimeRate >= 90 ? 'good' : 'warn'">{{ sla.onTimeRate }}%</div>
                    <div class="sla-label">按时率</div>
                  </div>
                </el-col>
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num danger">{{ sla.lateOrders }}</div>
                    <div class="sla-label">迟到订单</div>
                  </div>
                </el-col>
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num warn">{{ sla.atRiskOrders }}</div>
                    <div class="sla-label">在途超时</div>
                  </div>
                </el-col>
                <el-col :span="6">
                  <div class="sla-item">
                    <div class="sla-num" :class="sla.coldChainOnTimeRate >= 90 ? 'good' : 'warn'">
                      {{ sla.coldChainOnTimeRate }}%
                    </div>
                    <div class="sla-label">冷链按时率（{{ sla.coldChainOrders }} 单）</div>
                  </div>
                </el-col>
              </el-row>
              <div
                class="sla-alert-line"
                v-if="slaPending > 0"
                style="cursor: pointer"
                @click="$router.push('/merchant/sla-alerts')"
              >
                <el-icon><WarningFilled /></el-icon> 待处理超时告警 <b>{{ slaPending }}</b> 条（点击查看并处理，
                系统每 5 分钟自动扫描在途超时订单）
              </div>
              <div class="sla-foot">
                迟到订单平均延迟 {{ sla.avgDelayMinutes }} 分钟 · 统计口径：近 {{ sla.windowDays }} 天已发货订单（按预计送达时间判定）
                <el-button link type="primary" size="small" @click="$router.push('/merchant/sla-alerts')"
                  >告警明细 ›</el-button
                >
              </div>
            </el-card>
          </el-col>
          <!-- 图片质量巡检（维度7）：尺寸 / 比例 / 体积 / 可读性 -->
          <el-col :span="12">
            <el-card shadow="never">
              <template #header>
                <div class="ia-head">
                  <span>图片质量巡检</span>
                  <span class="ia-sub">主图规范：≥300px、建议 1:1、≤1MB</span>
                </div>
              </template>
              <div class="ia-body">
                <div class="ia-stat">
                  <span class="sla-num" :class="imageAudit.passRate >= 90 ? 'good' : 'warn'">{{ imageAudit.passRate }}%</span>
                  <span class="ia-label">合规率（{{ imageAudit.passed }}/{{ imageAudit.total }}）</span>
                </div>
                <div class="ia-issues" v-if="imageAudit.issues && imageAudit.issues.length">
                  <el-tag
                    v-for="it in imageAudit.issues.slice(0, 4)"
                    :key="it.productId"
                    size="small"
                    type="warning"
                    effect="plain"
                    round
                  >
                    {{ it.productName }}：{{ it.problems.join('、') }}
                  </el-tag>
                  <span v-if="imageAudit.issues.length > 4" class="ia-more">等 {{ imageAudit.issues.length }} 项待优化</span>
                </div>
                <div v-else class="ia-ok"><el-icon><CircleCheckFilled /></el-icon> 全部商品图符合规范</div>
              </div>
            </el-card>
          </el-col>
        </el-row>

        <el-row :gutter="16" class="dash-row">
          <!-- 订单状态分布（原独立整行卡片，移至原消息通知位置） -->
          <el-col :span="12">
            <el-card shadow="never" header="订单状态分布">
              <el-table :data="statusRows" size="small" max-height="120">
                <el-table-column prop="statusText" label="状态" />
                <el-table-column prop="count" label="数量" />
              </el-table>
            </el-card>
          </el-col>
          <!-- 待办提醒 -->
          <el-col :span="12">
            <el-card shadow="never" header="待办提醒">
              <el-descriptions :column="1" border>
                <el-descriptions-item label="待发货订单">{{
                  overview.pendingShipOrders || 0
                }}</el-descriptions-item>
                <el-descriptions-item label="库存预警商品">{{
                  overview.lowStockCount || 0
                }}</el-descriptions-item>
              </el-descriptions>
            </el-card>
          </el-col>
        </el-row>
      </el-tab-pane>

      <el-tab-pane label="销售趋势" name="trend">
        <el-card shadow="never" header="销售趋势">
          <div class="trend-toolbar">
            <el-radio-group v-model="days" @change="loadTrend">
              <el-radio-button :value="7">近 7 天</el-radio-button>
              <el-radio-button :value="30">近 30 天</el-radio-button>
            </el-radio-group>
          </div>
          <div ref="chartRef" class="trend-chart"></div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="配送设置" name="delivery">
        <!-- 半小时达设置（门店覆盖区订单支付后自动拣货配送） -->
        <el-card shadow="never">
          <template #header><el-icon><Zap /></el-icon> 半小时达设置</template>
          <el-form label-width="110px" style="max-width: 460px">
            <el-form-item label="开通半小时达">
              <el-switch v-model="halfHourForm.halfHourEnabled" />
              <span class="half-hour-tip">开启后，收货地址在「门店覆盖区」且处于营业时段的订单，支付即自动拣货配送</span>
            </el-form-item>
            <el-form-item label="营业时段">
              <el-time-picker
                v-model="halfHourForm.businessStart"
                placeholder="开始时间"
                format="HH:mm"
                value-format="HH:mm"
                style="width: 130px"
              />
              <span style="margin: 0 8px">至</span>
              <el-time-picker
                v-model="halfHourForm.businessEnd"
                placeholder="结束时间"
                format="HH:mm"
                value-format="HH:mm"
                style="width: 130px"
              />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="savingHalfHour" @click="saveHalfHour">保存设置</el-button>
            </el-form-item>
          </el-form>
        </el-card>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, nextTick, onBeforeUnmount, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Box, Wallet, Goods, Bell } from '@element-plus/icons-vue'
import { initBrandChart } from '@/utils/echartsTheme'
import {
  merchantOverview,
  merchantSalesTrend,
  merchantFulfillmentSla,
  merchantImageAudit,
  merchantSlaPendingCount,
  deliverySettings,
  updateDeliverySettings
} from '@/api/merchant'
import { STATUS } from '@/utils/brandPalette'

const overview = reactive({
  todayOrderCount: 0,
  todaySales: 0,
  totalProducts: 0,
  onSaleProducts: 0,
  lowStockCount: 0,
  pendingShipOrders: 0,
  statusCounts: {}
})

// 履约 SLA（近 30 天）
const sla = reactive({
  windowDays: 30,
  totalOrders: 0,
  onTimeOrders: 0,
  lateOrders: 0,
  onTimeRate: 100,
  atRiskOrders: 0,
  coldChainOrders: 0,
  coldChainOnTimeRate: 100,
  avgDelayMinutes: 0
})

// 图片质量巡检
const imageAudit = reactive({
  total: 0,
  passed: 0,
  failed: 0,
  passRate: 100,
  issues: []
})

// 待处理 SLA 超时告警数
const slaPending = ref(0)

const days = ref(7)
const chartRef = ref(null)
let chart = null
let trendLoaded = false

/* ---------- 页签：默认经营看板；销售趋势首次打开时才初始化图表（隐藏容器初始化会得到 0 宽） ---------- */
const dashTab = ref('overview')
watch(dashTab, async (t) => {
  if (t !== 'trend') return
  await nextTick()
  if (!trendLoaded) {
    trendLoaded = true
    await loadTrend()
  } else if (chart) {
    chart.resize()
  }
})

const statusTextMap = {
  CREATED: '待支付',
  PAID: '已支付',
  SHIPPED: '已发货',
  DELIVERED: '已收货',
  COMPLETED: '已完成',
  CANCELLED: '已取消'
}
const statusRows = computed(() =>
  Object.entries(overview.statusCounts || {}).map(([k, v]) => ({
    statusText: statusTextMap[k] || k,
    count: v
  }))
)

function formatMoney(v) {
  if (v == null) return '0.00'
  return Number(v).toFixed(2)
}

async function loadOverview() {
  try {
    const res = await merchantOverview()
    Object.assign(overview, res.data)
  } catch (e) {
    console.warn('[merchant/Dashboard] 经营概览加载失败', e)
  }
}

async function loadSla() {
  try {
    const res = await merchantFulfillmentSla()
    Object.assign(sla, res.data)
  } catch (e) {
    // 接口异常时保持默认值
  }
}

async function loadSlaPending() {
  try {
    const res = await merchantSlaPendingCount()
    slaPending.value = Number(res.data || 0)
  } catch (e) {
    slaPending.value = 0
  }
}

async function loadImageAudit() {
  try {
    const res = await merchantImageAudit()
    Object.assign(imageAudit, res.data)
    if (!Array.isArray(imageAudit.issues)) imageAudit.issues = []
  } catch (e) {
    // 接口异常时保持默认值
  }
}

async function loadTrend() {
  const res = await merchantSalesTrend(days.value)
  const data = res.data
  await nextTick()
  if (!chart) chart = initBrandChart(chartRef.value)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['销售额', '订单数'] },
    grid: { left: 50, right: 50, top: 40, bottom: 40 },
    xAxis: { type: 'category', data: data.dates },
    yAxis: [
      { type: 'value', name: '销售额(元)' },
      { type: 'value', name: '订单数' }
    ],
    series: [
      {
        name: '销售额',
        type: 'line',
        smooth: true,
        yAxisIndex: 0,
        data: (data.salesAmounts || []).map((v) => Number(v).toFixed(2)),
        itemStyle: { color: STATUS.success },
        areaStyle: { opacity: 0.12 }
      },
      {
        name: '订单数',
        type: 'bar',
        yAxisIndex: 1,
        data: data.orderCounts || [],
        itemStyle: { color: STATUS.warning }
      }
    ]
  })
}

// 半小时达设置
// 营业时段口径统一为 "HH:mm"：真实后端（LocalTime，Jackson 默认省略 :00 秒）与
// mock 种子/PUT 存储均为该格式；normClock 兼容历史 "HH:mm:ss" 脏数据，
// 避免 el-time-picker(value-format="HH:mm") 解析失败导致输入框显示为空
function normClock(v, fallback) {
  const s = v == null ? '' : String(v).trim()
  return /^\d{1,2}:\d{2}/.test(s) ? s.slice(0, 5) : fallback
}

const halfHourForm = reactive({ halfHourEnabled: false, businessStart: '08:00', businessEnd: '22:00' })
const savingHalfHour = ref(false)

async function loadHalfHour() {
  try {
    const res = await deliverySettings()
    halfHourForm.halfHourEnabled = !!res.data.halfHourEnabled
    halfHourForm.businessStart = normClock(res.data.businessStart, '08:00')
    halfHourForm.businessEnd = normClock(res.data.businessEnd, '22:00')
  } catch (e) {
    // 接口异常时保持默认值
  }
}

async function saveHalfHour() {
  if (!halfHourForm.businessStart || !halfHourForm.businessEnd) {
    ElMessage.warning('请设置完整的营业时段')
    return
  }
  if (halfHourForm.businessStart >= halfHourForm.businessEnd) {
    ElMessage.warning('营业时段的开始时间需早于结束时间')
    return
  }
  savingHalfHour.value = true
  try {
    await updateDeliverySettings({
      halfHourEnabled: halfHourForm.halfHourEnabled,
      businessStart: halfHourForm.businessStart,
      businessEnd: halfHourForm.businessEnd
    })
    ElMessage.success('设置已保存')
  } finally {
    savingHalfHour.value = false
  }
}

onMounted(async () => {
  // 五个数据源互不依赖：任一组失败不得中断其余加载（原先顺序 await，概览失败会连带
  // 丢掉 SLA / 图片巡检 / 配送设置四组数据）
  await Promise.allSettled([
    loadOverview(),
    loadSla(),
    loadSlaPending(),
    loadImageAudit(),
    loadHalfHour()
  ])
  // 销售趋势图表懒加载：切到「销售趋势」页签时再初始化
})
onBeforeUnmount(() => {
  if (chart) chart.dispose()
})
</script>

<style scoped>
.sla-item {
  text-align: center;
  padding: 6px 0;
}
.sla-num {
  font-size: var(--fs-2xl);
  font-weight: 700;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
.sla-num.good {
  color: var(--brand-green);
}
.sla-num.warn {
  color: var(--el-color-warning-dark-2);
}
.sla-num.danger {
  color: var(--brand-price);
}
.sla-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 4px;
}
.sla-alert-line {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--brand-price);
}
.sla-alert-line b {
  font-weight: 700;
}

.sla-foot {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

/* 图片质量巡检 */
.ia-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.ia-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
  font-weight: 400;
}
.ia-body {
  display: flex;
  align-items: center;
  gap: 24px;
  flex-wrap: wrap;
}
.ia-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 90px;
}
.ia-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 4px;
}
.ia-issues {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  flex: 1;
}
.ia-more {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.ia-ok {
  font-size: var(--fs-sm);
  color: var(--brand-green);
}

.half-hour-tip {
  margin-left: 12px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.stat-card :deep(.el-card__body) {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 20px 22px;
}
.stat-icon {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex: none;
  background: var(--brand-green-tint);
  color: var(--brand-green);
}
.stat-card.money .stat-icon {
  background: var(--accent-tint-warm);
  color: var(--brand-accent-deep);
}
.stat-card.warn .stat-icon {
  background: var(--amber-tint-deep);
  color: var(--brand-accent-text);
}
.stat-body {
  min-width: 0;
}
.stat-label {
  color: var(--text-4);
  font-size: var(--fs-sm);
  margin-bottom: 4px;
}
.stat-value {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--brand-green);
  line-height: 1.2;
}
.stat-value.money {
  color: var(--brand-accent-deep);
}
.stat-value .stat-sub {
  font-size: var(--fs-sm);
  color: var(--text-4);
  font-weight: 400;
  margin-left: 4px;
}
.stat-card.warn .stat-value {
  color: var(--brand-accent-text);
}
.trend-toolbar {
  margin-bottom: 12px;
}
.trend-chart {
  width: 100%;
  height: 320px;
}
/* 页签分层：标签与卡片间距收敛，行间距统一 12px */
.dash-tabs :deep(.el-tabs__header) {
  margin-bottom: 10px;
}
.dash-tabs :deep(.el-tabs__content) {
  overflow: visible;
}
.dash-row {
  margin-top: 10px;
  /* 盒马式看板：左右两列等高对齐，卡片不再随内容参差不齐 */
  display: flex;
  flex-wrap: wrap;
}

.dash-row > .el-col {
  display: flex;
}

.dash-row > .el-col > .el-card {
  flex: 1;
  width: 100%;
  display: flex;
  flex-direction: column;
}

.dash-row > .el-col > .el-card :deep(.el-card__body) {
  flex: 1;
}
</style>
