<template>
  <div class="admin-finance">
    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <el-tab-pane label="提现审核" name="withdraw">
          <div class="head">
            <span class="hint"
              >商家申请提现时金额即冻结；通过则打款扣减冻结额，驳回则解冻退回可提现余额</span
            >
            <el-radio-group v-model="withdrawStatus" size="small" @change="loadWithdrawals">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="APPLIED">待审核</el-radio-button>
              <el-radio-button value="PAID">已打款</el-radio-button>
              <el-radio-button value="REJECTED">已驳回</el-radio-button>
            </el-radio-group>
          </div>

          <el-table :data="withdrawals" v-loading="withdrawLoading" border stripe max-height="520">
            <el-table-column prop="withdrawalNo" label="提现单号" width="220" />
            <el-table-column label="商家 ID" width="100">
              <template #default="{ row }">{{ row.merchantId }}</template>
            </el-table-column>
            <el-table-column label="金额" width="120" align="right">
              <template #default="{ row }">¥{{ money(row.amount) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag :type="wdTagType(row.status)" size="small">{{
                  wdStatusText(row.status)
                }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="remark" label="收款备注" min-width="150" show-overflow-tooltip />
            <el-table-column prop="auditRemark" label="审核备注" min-width="150" show-overflow-tooltip />
            <el-table-column label="申请时间" width="170">
              <template #default="{ row }">{{ shortTime(row.applyTime) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <template v-if="row.status === 'APPLIED'">
                  <el-button link type="primary" @click="onAudit(row, true)">通过打款</el-button>
                  <el-button link type="danger" @click="onAudit(row, false)">驳回</el-button>
                </template>
                <span v-else class="done">已处理</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="发票管理" name="invoice">
          <div class="head">
            <span class="hint"
              >用户申请后可开具电子发票；订单发生退款时原票自动红冲，红冲后可重新申请</span
            >
            <el-radio-group v-model="invoiceStatus" size="small" @change="loadInvoices">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="APPLIED">待开票</el-radio-button>
              <el-radio-button value="ISSUED">已开票</el-radio-button>
              <el-radio-button value="CANCELLED">已红冲</el-radio-button>
            </el-radio-group>
          </div>

          <el-table :data="invoices" v-loading="invoiceLoading" border stripe max-height="520">
            <el-table-column prop="orderNo" label="订单号" width="200" />
            <el-table-column label="类型" width="80">
              <template #default="{ row }">{{ row.type === 'COMPANY' ? '企业' : '个人' }}</template>
            </el-table-column>
            <el-table-column prop="title" label="抬头" min-width="150" show-overflow-tooltip />
            <el-table-column prop="taxNo" label="税号" min-width="160" show-overflow-tooltip />
            <el-table-column label="金额" width="110" align="right">
              <template #default="{ row }">¥{{ money(row.amount) }}</template>
            </el-table-column>
            <el-table-column label="发票号码" width="190">
              <template #default="{ row }">{{ row.invoiceNo || '待开票' }}</template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="invTagType(row.status)" size="small">{{
                  invStatusText(row.status)
                }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.status === 'APPLIED'"
                  link
                  type="primary"
                  @click="onIssue(row)"
                  >开具</el-button
                >
                <el-button
                  v-else-if="row.status === 'ISSUED'"
                  link
                  type="danger"
                  @click="onCancelInvoice(row)"
                  >红冲</el-button
                >
                <span v-else class="done">已红冲</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminWithdrawals,
  auditWithdrawal,
  adminInvoices,
  issueInvoice,
  cancelInvoice
} from '@/api/admin'

const tab = ref('withdraw')

const withdrawals = ref([])
const withdrawStatus = ref('APPLIED')
const withdrawLoading = ref(false)

const invoices = ref([])
const invoiceStatus = ref('APPLIED')
const invoiceLoading = ref(false)

function money(v) {
  return Number(v || 0).toFixed(2)
}

function shortTime(t) {
  return t ? String(t).replace('T', ' ').substring(0, 19) : ''
}

function wdStatusText(s) {
  return { APPLIED: '审核中', PAID: '已打款', REJECTED: '已驳回' }[s] || s
}

function wdTagType(s) {
  return { APPLIED: 'warning', PAID: 'success', REJECTED: 'danger' }[s] || 'info'
}

function invStatusText(s) {
  return { APPLIED: '待开票', ISSUED: '已开票', CANCELLED: '已红冲' }[s] || s
}

function invTagType(s) {
  return { APPLIED: 'warning', ISSUED: 'success', CANCELLED: 'info' }[s] || 'info'
}

async function loadWithdrawals() {
  withdrawLoading.value = true
  try {
    const res = await adminWithdrawals(withdrawStatus.value || undefined)
    withdrawals.value = res.data || []
  } catch (e) {
    console.warn('[admin/Finance] 提现申请加载失败', e)
    withdrawals.value = []
  } finally {
    withdrawLoading.value = false
  }
}

async function loadInvoices() {
  invoiceLoading.value = true
  try {
    const res = await adminInvoices(invoiceStatus.value || undefined)
    invoices.value = res.data || []
  } catch (e) {
    console.warn('[admin/Finance] 发票列表加载失败', e)
    invoices.value = []
  } finally {
    invoiceLoading.value = false
  }
}

function onTabChange(name) {
  if (name === 'withdraw') loadWithdrawals()
  else loadInvoices()
}

async function onAudit(row, approve) {
  const { value } = await ElMessageBox.prompt(
    approve
      ? `确认向商家 ${row.merchantId} 打款 ¥${money(row.amount)}？`
      : `确认驳回提现单 ${row.withdrawalNo}？金额将解冻退回商家余额。`,
    approve ? '提现通过' : '提现驳回',
    {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      inputPlaceholder: '备注（可选）'
    }
  ).catch(() => ({ value: null }))
  if (value === null) return
  await auditWithdrawal(row.id, approve, value)
  ElMessage.success(approve ? '已通过并打款' : '已驳回，金额已解冻')
  await loadWithdrawals()
}

async function onIssue(row) {
  await ElMessageBox.confirm(
    `确认为订单 ${row.orderNo} 开具 ¥${money(row.amount)} 的电子发票？`,
    '开具发票',
    { type: 'warning' }
  )
  await issueInvoice(row.id)
  ElMessage.success('发票已开具')
  await loadInvoices()
}

async function onCancelInvoice(row) {
  const { value } = await ElMessageBox.prompt('请填写红冲原因', '红冲发票', {
    confirmButtonText: '确认红冲',
    cancelButtonText: '取消',
    inputValue: '订单退款，红冲重开'
  }).catch(() => ({ value: null }))
  if (value === null) return
  await cancelInvoice(row.id, value)
  ElMessage.success('发票已红冲')
  await loadInvoices()
}

onMounted(() => {
  loadWithdrawals()
  loadInvoices()
})
</script>

<style scoped>
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.hint {
  color: var(--text-4);
  font-size: 12px;
}

.done {
  color: var(--text-4);
  font-size: 12px;
}
</style>
