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
    <template v-else>
    <div class="kpi-grid">
      <el-card shadow="hover" class="stat-card">
        <div class="stat-icon"><el-icon :size="22"><User /></el-icon></div>
        <div class="stat-body">
          <div class="stat-label">平台用户</div>
          <div class="stat-value">{{ ov.totalUsers || 0 }}</div>
        </div>
      </el-card>
      <el-card shadow="hover" class="stat-card warn">
        <div class="stat-icon"><el-icon :size="22"><Shop /></el-icon></div>
        <div class="stat-body">
          <div class="stat-label">商家总数</div>
          <div class="stat-value">
            {{ ov.totalMerchants || 0 }}<span class="stat-sub">/ 待审 {{ ov.pendingMerchants || 0 }}</span>
          </div>
        </div>
      </el-card>
      <el-card shadow="hover" class="stat-card">
        <div class="stat-icon"><el-icon :size="22"><Goods /></el-icon></div>
        <div class="stat-body">
          <div class="stat-label">在售商品</div>
          <div class="stat-value">{{ ov.totalProducts || 0 }}</div>
        </div>
      </el-card>
      <el-card shadow="hover" class="stat-card">
        <div class="stat-icon"><el-icon :size="22"><Tickets /></el-icon></div>
        <div class="stat-body">
          <div class="stat-label">累计订单</div>
          <div class="stat-value">{{ ov.totalOrders || 0 }}</div>
        </div>
      </el-card>
      <el-card shadow="hover" class="stat-card money">
        <div class="stat-icon"><el-icon :size="22"><Wallet /></el-icon></div>
        <div class="stat-body">
          <div class="stat-label">累计销售额(元)</div>
          <div class="stat-value money tabular-nums">{{ formatMoney(ov.totalSales) }}</div>
        </div>
      </el-card>
      <el-card shadow="hover" class="stat-card money">
        <div class="stat-icon"><el-icon :size="22"><Coin /></el-icon></div>
        <div class="stat-body">
          <div class="stat-label">今日销售额(元) · 今日订单</div>
          <div class="stat-value money tabular-nums">
            {{ formatMoney(ov.todaySales) }} <span class="stat-sub">/ {{ ov.todayOrders || 0 }} 单</span>
          </div>
        </div>
      </el-card>
    </div>
    </template>

    <el-card shadow="never" style="margin-top: 16px" header="快捷入口">
      <div class="quick-links">
        <el-button type="primary" @click="$router.push('/admin/users')">用户管理</el-button>
        <el-button type="warning" @click="$router.push('/admin/merchants')">
          商家审核<span v-if="ov.pendingMerchants" class="badge">{{ ov.pendingMerchants }}</span>
        </el-button>
        <el-button @click="$router.push('/admin/delivery-zones')">配送区域</el-button>
        <el-button @click="$router.push('/admin/finance')">资金与发票</el-button>
        <el-button @click="$router.push('/admin/coupons')">优惠券</el-button>
        <el-button @click="$router.push('/admin/analytics')">数据分析</el-button>
      </div>
    </el-card>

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

    <!-- 云端备份与恢复：组件 10-29 就写好了（含 /api/system/export|import 两端点），
         但一直没挂进任何路由，整块能力在界面上不可达。运维操作卡下面就是它的位置。 -->
    <CloudBackupCard class="ops-backup" />
  </div>
</template>

<script setup>
import { reactive, ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { User, Shop, Goods, Tickets, Wallet, Coin } from '@element-plus/icons-vue'
import {
  adminOverview,
  adminScanExpiryWriteOff,
  adminSampleColdChain,
  adminRunRepurchaseReminder,
  adminScanOrderTimeout,
  adminScanPaymentReconcile
} from '@/api/admin'
import CloudBackupCard from '@/components/admin/CloudBackupCard.vue'

const ov = reactive({
  totalUsers: 0,
  totalMerchants: 0,
  approvedMerchants: 0,
  pendingMerchants: 0,
  totalProducts: 0,
  totalOrders: 0,
  totalSales: 0,
  todayOrders: 0,
  todaySales: 0
})

function formatMoney(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

const loadFailed = ref(false)
const overviewLoading = ref(false)

const scanningExpiry = ref(false)
const samplingCold = ref(false)
const reminding = ref(false)
const scanningTimeout = ref(false)
const reconciling = ref(false)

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

onMounted(loadOverview)
</script>

<style scoped>
/* 6 张 KPI 等宽成 3×2，避免出现 4+2 两种卡宽 */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}
.quick-links {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}
.load-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 4px;
}
@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 720px) {
  .kpi-grid {
    grid-template-columns: 1fr;
  }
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
.badge {
  display: inline-block;
  min-width: 18px;
  height: 18px;
  line-height: 18px;
  background: var(--brand-accent-deep);
  color: var(--text-invert);
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  margin-left: 6px;
}
.ops-backup {
  margin-top: 16px;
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
</style>
