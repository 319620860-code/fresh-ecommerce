<template>
  <div class="dr-page">
    <div class="dr-card">
      <div class="dr-head">
        <span class="dr-badge">骑手端</span>
        <h1>{{ info.shopName || '配送上报' }}</h1>
      </div>

      <div v-if="loading" class="dr-loading">正在校验上报令牌…</div>

      <div v-else-if="error" class="dr-error">
        <p>{{ error }}</p>
        <p class="dr-tip">令牌只对该订单有效，请让商家在「订单管理」重新获取上报链接。</p>
      </div>

      <template v-else>
        <div class="dr-order">
          <div class="dr-row"><span>订单号</span><b>{{ info.orderNo }}</b></div>
          <div class="dr-row"><span>骑手</span><b>{{ info.riderName || '待分配' }}</b></div>
          <div class="dr-row"><span>收件人</span><b>{{ info.receiverName }}</b></div>
          <div class="dr-row"><span>送达地址</span><b>{{ info.addressText }}</b></div>
          <div class="dr-row"><span>预计送达</span><b>{{ info.expectedArrivalTime || '—' }}</b></div>
          <div class="dr-row"><span>当前状态</span><b>{{ statusText }}</b></div>
        </div>

        <div class="dr-flow">
          <div v-for="node in info.flow" :key="node" class="dr-node" :class="{ done: info.done.includes(node) }">
            <i class="dot" />{{ node }}
          </div>
        </div>

        <el-alert
          v-if="reportError"
          class="dr-report-error"
          :title="reportError"
          type="error"
          :closable="false"
          show-icon
        />
        <div class="dr-actions">
          <el-button type="primary" size="large" :disabled="terminal" :loading="busy" @click="report('NODE')">
            推进下一节点
          </el-button>
          <el-button type="success" size="large" :disabled="terminal" :loading="busy" @click="report('DELIVERED')">
            已送达（直接结单）
          </el-button>
        </div>
        <p class="dr-tip">
          每次上报都会写入订单轨迹并同步买家侧与商家侧状态；冷链单可用同一令牌上报车厢温度：
          <code>POST /api/cold-chain/report</code>
        </p>
        <p v-if="lastResult" class="dr-result">最近上报：{{ lastResult }}</p>
      </template>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { deliveryReportInfo, deliveryReportPush } from '@/api/delivery'
import { ORDER_STATUS, label } from '@/utils/labels'

const route = useRoute()
const orderNo = String(route.query.orderNo || '')
const token = String(route.query.token || '')

const info = ref({ flow: [], done: [] })
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const reportError = ref('')
const lastResult = ref('')

// 状态文案统一走全站字典，避免同一订单状态在订单页显示「已发货」、上报页显示「配送中」
const statusText = computed(() => label(ORDER_STATUS, info.value.status))
const terminal = computed(() => ['DELIVERED', 'COMPLETED', 'CANCELLED'].includes(info.value.status))

async function load() {
  if (!orderNo || !token) {
    error.value = '链接缺少订单号或上报令牌'
    loading.value = false
    return
  }
  loading.value = true
  try {
    const res = await deliveryReportInfo(orderNo, token)
    info.value = res.data || { flow: [], done: [] }
  } catch (e) {
    error.value = e.message || '上报令牌无效'
  } finally {
    loading.value = false
  }
}

async function report(event) {
  busy.value = true
  reportError.value = ''
  try {
    const res = await deliveryReportPush(orderNo, { token, event })
    lastResult.value = `${res.data?.node || '已记录'}（${res.data?.terminal ? '已结单' : '继续配送'}）`
    await load()
  } catch (e) {
    // 上报失败只影响本次操作，不能把整页替换成「令牌无效」——令牌本身仍然有效，页面需保留订单信息
    reportError.value = e.message || '上报失败，请重试'
  } finally {
    busy.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.dr-page {
  min-height: 100vh;
  background: linear-gradient(180deg, #0b6b2c 0%, #f3f7f4 42%);
  display: flex;
  justify-content: center;
  padding: 24px 14px 48px;
}
.dr-card {
  width: 100%;
  max-width: 520px;
  background: #fff;
  border-radius: 16px;
  box-shadow: 0 12px 32px rgba(6, 78, 59, 0.18);
  padding: 22px 20px 26px;
  align-self: flex-start;
}
.dr-head { display: flex; align-items: center; gap: 10px; margin-bottom: 14px; }
.dr-head h1 { font-size: 18px; margin: 0; }
.dr-badge {
  background: #0b6b2c; color: #fff; font-size: 12px; padding: 2px 9px; border-radius: 999px; flex: none;
}
.dr-loading, .dr-error { color: #67707b; font-size: 14px; padding: 18px 0; }
.dr-error { color: #e6a23c; }
.dr-order { border-top: 1px solid #eef1f0; }
.dr-row { display: flex; justify-content: space-between; gap: 12px; padding: 9px 0; border-bottom: 1px dashed #eef1f0; font-size: 14px; }
.dr-row span { color: #909399; flex: none; }
.dr-row b { text-align: right; word-break: break-all; font-weight: 600; }
.dr-flow { display: flex; flex-wrap: wrap; gap: 8px 14px; margin: 16px 0; font-size: 13px; color: #909399; }
.dr-node { display: inline-flex; align-items: center; gap: 6px; }
.dr-node .dot { width: 8px; height: 8px; border-radius: 50%; background: #dcdfe6; display: inline-block; }
.dr-node.done { color: #0b6b2c; font-weight: 600; }
.dr-node.done .dot { background: #0b6b2c; }
.dr-report-error { margin-bottom: 12px; }
.dr-actions { display: flex; gap: 10px; }
.dr-actions :deep(.el-button) { flex: 1; }
.dr-tip { font-size: 12px; color: #909399; line-height: 1.7; margin: 12px 0 0; }
.dr-tip code { background: #f3f7f4; padding: 1px 5px; border-radius: 4px; }
.dr-result { font-size: 13px; color: #0b6b2c; margin: 8px 0 0; }
</style>
