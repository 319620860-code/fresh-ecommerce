<template>
  <div class="merchant-sla-alerts">
    <el-row :gutter="16" class="kpi-row">
      <el-col :span="6">
        <el-card shadow="never" class="kpi-card">
          <div class="kpi-num" :class="slaOverview.onTimeRate >= 90 ? 'good' : 'warn'">
            {{ slaOverview.onTimeRate }}%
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
          <div class="kpi-num" :class="slaOverview.coldChainOnTimeRate >= 90 ? 'good' : 'warn'">
            {{ slaOverview.coldChainOnTimeRate }}%
          </div>
          <div class="kpi-label">冷链按时率（{{ slaOverview.coldChainOrders }} 单）</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="statusFilter" @change="loadList">
          <el-radio-button value="PENDING">待处理</el-radio-button>
          <el-radio-button value="HANDLED">已处理</el-radio-button>
          <el-radio-button value="">全部</el-radio-button>
        </el-radio-group>
        <span class="hint"
          >系统每 5 分钟扫描已发货订单：超过预计送达时间的生成超时告警。请在告警产生后尽快联系骑手或用户，
          处理完成再标记为已处理。</span
        >
        <el-button :loading="loading" @click="reload">刷新</el-button>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column label="订单号" min-width="190">
          <template #default="{ row }">
            <el-button link type="primary" @click="goOrder(row)">{{ row.orderNo }}</el-button>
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
            <el-tag :type="row.status === 'PENDING' ? 'warning' : 'success'">
              {{ row.status === 'PENDING' ? '待处理' : '已处理' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.handledAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="onHandle(row)"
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
  merchantFulfillmentSla,
  merchantHandleSlaAlert,
  merchantSlaAlerts
} from '@/api/merchant'

const router = useRouter()
const rows = ref([])
const loading = ref(false)
const statusFilter = ref('PENDING')
const slaOverview = reactive({
  windowDays: 30,
  onTimeRate: 0,
  lateOrders: 0,
  atRiskOrders: 0,
  coldChainOrders: 0,
  coldChainOnTimeRate: 0
})

function formatTime(v) {
  if (v == null || v === '') return '--'
  // 兼容后端 LocalDateTime 字符串（2026-10-25T10:00:00）与 Mock 的毫秒时间戳
  if (typeof v === 'number' || /^\d{10,13}$/.test(String(v))) {
    const n = Number(v)
    const d = new Date(n < 1e12 ? n * 1000 : n)
    const pad = (x) => String(x).padStart(2, '0')
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
  }
  return String(v).replace('T', ' ').slice(0, 16)
}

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
  loadList()
})
</script>

<style scoped>
.kpi-row {
  margin-bottom: 16px;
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
</style>
