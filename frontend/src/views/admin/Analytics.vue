<template>
  <div class="admin-analytics">
    <!-- 页签分层：销售分析（图表 + TOP10）/ 经营排行（三张榜单），避免五块内容纵向堆叠整页下拉 -->
    <el-tabs v-model="anTab" class="an-tabs">
      <el-tab-pane label="销售分析" name="sales">
        <div class="an-pane">
          <el-row :gutter="16" class="an-charts-row">
            <!-- 分类销售占比（饼图） -->
            <el-col :span="10">
              <el-card shadow="never" header="分类销售占比（4 表关联）">
                <div ref="pieRef" class="chart-box"></div>
              </el-card>
            </el-col>
            <!-- 近 7 日趋势（折线） -->
            <el-col :span="14">
              <el-card shadow="never" header="近 7 日平台销售趋势（按日聚合）">
                <div ref="trendRef" class="chart-box"></div>
              </el-card>
            </el-col>
          </el-row>

          <!-- 复购率对比（会员 vs 普通）：把复购留存差异变成可感知指标 -->
          <el-card v-if="repurchase" shadow="never" class="rp-compare-card">
            <template #header>
              <div class="rp-head">
                <span>复购率对比（近 {{ repurchase.windowDays }} 天，会员 vs 普通用户）</span>
              </div>
            </template>
            <div class="rp-compare">
              <div class="rp-cell">
                <div class="rp-bar-wrap">
                  <div class="rp-bar member" :style="{ width: rpBarW(repurchase.memberMonthlyRepurchase) }"></div>
                </div>
                <div class="rp-num">
                  会员 <b>{{ repurchase.memberMonthlyRepurchase }}</b> 次/月
                  <span class="rp-people">（{{ repurchase.memberUsers }} 人）</span>
                </div>
                <div class="rp-rate" v-if="repurchase.memberUsers">
                  复购率 <b>{{ repurchase.memberRepurchaseRate }}%</b>
                  <span class="rp-people">（{{ repurchase.memberRepeatBuyers }}/{{ repurchase.memberUsers }} 人）</span>
                </div>
              </div>
              <div class="rp-cell">
                <div class="rp-bar-wrap">
                  <div class="rp-bar normal" :style="{ width: rpBarW(repurchase.normalMonthlyRepurchase) }"></div>
                </div>
                <div class="rp-num">
                  普通 <b>{{ repurchase.normalMonthlyRepurchase }}</b> 次/月
                  <span class="rp-people">（{{ repurchase.normalUsers }} 人）</span>
                </div>
                <div class="rp-rate" v-if="repurchase.normalUsers">
                  复购率 <b>{{ repurchase.normalRepurchaseRate }}%</b>
                  <span class="rp-people">（{{ repurchase.normalRepeatBuyers }}/{{ repurchase.normalUsers }} 人）</span>
                </div>
              </div>
              <div class="rp-ratio" v-if="repurchase.ratio">
                会员复购 ≈ 普通用户的 <b>{{ repurchase.ratio }}</b> 倍
              </div>
            </div>
          </el-card>

          <!-- P1-3 全站转化率漏斗（访问→加购→下单）：运营决策从看 GMV 升级到看漏斗 -->
          <el-card v-if="convFunnel" shadow="never" class="rp-compare-card">
            <template #header>
              <div class="rp-head">
                <span>转化率漏斗（访问 → 加购 → 下单）</span>
              </div>
            </template>
            <div class="conv-funnel">
              <div v-for="(s, i) in convSteps" :key="s.label" class="conv-step">
                <div class="conv-num"><b>{{ s.value }}</b><span> 人</span></div>
                <div class="conv-label">{{ s.label }}</div>
                <div class="conv-rate">
                  <template v-if="s.rate != null">{{ s.rate }}%</template>
                  <template v-else-if="i > 0">样本不足</template>
                  <template v-else>&nbsp;</template>
                </div>
              </div>
            </div>
          </el-card>

          <!-- 商品销量排行（五表关联）：吃掉剩余高度，表内滚动 -->
          <el-card shadow="never" class="an-grow-card" header="商品销量排行 TOP10">
            <div class="table-grow">
              <el-table
                :data="data.productRank"
                size="small"
                border
                stripe
                max-height="100%"
                empty-text="所选范围内没有商品成交：可放宽日期范围或清空店铺 / 分类筛选后重试"
              >
                <el-table-column type="index" label="#" width="55" align="center" />
                <el-table-column label="商品" min-width="220">
                  <template #default="{ row }">
                    <span class="prod-name">{{ row.productName }}</span>
                  </template>
                </el-table-column>
                <el-table-column prop="categoryName" label="分类" width="120" />
                <el-table-column prop="merchantName" label="店铺" width="160" />
                <el-table-column label="销量(件)" width="110" align="right">
                  <template #default="{ row }">
                    <b class="qty">{{ row.soldQty }}</b>
                  </template>
                </el-table-column>
                <el-table-column label="销售额(元)" width="130" align="right">
                  <template #default="{ row }">
                    <span class="money">¥{{ formatMoney(row.salesAmount) }}</span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </el-card>
        </div>
      </el-tab-pane>

      <el-tab-pane label="经营排行" name="rank">
        <div class="an-pane">
          <el-row :gutter="16">
            <!-- 商家经营排行 -->
            <el-col :span="12">
              <el-card shadow="never" header="商家经营排行（merchant LEFT JOIN order + 子查询）">
                <el-table
                  :data="data.merchantRank"
                  size="small"
                  border
                  stripe
                  max-height="220"
                  empty-text="所选范围内没有店铺成交：可放宽日期范围后重试"
                >
                  <el-table-column type="index" label="#" width="50" align="center" />
                  <el-table-column prop="shopName" label="店铺" min-width="140" />
                  <el-table-column prop="orderCount" label="订单" width="80" align="center" />
                  <el-table-column prop="productCount" label="商品" width="80" align="center" />
                  <el-table-column label="销售额" width="110" align="right">
                    <template #default="{ row }">
                      <span class="money">¥{{ formatMoney(row.salesAmount) }}</span>
                    </template>
                  </el-table-column>
                </el-table>
              </el-card>
            </el-col>
            <!-- 用户消费排行 -->
            <el-col :span="12">
              <el-card shadow="never" header="用户消费排行">
                <el-table
                  :data="data.userRank"
                  size="small"
                  border
                  stripe
                  max-height="220"
                  empty-text="所选范围内没有用户成交：可放宽日期范围后重试"
                >
                  <el-table-column type="index" label="#" width="50" align="center" />
                  <el-table-column label="用户" min-width="140">
                    <template #default="{ row }">
                      {{ row.nickname || row.username }}<span class="sub">({{ row.username }})</span>
                    </template>
                  </el-table-column>
                  <el-table-column prop="orderCount" label="订单" width="80" align="center" />
                  <el-table-column label="客单价" width="100" align="right">
                    <template #default="{ row }">¥{{ formatMoney(row.avgAmount) }}</template>
                  </el-table-column>
                  <el-table-column label="累计消费" width="110" align="right">
                    <template #default="{ row }">
                      <span class="money">¥{{ formatMoney(row.totalAmount) }}</span>
                    </template>
                  </el-table-column>
                </el-table>
              </el-card>
            </el-col>
          </el-row>

          <!-- 商品评价统计 -->
          <el-card
            shadow="never"
            class="an-grow-card"
            header="商品口碑榜（product LEFT JOIN review · CASE WHEN 统计好评）"
          >
            <div class="table-grow">
              <el-table
                :data="data.reviewStat"
                size="small"
                border
                stripe
                max-height="100%"
                empty-text="所选范围内没有评价数据：可放宽日期范围后重试"
              >
                <el-table-column type="index" label="#" width="55" align="center" />
                <el-table-column prop="productName" label="商品" min-width="240" />
                <el-table-column prop="reviewCount" label="评价数" width="100" align="center" />
                <el-table-column label="平均评分" width="170">
                  <template #default="{ row }">
                    <el-rate :model-value="Number(row.avgRating)" disabled size="small" />
                    <span class="rate-num">{{ row.avgRating }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="好评数(≥4星)" width="130" align="center">
                  <template #default="{ row }">
                    <span class="good">{{ row.goodCount }} / {{ row.reviewCount }}</span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </el-card>
        </div>
      </el-tab-pane>

      <!-- P1-6 推荐效果归因：曝光 → 点击 → 成交 → GMV 占比 -->
      <el-tab-pane label="推荐效果" name="rec">
        <div class="an-pane">
          <el-row :gutter="16" class="funnel-row">
            <el-col :xs="12" :sm="8" :md="4" v-for="m in funnelMetrics" :key="m.label">
              <el-card shadow="never" class="funnel-card">
                <div class="fm-label">{{ m.label }}</div>
                <div class="fm-value">{{ m.value }}</div>
                <div class="fm-hint">{{ m.hint }}</div>
              </el-card>
            </el-col>
          </el-row>

          <el-card shadow="never" class="an-grow-card" header="按推荐位归因（点击后 7 天内支付且订单含该商品）">
            <div class="table-grow">
              <el-table
                :data="funnel.sources"
                size="small"
                border
                stripe
                max-height="100%"
                empty-text="所选范围内没有来源数据：可放宽日期范围或清空渠道筛选后重试"
              >
                <el-table-column prop="source" label="推荐位" min-width="160">
                  <template #default="{ row }">{{ sourceName(row.source) }}</template>
                </el-table-column>
                <el-table-column prop="exposures" label="曝光" width="90" align="right" />
                <el-table-column prop="clicks" label="点击" width="90" align="right" />
                <el-table-column label="点击率" width="100" align="right">
                  <template #default="{ row }">{{ row.ctr }}%</template>
                </el-table-column>
                <el-table-column prop="orders" label="成交订单" width="100" align="right" />
                <el-table-column label="推荐 GMV" width="130" align="right">
                  <template #default="{ row }">
                    <span class="money">¥{{ formatMoney(row.gmv) }}</span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
            <el-alert
              v-if="funnel.note"
              type="info"
              :closable="false"
              show-icon
              :title="funnel.note"
              style="margin-top: 12px"
            />
          </el-card>
        </div>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { initBrandChart } from '@/utils/echartsTheme'
import { adminAnalytics, adminRepurchaseCompare, adminConversionFunnel } from '@/api/admin'
import { adminRecommendFunnel } from '@/api/growth'
import { STATUS } from '@/utils/brandPalette'
import { WHITE } from '@/utils/brandPalette'

const escHtml = (s) =>
  String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c])

