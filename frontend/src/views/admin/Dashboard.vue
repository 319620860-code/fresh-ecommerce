<template>
  <div class="admin-dashboard">
    <el-alert
      v-if="loadFailed"
      type="error"
      show-icon
      :closable="false"
      title="平台数据加载失败"
      style="margin-bottom: 16px"
    >
      <div class="load-error">
        <span>未能获取平台概览数据，可能是网络波动或服务繁忙。</span>
        <el-button size="small" :loading="overviewLoading" @click="loadOverview">重新加载</el-button>
      </div>
    </el-alert>

    <!-- 一、今天生意怎么样 -->
    <section class="biz-section">
      <header class="section-head">
        <span class="section-no">01</span>
        <h2 class="section-title">今天生意怎么样</h2>
        <span class="section-desc">按支付时间归属今日；净额口径由后端扣退款与平台赔付</span>
      </header>
      <div class="metric-grid">
        <div class="metric-card">
          <div class="label">今日销售额（元）</div>
          <div class="value money tabular-nums">{{ formatMoney(ov.todaySales) }}</div>
          <div class="sub">毛额 · 今日订单 {{ ov.todayOrders || 0 }} 单</div>
        </div>
        <div class="metric-card">
          <div class="label">净销售额（元）</div>
          <div class="value money tabular-nums">{{ formatMoney(ov.todayNetSales) }}</div>
          <div class="sub">实付 − 部分退款 − 平台赔付</div>
        </div>
        <div class="metric-card">
          <div class="label">今日订单</div>
          <div class="value tabular-nums">{{ ov.todayOrders || 0 }}<span class="unit">单</span></div>
          <div class="sub">按支付时间归属，与商家看板同口径</div>
        </div>
        <div class="metric-card">
          <div class="label">
            客单价（元）
            <el-tooltip placement="top">
              <span class="q-mark">?</span>
              <template #content>
                今日净销售额 ÷ 今日有效支付订单数（排除取消与未支付，按支付时间归属今日）；分母为 0 时显示「—」
              </template>
            </el-tooltip>
          </div>
          <div class="value money tabular-nums">{{ formatMoney(ov.todayAvgOrderValue) }}</div>
          <div class="sub">今日有效支付 {{ numOrDash(ov.todayPaidOrders) }} 单</div>
        </div>
        <div class="metric-card">
          <div class="label">复购率</div>
          <div class="value tabular-nums">{{ pct(biz.memberRepurchaseRate) }}</div>
          <div class="sub">
            会员近 {{ biz.windowDays }} 天；普通用户 {{ pct(biz.normalRepurchaseRate) }}
          </div>
        </div>
      </div>
    </section>

    <!-- 二、货还行吗（生鲜经营核心，视觉权重最高） -->
    <section class="biz-section goods-section">
      <header class="section-head">
        <span class="section-no">02</span>
        <h2 class="section-title">货还行吗</h2>
        <span class="section-desc">临期、缺货、呆滞与损耗——直接决定毛利的一组指标</span>
      </header>
      <div class="metric-grid goods-grid">
        <div class="metric-card">
          <div class="label">临期批次预警</div>
          <div class="value tabular-nums">{{ numOrDash(goods.expiring) }}<span class="unit">条</span></div>
          <div class="sub">待处理临期（EXPIRING）预警</div>
        </div>
        <div class="metric-card">
          <div class="label">
            临期货值（元）
            <el-tooltip placement="top">
              <span class="q-mark">?</span>
              <template #content>
                可售（未过期）且 3 天内到期批次的可用量 × 采购单价之和，与商家端临期提醒同口径
              </template>
            </el-tooltip>
          </div>
          <div class="value money tabular-nums">{{ formatMoney(ov.nearExpiryValue) }}</div>
          <div class="sub">D-3 临期批次的可用量 × 采购单价</div>
        </div>
        <div class="metric-card">
          <div class="label">缺货 SKU</div>
          <div class="value tabular-nums">{{ numOrDash(goods.lowStock) }}<span class="unit">个</span></div>
          <div class="sub">待处理低库存（LOW_STOCK）预警</div>
        </div>
        <div class="metric-card">
          <div class="label">
            呆滞库存
            <el-tooltip placement="top">
              <span class="q-mark">?</span>
              <template #content>
                库存 &gt; 0 且近 30 天没有任何销售出库流水的商品数；货值 = 这些商品的库存 × 成本价
              </template>
            </el-tooltip>
          </div>
          <div class="value tabular-nums">{{ numOrDash(ov.slowMovingSkuCount) }}<span class="unit">个</span></div>
          <div class="sub">货值 {{ formatMoney(ov.slowMovingStockValue) }} 元</div>
        </div>
        <div class="metric-card">
          <div class="label">
            当前损耗率
            <el-tooltip placement="top">
              <span class="q-mark">?</span>
              <template #content>
                近 30 天过期/报废流水的成本金额 ÷ 同期采购入库流水的成本金额；采购金额为 0 时显示「—」
              </template>
            </el-tooltip>
          </div>
          <div class="value tabular-nums">{{ pct(ov.lossRate) }}</div>
          <div class="sub">
            损耗 {{ formatMoney(ov.lossAmount) }} / 采购 {{ formatMoney(ov.purchaseAmount) }} 元
          </div>
        </div>
      </div>
    </section>

    <!-- 三、送得出去吗（支撑能力，权重最低） -->
    <section class="biz-section">
      <header class="section-head">
        <span class="section-no">03</span>
        <h2 class="section-title">送得出去吗</h2>
        <span class="section-desc">履约是支撑能力：只看是否守住承诺，不做经营主指标</span>
      </header>
      <div class="metric-grid fulfill-grid">
        <div class="metric-card small">
          <div class="label">准时率</div>
          <div class="value tabular-nums">{{ pct(fulfill.onTimeRate) }}</div>
          <div class="sub">近 {{ fulfill.windowDays }} 天 · 有预计送达时间的订单</div>
        </div>
        <div class="metric-card small">
          <div class="label">超时单量</div>
          <div class="value tabular-nums">{{ numOrDash(fulfill.lateOrders) }}<span class="unit">单</span></div>
          <div class="sub">迟到送达订单</div>
        </div>
        <div class="metric-card small unknown">
          <div class="label">运力缺口</div>
          <div class="value">{{ numOrDash(fulfill.capacityGap) }}<span class="unit">单</span></div>
          <div class="sub">承诺半小时达但当前无可派运力</div>
        </div>
      </div>
    </section>

    <!-- 四、现在该我处理什么 -->
    <section class="biz-section">
      <header class="section-head">
        <span class="section-no">04</span>
        <h2 class="section-title">现在该我处理什么</h2>
        <span class="section-desc">点卡片直达对应页面，并带上默认筛选条件</span>
      </header>
      <div class="todo-grid">
        <div class="todo-item" @click="go('/admin/merchants', { auditStatus: 'PENDING' })">
          <div class="todo-label">待审核商家</div>
          <div class="todo-value">{{ numOrDash(ov.pendingMerchants) }}<span class="unit">家</span></div>
          <div class="todo-desc">入驻审核待处理 <span class="todo-arrow">→</span></div>
        </div>
        <div class="todo-item" @click="go('/admin/interventions', { status: 'ACTIVE' })">
          <div class="todo-label">待处理售后</div>
          <div class="todo-value">{{ numOrDash(todo.afterSale) }}<span class="unit">单</span></div>
          <div class="todo-desc">平台介入工单处理中 <span class="todo-arrow">→</span></div>
        </div>
        <div class="todo-item" @click="go('/admin/risk-events', { decision: 'REVIEW' })">
          <div class="todo-label">待复核风控</div>
          <div class="todo-value">{{ numOrDash(todo.riskReview) }}<span class="unit">条</span></div>
          <div class="todo-desc">近 7 天判为 REVIEW <span class="todo-arrow">→</span></div>
        </div>
        <div class="todo-item" @click="go('/admin/stock-alerts', { status: 'PENDING' })">
          <div class="todo-label">库存预警</div>
          <div class="todo-value">{{ numOrDash(goods.alertTotal) }}<span class="unit">条</span></div>
          <div class="todo-desc">待处理库存/临期预警 <span class="todo-arrow">→</span></div>
        </div>
        <div class="todo-item" @click="go('/admin/orders', { status: 'PAID' })">
          <div class="todo-label">待发货</div>
          <div class="todo-value">{{ numOrDash(ov.pendingShipment) }}<span class="unit">单</span></div>
          <div class="todo-desc">平台订单状态 = 已支付（PAID） <span class="todo-arrow">→</span></div>
        </div>
      </div>
    </section>

    <el-card shadow="never" style="margin-top: 16px" header="运维操作">
      <div class="ops-grid">
        <div class="ops-item">
          <div class="ops-title">到期批次报废</div>
          <div class="ops-desc">
            定时任务每 5 分钟自动执行：把已过期且仍有可用量的批次清零并记 EXPIRE 流水（幂等）
          </div>
          <el-button type="danger" plain :loading="scanningExpiry" @click="runExpiryScan">
            立即执行
          </el-button>
        </div>
        <div class="ops-item">
          <div class="ops-title">冷链探针采样</div>
          <div class="ops-desc">
            定时任务每 5 分钟自动执行：给冷链商品补仓内温度、为在途冷链订单按运单补采样
          </div>
          <el-button type="primary" plain :loading="samplingCold" @click="runColdChainSample">
            立即采样
          </el-button>
        </div>
        <div class="ops-item">
          <div class="ops-title">复购提醒</div>
          <div class="ops-desc">
            定时任务每日执行：按用户最常买品类距上次支付 7–60 天推一条补货提醒
          </div>
          <el-button type="warning" plain :loading="reminding" @click="runRepurchaseReminder">
            立即触达
          </el-button>
        </div>
        <div class="ops-item">
          <div class="ops-title">待支付超时取消</div>
          <div class="ops-desc">
            定时任务每 60 秒自动执行：取消超过 30 分钟未支付的订单并回补库存、券、积分与活动名额
          </div>
          <el-button type="danger" plain :loading="scanningTimeout" @click="runOrderTimeoutScan">
            立即执行
          </el-button>
        </div>
        <div class="ops-item">
          <div class="ops-title">支付宝支付对账</div>
          <div class="ops-desc">
            每 60 秒自动执行：对待支付的支付宝单逐笔查网关，已支付即入账。线上收不到异步通知时，
            这一路兜住「用户付完直接关页面」的钱货不一致
          </div>
          <el-button type="primary" plain :loading="reconciling" @click="runPaymentReconcile">
            立即对账
          </el-button>
        </div>
      </div>
    </el-card>

  </div>
