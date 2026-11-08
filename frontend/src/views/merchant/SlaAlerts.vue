<template>
  <div class="merchant-sla-alerts">
    <el-row :gutter="16" class="kpi-row">
      <el-col :span="6">
        <el-card shadow="never" class="kpi-card">
          <div class="kpi-num" :class="slaOverview.onTimeRate == null ? '' : slaOverview.onTimeRate >= 90 ? 'good' : 'warn'">
            {{ slaOverview.onTimeRate == null ? '—' : slaOverview.onTimeRate + '%' }}
          </div>
          <div class="kpi-label">近 {{ slaOverview.windowDays }} 天按时率</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="kpi-card">
          <div class="kpi-num danger">{{ slaOverview.lateOrders }}</div>
          <div class="kpi-label">迟到订单</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="kpi-card">
          <div class="kpi-num warn">{{ slaOverview.atRiskOrders }}</div>
          <div class="kpi-label">在途超时</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="kpi-card">
          <div
            class="kpi-num"
            :class="slaOverview.coldChainOnTimeRate == null ? '' : slaOverview.coldChainOnTimeRate >= 90 ? 'good' : 'warn'"
          >
            {{ slaOverview.coldChainOnTimeRate == null ? '—' : slaOverview.coldChainOnTimeRate + '%' }}
          </div>
          <div class="kpi-label">冷链按时率（{{ slaOverview.coldChainOrders }} 单）</div>
        </el-card>
      </el-col>
    </el-row>

    <el-alert
      v-if="slaOverview.onTimeRate == null"
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      title="近 30 天暂无已送达订单样本：按时率与冷链按时率按「—」展示，不按满分计"
    />

    <!-- 4c 单均履约成本核算：配送/冷链/包装成本模型 + SLA 真实赔付 -->
    <el-card v-if="costData" shadow="never" class="cost-card">
      <template #header>
        <div class="cost-header">
          <span>履约成本核算（近 {{ costData.windowDays }} 天）</span>
          <span class="cost-sub">成本模型：配送 ¥4.00/单 + 冷链 ¥3.00/冷链单 + 包装 ¥1.50/单 + 超时赔付（实际发生）</span>
        </div>
      </template>
      <el-row :gutter="12">
        <el-col :span="5">
          <div class="cost-item">
            <div class="cost-num">¥{{ costData.avgCost }}</div>
            <div class="cost-label">单均履约成本</div>
          </div>
        </el-col>
        <el-col :span="5">
          <div class="cost-item">
            <div class="cost-num-sm">{{ costData.costRatio }}%</div>
            <div class="cost-label">成本占 GMV（¥{{ costData.gmv }} / {{ costData.orderCount }} 单）</div>
          </div>
        </el-col>
        <el-col :span="14">
          <div class="cost-breakdown">
            <span class="cb-cell">配送 ¥{{ costData.deliveryCost }}</span>
            <span class="cb-cell">冷链 ¥{{ costData.coldChainCost }}（{{ costData.coldChainOrders }} 单）</span>
            <span class="cb-cell">包装 ¥{{ costData.packagingCost }}</span>
            <span class="cb-cell warn">超时赔付 ¥{{ costData.compensationCost }}（{{ costData.compensationOrders }} 单）</span>
          </div>
          <div class="cost-trend">
            <div v-for="t in costData.trend" :key="t.date" class="trend-col">
              <div class="trend-bar-wrap">
                <div class="trend-bar" :style="{ height: trendBarH(t.totalCost) + 'px' }"></div>
              </div>
              <div class="trend-date">{{ t.date.slice(5) }}</div>
            </div>
          </div>
        </el-col>
      </el-row>
    </el-card>

    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="statusFilter" @change="loadList">
          <el-radio-button value="PENDING">待处理</el-radio-button>
          <el-radio-button value="URGED">已责令</el-radio-button>
          <el-radio-button value="HANDLED">已处理</el-radio-button>
          <el-radio-button value="">全部</el-radio-button>
        </el-radio-group>
        <span class="hint"
          >系统每 5 分钟扫描已发货订单：超过预计送达时间的生成超时告警。请先电话联系用户说明情况，
          处理完成再标记为已处理；骑手配送异常请联系平台调度。</span
        >
        <el-button :loading="loading" @click="reload">刷新</el-button>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column label="订单号" min-width="190">
          <template #default="{ row }">
            <el-button link type="primary" @click="goOrder(row)">{{ row.orderNo }}</el-button>
          </template>
        </el-table-column>
        <el-table-column label="联系电话" min-width="190">
          <template #default="{ row }">
            <a v-if="row.receiverPhone" class="tel-link" :href="'tel:' + row.receiverPhone">
              {{ row.receiverName || '收货人' }} {{ row.receiverPhone }}
            </a>
            <span v-else class="tel-empty">--</span>
          </template>
        </el-table-column>
        <el-table-column label="预计送达" min-width="170">
          <template #default="{ row }">{{ formatTime(row.expectedArrivalTime) }}</template>
        </el-table-column>
        <el-table-column label="已超时" width="120" align="center">
          <template #default="{ row }">
            <el-tag type="danger" effect="plain">{{ row.overdueMinutes }} 分钟</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="告警时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="row.status === 'PENDING' ? 'warning' : row.status === 'URGED' ? 'danger' : 'success'">
              {{ row.status === 'PENDING' ? '待处理' : row.status === 'URGED' ? '已责令' : '已处理' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="平台处理说明" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.handleRemark">{{ row.handleRemark }}</span>
            <span v-else class="tel-empty">--</span>
          </template>
        </el-table-column>
        <el-table-column label="处理时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.handledAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status !== 'HANDLED'" link type="primary" @click="onHandle(row)"
              >标记已处理</el-button
            >
            <el-button link type="primary" @click="goOrder(row)">查看订单</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-empty
        v-if="!loading && rows.length === 0"
        :description="statusFilter === 'PENDING' ? '暂无待处理超时告警，履约状态良好' : '暂无记录'"
      />
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  merchantFulfillmentCost,
  merchantFulfillmentSla,
  merchantHandleSlaAlert,
  merchantSlaAlerts
} from '@/api/merchant'
import { formatTime as fmtTime } from '@/utils/formatTime'

const router = useRouter()
const rows = ref([])
const loading = ref(false)
const statusFilter = ref('PENDING')
const slaOverview = reactive({
  windowDays: 30,
  onTimeRate: null,
  lateOrders: 0,
  atRiskOrders: 0,
  coldChainOrders: 0,
  coldChainOnTimeRate: null
})

// 4c 单均履约成本核算
const costData = ref(null)
const maxTrendCost = ref(1)

async function loadCost() {
  try {
    const res = await merchantFulfillmentCost()
    costData.value = res.data || null
    maxTrendCost.value = Math.max(
      1,
      ...(costData.value?.trend || []).map((t) => Number(t.totalCost) || 0)
    )
  } catch (e) {
    // 成本核算失败不阻塞告警主流程
  }
}

function trendBarH(v) {
  const n = Number(v) || 0
  return Math.max(2, Math.round((n / maxTrendCost.value) * 56))
}

// 本页空值占位沿用 '--'，其余口径交给共用的 formatTime（兼容 LocalDateTime 串与毫秒时间戳）
const formatTime = (v) => fmtTime(v, '--')

async function loadList() {
  loading.value = true
  try {
    const res = await merchantSlaAlerts(statusFilter.value)
    rows.value = Array.isArray(res.data) ? res.data : []
  } catch (e) {
    console.warn('[merchant/SlaAlerts] 告警列表加载失败', e)
    rows.value = []
  } finally {
    loading.value = false
  }
}

async function loadOverview() {
  try {
    const res = await merchantFulfillmentSla()
    Object.assign(slaOverview, res.data || {})
  } catch (e) {
    // 概览失败不阻塞告警列表
  }
}

function reload() {
  loadOverview()
  loadCost()
  loadList()
}

async function onHandle(row) {
  try {
    await ElMessageBox.confirm(
      `确认将订单 ${row.orderNo} 的超时告警标记为已处理？请先确认已与用户沟通或完成补送。`,
      '处理超时告警',
      { type: 'warning', confirmButtonText: '确认处理', cancelButtonText: '再想想' }
    )
  } catch (e) {
    return
  }
  try {
    await merchantHandleSlaAlert(row.id)
    ElMessage.success('已标记为已处理')
    reload()
  } catch (e) {
    ElMessage.error('处理失败，请稍后重试')
  }
}

function goOrder(row) {
  router.push({ path: '/merchant/orders', query: { orderNo: row.orderNo } })
}

onMounted(() => {
  loadOverview()
  loadCost()
  loadList()
})
</script>

<style scoped>
.kpi-row {
  margin-bottom: 16px;
}
.cost-card {
  margin-bottom: 16px;
  border-radius: var(--radius-md);
}
.cost-header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.cost-sub {
  font-size: 12px;
  color: var(--text-3);
}
.cost-item {
  text-align: left;
}
.cost-num {
  font-size: 26px;
  font-weight: 700;
  color: var(--text-1);
}
.cost-num-sm {
  font-size: 20px;
  font-weight: 700;
  color: var(--text-1);
}
.cost-label {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 2px;
}
.cost-breakdown {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  font-size: 13px;
  color: var(--text-2);
  margin-bottom: 8px;
}
.cb-cell.warn {
  color: var(--brand-accent-text);
}
.cost-trend {
  display: flex;
  gap: 8px;
  align-items: flex-end;
}
.trend-col {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}
.trend-bar-wrap {
  height: 56px;
  display: flex;
  align-items: flex-end;
}
.trend-bar {
  width: 22px;
  border-radius: 3px 3px 0 0;
  background: var(--brand-green, #16a34a);
  opacity: 0.75;
}
.trend-date {
  font-size: 11px;
  color: var(--text-3);
}
.kpi-card {
  border-radius: var(--radius-md);
}
.kpi-num {
  font-size: 26px;
  font-weight: 700;
  color: var(--text-1);
}
.kpi-num.good {
  color: var(--brand-green-deep);
}
.kpi-num.warn {
  color: var(--brand-accent-deep);
}
.kpi-num.danger {
  color: var(--el-color-danger);
}
.kpi-label {
  margin-top: 4px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}
.hint {
  flex: 1;
  min-width: 260px;
  font-size: var(--fs-sm);
  color: var(--text-3);
  line-height: 1.5;
}
.tel-link {
  color: var(--el-color-primary);
  font-variant-numeric: tabular-nums;
}
.tel-link:hover {
  text-decoration: underline;
}
.tel-empty {
  color: var(--text-4);
}
</style>