const data = reactive({
  productRank: [],
  categorySales: [],
  merchantRank: [],
  userRank: [],
  dailyTrend: [],
  reviewStat: []
})

const pieRef = ref(null)
const trendRef = ref(null)
// 页签：销售分析（默认，图表在此页签内初始化）/ 经营排行 / 推荐效果
const anTab = ref('sales')
let pieChart = null
let trendChart = null

/* ===== P1-6 推荐归因漏斗 ===== */
const funnel = reactive({
  days: 30, exposures: 0, clicks: 0, ctr: 0, convertedOrders: 0,
  conversionRate: 0, recommendGmv: 0, totalGmv: 0, gmvShare: 0, sources: [], note: ''
})

const SOURCE_LABEL = {
  'rec:home': '首页猜你喜欢',
  'rec:detail': '详情页相似推荐',
  'rec:cart': '购物车搭配购',
  'rec:repurchase': '补货提醒'
}
function sourceName(s) {
  return SOURCE_LABEL[s] || s
}

const funnelMetrics = computed(() => [
  { label: '曝光量', value: funnel.exposures, hint: `近 ${funnel.days} 天推荐位展示` },
  { label: '点击量', value: funnel.clicks, hint: '用户主动点击推荐商品' },
  { label: '点击率', value: `${funnel.ctr}%`, hint: '点击 / 曝光' },
  { label: '成交订单', value: funnel.convertedOrders, hint: `点击转化率 ${funnel.conversionRate}%` },
  { label: '推荐 GMV', value: `¥${formatMoney(funnel.recommendGmv)}`, hint: '归因到推荐位的成交额' },
  { label: 'GMV 占比', value: `${funnel.gmvShare}%`, hint: `平台总 GMV ¥${formatMoney(funnel.totalGmv)}` }
])

