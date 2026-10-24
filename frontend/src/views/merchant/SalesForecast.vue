<template>
  <div class="merchant-forecast">
    <!-- 指标卡 -->
    <el-row :gutter="16">
      <el-col :span="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">采用模型</div>
          <div class="kpi-value model">{{ metrics.model || '-' }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">预测准确度 MAPE</div>
          <div class="kpi-value">{{ metrics.mape != null ? metrics.mape + '%' : '-' }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">MAE / RMSE</div>
          <div class="kpi-value small">{{ metrics.mae }} / {{ metrics.rmse }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="hover" class="kpi">
          <div class="kpi-label">历史日均销量</div>
          <div class="kpi-value">{{ metrics.avgDaily }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="fc-chart-card">
      <template #header>
        <div class="card-head">
          <span>销量预测（历史 {{ metrics.historyDays || 0 }} 天 · 未来 {{ horizon }} 天）</span>
          <el-radio-group v-model="horizon" size="small" @change="load">
            <el-radio-button :value="7">预测 7 天</el-radio-button>
            <el-radio-button :value="14">预测 14 天</el-radio-button>
          </el-radio-group>
        </div>
      </template>
      <div ref="chartRef" class="forecast-chart"></div>
      <div class="hint">
        实线为历史日销量，虚线为模型预测，浅色带为 95% 置信区间；模型在
        <b>移动平均 / Holt 线性趋势 / Holt-Winters(周期7)</b> 中按 MAPE 择优。
      </div>
    </el-card>

    <!-- 三张分析表收进页签：默认只看一张，避免纵向堆叠整页下拉；页签区吃掉剩余高度，表内滚动 -->
    <el-tabs v-model="fcTab" class="fc-tabs">
      <el-tab-pane name="adjust">
        <template #label>
          <span class="fc-tab-label">
            外生因子调整
            <el-tag v-if="adjustRows.length" size="small" effect="plain" :type="hasAdjust ? 'warning' : 'info'">
              {{ hasAdjust ? `${adjustCount} 天受影响` : '无调整' }}
            </el-tag>
          </span>
        </template>
        <div class="pane-body">
          <p class="adj-hint">
            节假日/节令为本地静态系数表（零外部依赖）；天气因子{{
              weatherEnabled ? '已接入实时天气（wttr.in）' : '默认关闭'
            }}。系数 &gt; 1 推高需求，&lt; 1 抑制需求。
          </p>
          <div v-if="hasAdjust" class="table-grow">
            <el-table
              :data="adjustRows.filter((r) => r.factor != 1 || r.note)"
              size="small"
              border
              max-height="100%"
            >
              <el-table-column prop="date" label="日期" width="90" align="center" />
              <el-table-column label="预测销量" width="110" align="center">
                <template #default="{ row }"><span class="num">{{ row.value }}</span></template>
              </el-table-column>
              <el-table-column label="调整系数" width="130" align="center">
                <template #default="{ row }">
                  <span class="factor" :class="row.factor > 1 ? 'factor-up' : 'factor-down'">
                    {{ row.factor > 1 ? '▲' : '▼' }} × {{ row.factor }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="调整说明" min-width="200">
                <template #default="{ row }">
                  <el-tag v-if="row.note" size="small" effect="light" type="warning">{{ row.note }}</el-tag>
                  <span v-else class="muted">—</span>
                </template>
              </el-table-column>
            </el-table>
          </div>
          <p v-else class="adj-empty">未来 {{ horizon }} 天暂无节假日/天气冲击，按历史基准预测。</p>
        </div>
      </el-tab-pane>

      <el-tab-pane label="候选模型评分" name="models">
        <div class="pane-body">
          <p class="adj-hint">越小的 MAPE 越准；带「采用」标签的模型即当前预测所用。</p>
          <div class="table-grow">
            <el-table :data="metrics.candidates || []" size="small" border max-height="100%">
              <el-table-column prop="model" label="模型" min-width="170">
                <template #default="{ row }">
                  <el-tag v-if="row.model === metrics.model" type="success" size="small">采用</el-tag>
                  <span style="margin-left: 6px">{{ row.model }}</span>
                </template>
              </el-table-column>
              <el-table-column label="MAPE" width="90" align="center">
                <template #default="{ row }">{{ row.mape }}%</template>
              </el-table-column>
              <el-table-column prop="mae" label="MAE" width="80" align="center" />
              <el-table-column prop="rmse" label="RMSE" width="80" align="center" />
            </el-table>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane label="智能补货建议" name="replenish">
        <div class="pane-body">
          <p class="adj-hint">未来需求 + 安全库存 − 当前库存，紧急度高的建议优先补货。</p>
          <div class="table-grow">
            <el-table :data="replenishment" size="small" border max-height="100%">
              <el-table-column label="商品" min-width="220">
                <template #default="{ row }">
                  <img v-if="isImageRef(row.productImage)" :src="row.productImage" class="prod-img" alt="" />
                  <span v-else class="emoji">{{ row.productImage || '📦' }}</span
                  >{{ row.productName }}
                </template>
              </el-table-column>
              <el-table-column prop="stock" label="库存" width="70" align="center" />
              <el-table-column label="日均" width="70" align="center">
                <template #default="{ row }">{{ row.avgDaily }}</template>
              </el-table-column>
              <el-table-column label="预计可售" width="95" align="center">
                <template #default="{ row }">{{ row.daysToStockout }} 天</template>
              </el-table-column>
              <el-table-column label="建议补货" width="95" align="center">
                <template #default="{ row }">
                  <b class="replenish">{{ row.suggestReplenish }}</b>
                </template>
              </el-table-column>
              <el-table-column label="紧急度" width="90" align="center">
                <template #default="{ row }">
                  <el-tag :type="urgencyType(row.urgency)" size="small">{{ urgencyText(row.urgency) }}</el-tag>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { computed, ref, reactive, onMounted, nextTick, onBeforeUnmount } from 'vue'
import { initBrandChart } from '@/utils/echartsTheme'
import { salesForecast } from '@/api/salesForecast'
import { isImageRef } from '@/utils/productImage'
import { STATUS } from '@/utils/brandPalette'

const horizon = ref(7)
// 分析表页签：外生因子 / 候选模型 / 补货建议，默认展示外生因子
const fcTab = ref('adjust')
const chartRef = ref(null)
let chart = null

const metrics = reactive({
  model: '',
  mape: null,
  mae: null,
  rmse: null,
  avgDaily: null,
  historyDays: 0,
  candidates: []
})
const replenishment = ref([])

// 外生因子（论文 4.1）：逐日节假日/天气调整
const forecastDates = ref([])
const forecastValues = ref([])
const adjustFactors = ref([])
const adjustNotes = ref([])
const weatherEnabled = ref(false)

const adjustRows = computed(() =>
  forecastDates.value.map((date, i) => ({
    date,
    value: forecastValues.value[i],
    factor: adjustFactors.value[i],
    note: adjustNotes.value[i]
  }))
)
const hasAdjust = computed(() => adjustRows.value.some((r) => r.factor != 1 || r.note))
const adjustCount = computed(() => adjustRows.value.filter((r) => r.factor != 1 || r.note).length)

const urgencyTextMap = { HIGH: '紧急', MEDIUM: '关注', LOW: '正常' }
const urgencyTypeMap = { HIGH: 'danger', MEDIUM: 'warning', LOW: 'info' }
function urgencyText(u) {
  return urgencyTextMap[u] || u
}
function urgencyType(u) {
  return urgencyTypeMap[u] || 'info'
}

async function load() {
  const res = await salesForecast({ days: horizon.value, historyDays: 60 })
  const d = res.data
  Object.assign(metrics, d.metrics || {})
  replenishment.value = d.replenishment || []
  forecastDates.value = d.forecastDates || []
  forecastValues.value = d.forecastValues || []
  adjustFactors.value = d.adjustFactors || []
  adjustNotes.value = d.adjustNotes || []
  weatherEnabled.value = !!d.weatherEnabled
  await nextTick()
  renderChart(d)
}

function renderChart(d) {
  const histLen = d.historyValues.length
  const fcLen = d.forecastValues.length
  const xData = [...d.historyDates, ...d.forecastDates]

  const histSeries = [...d.historyValues, ...Array(fcLen).fill(null)]
  const fcSeries = [...Array(histLen - 1).fill(null), d.historyValues[histLen - 1], ...d.forecastValues]
  const bandBase = [...Array(histLen).fill(null), ...d.lowerBounds]
  const bandDiff = [
    ...Array(histLen).fill(null),
    ...d.upperBounds.map((u, i) => Math.max(0, u - d.lowerBounds[i]))
  ]

  if (!chart) chart = initBrandChart(chartRef.value)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['历史销量', '预测销量'] },
    grid: { left: 50, right: 30, top: 40, bottom: 50 },
    xAxis: { type: 'category', data: xData, boundaryGap: false },
    yAxis: { type: 'value', name: '销量(件)' },
    series: [
      {
        name: '置信下界',
        type: 'line',
        data: bandBase,
        stack: 'band',
        symbol: 'none',
        lineStyle: { opacity: 0 },
        areaStyle: { opacity: 0 },
        silent: true,
        tooltip: { show: false }
      },
      {
        name: '置信区间',
        type: 'line',
        data: bandDiff,
        stack: 'band',
        symbol: 'none',
        lineStyle: { opacity: 0 },
        areaStyle: { color: 'rgba(217,119,6,0.14)' },
        silent: true,
        tooltip: { show: false }
      },
      {
        name: '历史销量',
        type: 'line',
        data: histSeries,
        smooth: true,
        symbol: 'circle',
        symbolSize: 5,
        itemStyle: { color: STATUS.success },
        lineStyle: { width: 2.5 }
      },
      {
        name: '预测销量',
        type: 'line',
        data: fcSeries,
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        itemStyle: { color: STATUS.warning },
        lineStyle: { width: 2.5, type: 'dashed' }
      }
    ]
  })
}

function onResize() {
  chart && chart.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', onResize)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  chart && chart.dispose()
})
</script>

<style scoped>
/* 整页撑满主内容区：图表卡自然高，页签区吃掉剩余高度，表内滚动。
   用 min-height 而非 height：内容超出容器（如低矮视口）时允许撑开、
   由 console-main 滚动，避免页签区被压缩到 0 高导致点击无反应。 */
.merchant-forecast {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}
.fc-chart-card {
  flex: none;
}
.fc-tabs {
  flex: 1;
  min-height: 340px;
  display: flex;
  flex-direction: column;
  margin-top: 16px;
}
.fc-tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
  flex: none;
}
.fc-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
}
.fc-tabs :deep(.el-tab-pane) {
  height: 100%;
}
.fc-tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.pane-body {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 10px;
}
.pane-body > * {
  flex: none;
}
.pane-body > .table-grow {
  flex: 1;
  min-height: 0;
}
.forecast-chart {
  width: 100%;
  height: 260px;
}
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.hint {
  color: var(--text-4);
  font-size: 12px;
  margin-top: 8px;
}
.kpi-label {
  color: var(--text-4);
  font-size: var(--fs-sm);
}
.kpi-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--brand-green);
  margin-top: 4px;
}
.kpi-value.model {
  font-size: 17px;
  color: var(--brand-accent-text);
}
.kpi-value.small {
  font-size: var(--fs-lg);
}
.emoji {
  margin-right: 6px;
}

.prod-img {
  width: 36px;
  height: 36px;
  object-fit: contain;
  border-radius: 4px;
  margin-right: 6px;
  display: block;
}
.replenish {
  color: var(--brand-price);
}

.adj-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.adj-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--text-1);
}
.adj-hint {
  margin: 0 0 4px;
  color: var(--text-4);
  font-size: 12px;
  line-height: 1.7;
}
.adj-empty {
  margin: 4px 0 0;
  color: var(--text-4);
  font-size: var(--fs-sm);
}
.num {
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--text-1);
}
.factor {
  font-variant-numeric: tabular-nums;
  font-weight: 700;
  font-size: var(--fs-sm);
}
.factor-up {
  color: var(--brand-price);
}
.factor-down {
  color: var(--brand-green);
}
.muted {
  color: var(--text-4);
}
</style>