</template>

<script setup>
import { reactive, ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminOverview,
  adminRepurchaseCompare,
  adminFulfillmentSla,
  adminPlatformTickets,
  adminScanExpiryWriteOff,
  adminSampleColdChain,
  adminRunRepurchaseReminder,
  adminScanOrderTimeout,
  adminScanPaymentReconcile,
  adminRiskEventStats
} from '@/api/admin'
import { adminCapacityRisks } from '@/api/capacityRisk'
import { stockAlertPage } from '@/api/stockAlert'

const router = useRouter()

const ov = reactive({
  totalUsers: 0,
  totalMerchants: 0,
  approvedMerchants: 0,
  pendingMerchants: 0,
  totalProducts: 0,
  totalOrders: 0,
  totalSales: 0,
  grossSales: null,
  netSales: null,
  todayOrders: 0,
  todaySales: 0,
  todayNetSales: null,
  todayPaidOrders: null,
  todayAvgOrderValue: null,
  nearExpiryValue: null,
  pendingShipment: null,
  lossAmount: null,
  purchaseAmount: null,
  lossRate: null,
  slowMovingSkuCount: null,
  slowMovingStockValue: null
})

/* 一、今天生意：复购率取会员/普通双口径；客单价 = 今日净销售额 ÷ 今日有效支付订单数 */
const biz = reactive({
  windowDays: 90,
  memberRepurchaseRate: null,
  normalRepurchaseRate: null
})