async function loadFunnel() {
  try {
    const res = await adminRecommendFunnel(30)
    Object.assign(funnel, res.data || {})
  } catch (e) {
    /* 看板为旁路数据，失败不阻塞主分析页 */
  }
}

function formatMoney(v) {
  if (v == null) return '0.00'
  return Number(v).toFixed(2)
}

async function load() {
  const res = await adminAnalytics()
  Object.assign(data, res.data)
  await nextTick()
  renderPie()
  renderTrend()
}

function renderPie() {
  if (!pieRef.value || !data.categorySales.length) return
  pieChart = pieChart || initBrandChart(pieRef.value)
  pieChart.setOption({
    tooltip: {
      trigger: 'item',
      // p.name 来自品类名，进入 HTML tooltip 前必须转义，避免被注入标签
      formatter: (p) => `${escHtml(p.name)}<br/>销售额：¥${Number(p.value).toFixed(2)}（${p.percent}%）`
    },
    legend: { bottom: 0, icon: 'circle' },
    series: [
      {
        type: 'pie',
        radius: ['42%', '68%'],
        center: ['50%', '45%'],
        avoidLabelOverlap: true,
        itemStyle: { borderRadius: 6, borderColor: WHITE, borderWidth: 2 },
        label: { formatter: '{b}\n{d}%', fontSize: 12 },
        data: data.categorySales.map((c) => ({ name: c.categoryName, value: Number(c.salesAmount) }))
      }
    ]
  })
}

function renderTrend() {
  if (!trendRef.value || !data.dailyTrend.length) return
  trendChart = trendChart || initBrandChart(trendRef.value)
  trendChart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['销售额(元)', '订单数'], top: 0 },
    grid: { left: 50, right: 50, top: 40, bottom: 30 },
    xAxis: {
      type: 'category',
      data: data.dailyTrend.map((d) => String(d.statDate).slice(5))
    },
    yAxis: [
      { type: 'value', name: '销售额', axisLabel: { formatter: '{value}' } },
      { type: 'value', name: '订单数', minInterval: 1 }
    ],
    series: [
      {
        name: '销售额(元)',
        type: 'line',
        smooth: true,
        areaStyle: { opacity: 0.12 },
        itemStyle: { color: STATUS.danger },
        data: data.dailyTrend.map((d) => Number(d.salesAmount))
      },
      {
        name: '订单数',
        type: 'bar',
        yAxisIndex: 1,
        barWidth: 18,
        itemStyle: { color: STATUS.warning, borderRadius: [4, 4, 0, 0] },
        data: data.dailyTrend.map((d) => Number(d.orderCount))
      }
    ]
  })
}

function onResize() {
  pieChart && pieChart.resize()
  trendChart && trendChart.resize()
}

/* ---- 复购率对比（会员 vs 普通，复购留存抓手显性化 6c） ---- */
const repurchase = ref(null)

/* ---- P1-3 全站转化率漏斗（访问→加购→下单，含样本量披露） ---- */
const convFunnel = ref(null)

async function loadConvFunnel() {
  try {
    const res = await adminConversionFunnel(30)
    convFunnel.value = res.data || null
  } catch (e) {
    convFunnel.value = null
  }
}

const convSteps = computed(() => {
  const f = convFunnel.value
  if (!f) return []
  return [
    { label: '访问', value: f.viewUsers, rate: null },
    { label: '加购', value: f.cartUsers, rate: f.viewToCartRate },
    { label: '下单', value: f.orderUsers, rate: f.viewToOrderRate }
  ]
})

async function loadRepurchase() {
  try {
    const res = await adminRepurchaseCompare(90)
    repurchase.value = res.data || null
  } catch (e) {
    repurchase.value = null
  }
}