/* 二、货：临期/低库存来自库存预警分页；临期货值、呆滞、损耗来自 overview 扩展字段 */
const goods = reactive({
  expiring: null,
  lowStock: null,
  alertTotal: null
})

/* 三、履约：SLA 近 30 天 + 运力风险总数 */
const fulfill = reactive({
  windowDays: 30,
  onTimeRate: null,
  lateOrders: null,
  capacityGap: null
})

/* 四、待办聚合 */
const todo = reactive({
  afterSale: null,
  riskReview: null
})

const loadFailed = ref(false)
const overviewLoading = ref(false)

const scanningExpiry = ref(false)
const samplingCold = ref(false)
const reminding = ref(false)
const scanningTimeout = ref(false)
const reconciling = ref(false)

function numOrDash(v) {
  return v == null ? '—' : v
}

function formatMoney(v) {
  return v == null ? '—' : Number(v).toFixed(2)
}

function pct(v) {
  return v == null ? '—' : `${Number(v).toFixed(1)}%`
}

function go(path, query) {
  router.push({ path, query })
}

async function runRepurchaseReminder() {
  reminding.value = true
  try {
    const res = await adminRunRepurchaseReminder()
    ElMessage.success(`本轮触达 ${Number(res.data) || 0} 位用户`)
  } catch (e) {
    console.warn('[admin/Dashboard] 复购提醒扫描失败', e)
  } finally {
    reminding.value = false
  }
}

async function runExpiryScan() {
  try {
    await ElMessageBox.confirm(
      '将把已过期且仍有可用量的批次清零并记 EXPIRE 流水（幂等，已清零批次不会重复记账），确认执行？',
      '到期批次报废',
      { type: 'warning', confirmButtonText: '执行', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  scanningExpiry.value = true
  try {
    const res = await adminScanExpiryWriteOff()
    ElMessage.success(`本轮报废 ${Number(res.data) || 0} 个批次`)
  } catch (e) {
    console.warn('[admin/Dashboard] 到期批次报废失败', e)
  } finally {
    scanningExpiry.value = false
  }
}

async function runColdChainSample() {
  samplingCold.value = true
  try {
    const res = await adminSampleColdChain()
    ElMessage.success(`本轮写入 ${Number(res.data) || 0} 条温度采样`)
  } catch (e) {
    console.warn('[admin/Dashboard] 冷链探针采样失败', e)
  } finally {
    samplingCold.value = false
  }
}

async function runOrderTimeoutScan() {
  try {
    await ElMessageBox.confirm(
      '将把超过 30 分钟未支付的订单置为已取消，并回补库存、优惠券、积分与秒杀/预售活动名额（幂等，已取消的订单不会重复处理），确认执行？',
      '待支付超时取消',
      { type: 'warning', confirmButtonText: '执行', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  scanningTimeout.value = true
  try {
    const res = await adminScanOrderTimeout()
    ElMessage.success(`本轮取消 ${Number(res.data) || 0} 笔超时未支付订单`)
  } catch (e) {
    console.warn('[admin/Dashboard] 待支付超时扫描失败', e)
  } finally {
    scanningTimeout.value = false
  }
}

/** 支付对账：真实通道下逐笔查支付宝网关，已支付即入账（兜住「付完没回跳」） */
async function runPaymentReconcile() {
  reconciling.value = true
  try {
    const res = await adminScanPaymentReconcile()
    const d = res.data || {}
    if (!d.enabled) {
      ElMessage.warning('未配置支付宝真实通道，本轮未查询网关')
    } else {
      ElMessage.success(
        `本轮对账 ${Number(d.checked) || 0} 笔待支付单，入账 ${Number(d.settled) || 0} 笔`
      )
    }
  } catch (e) {
    console.warn('[admin/Dashboard] 支付对账扫描失败', e)
  } finally {
    reconciling.value = false
  }
}

async function loadOverview() {
  loadFailed.value = false
  overviewLoading.value = true
  try {
    const res = await adminOverview()
    Object.assign(ov, res.data)
  } catch (e) {
    console.warn('[admin/Dashboard] 平台概览加载失败', e)
    loadFailed.value = true
  } finally {
    overviewLoading.value = false
  }
}

// 复购率：会员与普通两套口径均由 /admin/stats/repurchase-compare 返回
async function loadRepurchase() {
  try {
    const res = await adminRepurchaseCompare(90)
    const d = res.data || {}
    biz.memberRepurchaseRate = d.memberRepurchaseRate ?? null
    biz.normalRepurchaseRate = d.normalRepurchaseRate ?? null
    biz.windowDays = Number(d.windowDays) || 90
  } catch (e) {
    console.warn('[admin/Dashboard] 复购率加载失败', e)
  }
}

// 货：预警分页里按 alertType 归类；货值/呆滞/损耗接口缺失，保持 — 不臆造
async function loadGoods() {
  try {
    const res = await stockAlertPage({ status: 'PENDING', page: 1, size: 200 }, { silent: true })
    const d = res.data || {}
    const rows = Array.isArray(d.records) ? d.records : []
    goods.alertTotal = Number(d.total) || 0
    goods.expiring = rows.filter((r) => String(r.alertType || '').startsWith('EXPIRING')).length
    goods.lowStock = rows.filter((r) => r.alertType === 'LOW_STOCK').length
  } catch (e) {
    console.warn('[admin/Dashboard] 库存预警加载失败', e)
  }
}

// 履约：准时率/超时单量取 SLA 概览，运力缺口取运力风险总数
async function loadFulfillment() {
  const [slaRes, capRes] = await Promise.allSettled([
    adminFulfillmentSla({ silent: true }),
    adminCapacityRisks({ page: 1, size: 1 }, { silent: true })
  ])
  if (slaRes.status === 'fulfilled') {
    const d = slaRes.value?.data || {}
    fulfill.onTimeRate = d.onTimeRate ?? null
    fulfill.lateOrders = d.lateOrders ?? null
    fulfill.windowDays = Number(d.windowDays) || 30
  }
  fulfill.capacityGap =
    capRes.status === 'fulfilled' ? Number(capRes.value?.data?.total) || 0 : null
}

// 待办：售后取处理中工单数，待复核取风控统计 reviewCount；待发货无接口
async function loadTodos() {
  const [ticketRes, riskRes] = await Promise.allSettled([
    adminPlatformTickets({ status: 'ACTIVE' }),
    adminRiskEventStats({ days: 7 }, { silent: true })
  ])
  if (ticketRes.status === 'fulfilled') {
    const rows = Array.isArray(ticketRes.value?.data) ? ticketRes.value.data : []
    todo.afterSale = rows.length
  }
  todo.riskReview =
    riskRes.status === 'fulfilled' ? Number(riskRes.value?.data?.reviewCount) || 0 : null
}

onMounted(() => {
  loadOverview()
  loadRepurchase()
  loadGoods()
  loadFulfillment()
  loadTodos()
})
</script>

<style scoped>
.biz-section {
  margin-bottom: 18px;
}
.section-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}
.section-no {
  font-size: var(--fs-xs);
  font-weight: 700;
  color: var(--brand-green);
  background: var(--brand-green-tint);
  padding: 2px 8px;
  border-radius: var(--radius-full);
  letter-spacing: 0.5px;
}
.section-title {
  margin: 0;
  font-size: var(--fs-lg);
  font-weight: 700;
  color: var(--text-1);
}
.section-desc {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
}
.metric-card {
  padding: 16px 18px;
  background: var(--bg-card);
  border: 1px solid var(--border-2);
  border-radius: 10px;
}
.metric-card .label {
  font-size: var(--fs-sm);
  color: var(--text-4);
}
.metric-card .value {
  margin-top: 8px;
  font-size: 28px;
  font-weight: 700;
  color: var(--brand-green);
  line-height: 1.15;
}
.metric-card .value.money {
  color: var(--brand-accent-deep);
}
.metric-card .unit {
  font-size: var(--fs-sm);
  font-weight: 400;
  color: var(--text-4);
  margin-left: 3px;
}
.metric-card .sub {
  margin-top: 6px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.5;
}
.metric-card.unknown .value {
  color: var(--text-4);
}
.metric-card .label .q-mark,
.todo-item .todo-label .q-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  margin-left: 4px;
  border-radius: 50%;
  border: 1px solid var(--border-1);
  font-size: 10px;
  line-height: 1;
  color: var(--text-4);
  cursor: help;
  vertical-align: 1px;
}

/* —— 生鲜核心：库存健康度给足视觉权重 —— */
.goods-section {
  padding: 14px 16px 16px;
  border-radius: 12px;
  /* 核心区块的视觉权重由淡绿底 + 品牌描边承担，不再用 3px 左侧色条 */
  border: 1px solid var(--el-color-primary-light-7);
  background: linear-gradient(180deg, var(--brand-green-tint), transparent 70%);
}
.goods-section .metric-card {
  border-color: var(--border-1);
  box-shadow: var(--shadow-sm);
}
.goods-section .metric-card .value {
  font-size: 32px;
}

/* —— 履约：权重最低，字号收一档 —— */
.fulfill-grid {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}
.metric-card.small {
  padding: 14px 16px;
}
.metric-card.small .value {
  font-size: 22px;
}

/* —— 待办聚合 —— */
.todo-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
}
.todo-item {
  padding: 14px 16px;
  border: 1px solid var(--border-2);
  border-radius: 10px;
  background: var(--bg-table-header);
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s, transform 0.2s;
}
.todo-item:hover {
  border-color: var(--brand-green);
  box-shadow: var(--shadow-sm);
  transform: translateY(-2px);
}
.todo-label {
  font-size: var(--fs-sm);
  color: var(--text-4);
}
.todo-value {
  margin-top: 6px;
  font-size: var(--fs-2xl);
  font-weight: 700;
  color: var(--brand-green);
  line-height: 1.2;
}
.todo-value .unit {
  font-size: var(--fs-sm);
  font-weight: 400;
  color: var(--text-4);
  margin-left: 3px;
}
.todo-desc {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.5;
}
.todo-arrow {
  color: var(--brand-green);
}

.load-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 4px;
}

.ops-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 16px;
}
.ops-item {
  padding: 14px 16px;
  border: 1px solid var(--border-2);
  border-radius: 10px;
  background: var(--bg-table-header);
}
.ops-title {
  font-weight: 600;
  color: var(--text-1);
  margin-bottom: 6px;
}
.ops-desc {
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
  margin-bottom: 12px;
}

@media (max-width: 1200px) {
  .metric-grid,
  .todo-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .fulfill-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 720px) {
  .metric-grid,
  .todo-grid,
  .fulfill-grid {
    grid-template-columns: 1fr;
  }
}
</style>