function rpBarW(v) {
  const max = Math.max(
    Number(repurchase.value?.memberMonthlyRepurchase) || 0,
    Number(repurchase.value?.normalMonthlyRepurchase) || 0,
    1
  )
  return Math.max(4, Math.round(((Number(v) || 0) / max) * 100)) + '%'
}

onMounted(async () => {
  await load()
  loadFunnel()
  loadRepurchase()
  loadConvFunnel()
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  if (pieChart) pieChart.dispose()
  if (trendChart) trendChart.dispose()
})
</script>

<style scoped>
/* 复购率对比卡（6c） */
.rp-compare-card {
  margin-bottom: 14px;
}
/* P1-3 转化率漏斗 */
.conv-funnel {
  display: flex;
  align-items: stretch;
  gap: 0;
}
.conv-step {
  flex: 1;
  text-align: center;
  padding: 8px 0;
  border-right: 1px dashed var(--border-2);
}
.conv-step:last-child {
  border-right: none;
}
.conv-num b {
  font-size: 22px;
}
.conv-num span {
  color: var(--text-3);
  font-size: 12px;
}
.conv-label {
  margin-top: 2px;
  font-size: 13px;
}
.conv-rate {
  margin-top: 4px;
  font-size: 12px;
  color: var(--brand-green);
}
.rp-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.rp-rate {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-2);
}
.rp-rate b {
  color: var(--brand-green);
  font-size: 14px;
}
.rp-compare {
  display: flex;
  align-items: center;
  gap: 20px;
  flex-wrap: wrap;
}
.rp-cell {
  flex: 1;
  min-width: 220px;
}
.rp-bar-wrap {
  height: 14px;
  background: var(--bg-muted);
  border-radius: 999px;
  overflow: hidden;
  margin-bottom: 6px;
}
.rp-bar {
  height: 100%;
  border-radius: 999px;
}
.rp-bar.member {
  background: var(--brand-green, #16a34a);
}
.rp-bar.normal {
  background: var(--text-3, #9ca3af);
}
.rp-num {
  font-size: 13px;
  color: var(--text-2);
}
.rp-num b {
  font-size: 17px;
  color: var(--text-1);
}
.rp-people {
  font-size: 12px;
  color: var(--text-3);
}
.rp-ratio {
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
}
.rp-ratio b {
  color: var(--brand-green-deep, #15803d);
  font-size: 17px;
}
/* 整页撑满主内容区：图表行自然高，TOP10/口碑榜吃掉剩余高度，表内滚动 */
.admin-analytics {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}
.an-tabs {
  flex: 1;
  min-height: 340px;
  display: flex;
  flex-direction: column;
}
.an-tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
  flex: none;
}
.an-tabs :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
}
.an-tabs :deep(.el-tab-pane) {
  height: 100%;
}
.an-pane {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 14px;
}
.an-pane > * {
  flex: none;
}
.an-charts-row {
  flex: none;
}
.an-pane > .an-grow-card {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.an-grow-card :deep(.el-card__body) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.an-grow-card .table-grow {
  flex: 1;
  min-height: 0;
}
.chart-box {
  height: 260px;
  width: 100%;
}

.prod-name {
  font-weight: 500;
}

.qty {
  color: var(--brand-price);
}

.money {
  color: var(--brand-price);
  font-weight: 600;
}

.sub {
  color: var(--text-4);
  font-size: var(--fs-xs);
}

.rate-num {
  margin-left: 6px;
  font-size: 12px;
  color: var(--text-4);
}

.good {
  color: var(--brand-green);
  font-weight: 600;
}

/* ===== P1-6 推荐归因漏斗 ===== */
.funnel-row {
  margin-bottom: 4px;
}

.funnel-card {
  margin-bottom: 16px;
  text-align: center;
  border-radius: var(--radius-md);
}

.fm-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.fm-value {
  margin-top: 6px;
  font-size: var(--fs-xl);
  font-weight: 600;
  color: var(--text-1);
}

.fm-hint {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
</style>
