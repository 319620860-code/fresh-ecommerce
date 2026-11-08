<template>
  <div class="admin-finance">
    <el-card shadow="never">
      <el-tabs v-model="tab" @tab-change="onTabChange">
        <el-tab-pane label="提现审核" name="withdraw">
          <div class="head">
            <span class="hint"
              >商家申请提现时金额即冻结；通过则打款扣减冻结额，驳回则解冻退回可提现余额</span
            >
            <el-radio-group v-model="withdrawStatus" size="small" @change="loadWithdrawals(true)">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="APPLIED">待审核</el-radio-button>
              <el-radio-button value="PROCESSING">转账中</el-radio-button>
              <el-radio-button value="PAID">已打款</el-radio-button>
              <el-radio-button value="FAILED">转账失败</el-radio-button>
              <el-radio-button value="REJECTED">已驳回</el-radio-button>
            </el-radio-group>
          </div>

          <el-alert
            v-if="withdrawError"
            type="error"
            :closable="false"
            show-icon
            :title="withdrawError"
            class="result-alert"
          />

          <el-table
            ref="withdrawalsRef"
            :data="withdrawals"
            v-loading="withdrawLoading"
            border
            stripe
            max-height="520"
            empty-text="暂无符合条件的提现申请"
          >
            <el-table-column prop="withdrawalNo" label="提现单号" width="230" />
            <el-table-column label="商家 ID" width="80">
              <template #default="{ row }">{{ row.merchantId }}</template>
            </el-table-column>
            <el-table-column label="金额" width="100" align="right">
              <template #default="{ row }">¥{{ money(row.amount) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="wdTagType(row.status)" size="small">{{
                  wdStatusText(row.status)
                }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="remark" label="收款备注" min-width="100" show-overflow-tooltip />
            <el-table-column label="收款账户" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">
                <el-tag v-if="row.payeeAccount" size="small" type="success">支付宝转账</el-tag>
                <span v-else class="muted-col">线下打款</span>
                <div v-if="row.payeeAccount" class="payee">{{ row.payeeAccount }}</div>
              </template>
            </el-table-column>
            <el-table-column prop="auditRemark" label="审核备注" min-width="100" show-overflow-tooltip />
            <el-table-column label="打款凭证" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">
                <div v-if="row.bankSerialNo">
                  <div>{{ row.bankSerialNo }}</div>
                  <div class="done">{{ shortTime(row.paidAt || row.confirmTime) }}</div>
                </div>
                <div v-else-if="row.failReason" class="fail-reason">{{ row.failReason }}</div>
                <span v-else class="done">—</span>
              </template>
            </el-table-column>
            <el-table-column label="申请时间" width="170">
              <template #default="{ row }">{{ shortTime(row.applyTime) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="150" fixed="right">
              <template #default="{ row }">
                <template v-if="row.status === 'APPLIED'">
                  <el-button link type="primary" @click="onAudit(row, true)">通过打款</el-button>
                  <el-button link type="danger" @click="onAudit(row, false)">驳回</el-button>
                </template>
                <el-button
                  v-else-if="row.status === 'PROCESSING'"
                  link
                  type="primary"
                  @click="onQueryTransfer(row)"
                  >查询转账结果</el-button
                >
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
            <el-radio-group v-model="invoiceStatus" size="small" @change="loadInvoices(true)">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="APPLIED">待开票</el-radio-button>
              <el-radio-button value="ISSUED">已开票</el-radio-button>
              <el-radio-button value="CANCELLED">已红冲</el-radio-button>
            </el-radio-group>
          </div>

          <el-alert
            v-if="invoiceError"
            type="error"
            :closable="false"
            show-icon
            :title="invoiceError"
            class="result-alert"
          />

          <el-table
            ref="invoicesRef"
            :data="invoices"
            v-loading="invoiceLoading"
            border
            stripe
            max-height="520"
            empty-text="暂无符合条件的发票"
          >
            <el-table-column prop="orderNo" label="订单号" width="200" />
            <el-table-column label="类型" width="80">
              <template #default="{ row }">{{ row.type === 'COMPANY' ? '企业' : '个人' }}</template>
            </el-table-column>
            <el-table-column prop="title" label="抬头" min-width="150" show-overflow-tooltip />
            <el-table-column prop="taxNo" label="税号" min-width="150" show-overflow-tooltip />
            <el-table-column label="金额" width="110" align="right">
              <template #default="{ row }">¥{{ money(row.amount) }}</template>
            </el-table-column>
            <el-table-column label="发票号码" width="170">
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
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'
import {
  adminWithdrawals,
  adminWithdrawMode,
  auditWithdrawal,
  queryWithdrawalTransfer,
  adminInvoices,
  issueInvoice,
  cancelInvoice
} from '@/api/admin'

const tab = ref('withdraw')

// 打款模式：true=支付宝实时转账（需账号已开通「转账到支付宝账户」产品权限）
const transferOnline = ref(false)

const withdrawals = ref([])
const withdrawStatus = ref('APPLIED')
const withdrawLoading = ref(false)
const withdrawalsRef = ref(null)
const withdrawError = ref('')

const invoices = ref([])
const invoiceStatus = ref('APPLIED')
const invoiceLoading = ref(false)
const invoicesRef = ref(null)
const invoiceError = ref('')

function money(v) {
  return Number(v || 0).toFixed(2)
}

function shortTime(t) {
  return t ? String(t).replace('T', ' ').substring(0, 19) : ''
}

function wdStatusText(s) {
  return {
    APPLIED: '审核中',
    PROCESSING: '转账中',
    PAID: '已打款',
    FAILED: '转账失败',
    REJECTED: '已驳回'
  }[s] || s
}

function wdTagType(s) {
  return {
    APPLIED: 'warning',
    PROCESSING: 'primary',
    PAID: 'success',
    FAILED: 'danger',
    REJECTED: 'info'
  }[s] || 'info'
}

function invStatusText(s) {
  return { APPLIED: '待开票', ISSUED: '已开票', CANCELLED: '已红冲' }[s] || s
}

function invTagType(s) {
  return { APPLIED: 'warning', ISSUED: 'success', CANCELLED: 'info' }[s] || 'info'
}

async function loadWithdrawals(shouldScroll = false) {
  withdrawLoading.value = true
  withdrawError.value = ''
  try {
    const res = await adminWithdrawals(withdrawStatus.value || undefined)
    withdrawals.value = res.data || []
  } catch (e) {
    withdrawError.value = humanError(e, '提现列表加载失败，请稍后重试')
    withdrawals.value = []
  } finally {
    withdrawLoading.value = false
  }
  // 仅用户主动筛选/查询时滚动到提现表
  if (shouldScroll) await scrollToResult(withdrawalsRef)
}

async function loadInvoices(shouldScroll = false) {
  invoiceLoading.value = true
  invoiceError.value = ''
  try {
    const res = await adminInvoices(invoiceStatus.value || undefined)
    invoices.value = res.data || []
  } catch (e) {
    invoiceError.value = humanError(e, '发票列表加载失败，请稍后重试')
    invoices.value = []
  } finally {
    invoiceLoading.value = false
  }
  // 仅用户主动筛选/查询时滚动到发票表
  if (shouldScroll) await scrollToResult(invoicesRef)
}

function onTabChange(name) {
  if (name === 'withdraw') loadWithdrawals(true)
  else loadInvoices(true)
}

async function onAudit(row, approve) {
  if (approve) {
    // 打款模式由后端配置决定：
    // - 已开启线上转账(transferOnline)且商家设了收款支付宝账号 → 平台实时转账（凭证自动登记）
    // - 否则线下银企打款，流水号是这笔支出唯一可核对的证据，必填
    if (transferOnline.value && row.payeeAccount) {
      try {
        await ElMessageBox.confirm(
          `将实时转账 ¥${money(row.amount)} 至商家收款支付宝账号 ${row.payeeAccount}（凭支付宝转账单号入账，商家侧可见）。确认打款？`,
          '提现通过 · 支付宝转账',
          { type: 'warning', confirmButtonText: '确认转账', cancelButtonText: '取消' }
        )
      } catch (e) {
        return
      }
      const { value: remark } = await ElMessageBox.prompt('备注（可选）', '提现通过', {
        confirmButtonText: '提交',
        cancelButtonText: '跳过',
        inputPlaceholder: '备注（可选）'
      }).catch(() => ({ value: '' }))
      // 线上转账不传流水号：后端先落「转账中」，查单确认成功后才扣冻结额并登记转账单号
      await auditWithdrawal(row.id, true, remark || '支付宝实时转账打款', {})
      ElMessage.success('转账已发起，结果待确认（可稍后点「查询转账结果」）')
      await loadWithdrawals()
      return
    }
    const { value: serial } = await ElMessageBox.prompt(
      `请先线下打款 ¥${money(row.amount)} 至商家账户，再登记银行流水号（必填，商家侧可见）。`
        + (row.payeeAccount ? `商家收款支付宝：${row.payeeAccount}；` : '')
        + (transferOnline.value ? '' : '当前未开启支付宝线上转账（需「转账到支付宝账户」产品权限，个人账号不可签约）。'),
      '提现通过 · 线下打款登记',
      {
        confirmButtonText: '确认打款',
        cancelButtonText: '取消',
        inputPlaceholder: '如：B2026110112345678',
        inputValidator: (v) => (String(v || '').trim().length >= 6 ? true : '银行流水号至少 6 位')
      }
    ).catch(() => ({ value: null }))
    if (serial === null) return
    const { value: remark } = await ElMessageBox.prompt('备注（可选，如收款账户后四位）', '提现通过', {
      confirmButtonText: '提交',
      cancelButtonText: '跳过',
      inputPlaceholder: '备注（可选）'
    }).catch(() => ({ value: '' }))
    await auditWithdrawal(row.id, true, remark || '审核通过，已打款', { bankSerialNo: String(serial).trim() })
    ElMessage.success('已通过并登记打款凭证')
    await loadWithdrawals()
    return
  }
  const { value } = await ElMessageBox.prompt(
    `确认驳回提现单 ${row.withdrawalNo}？金额将解冻退回商家余额。`,
    '提现驳回',
    {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      inputPlaceholder: '备注（可选）'
    }
  ).catch(() => ({ value: null }))
  if (value === null) return
  await auditWithdrawal(row.id, false, value)
  ElMessage.success('已驳回，金额已解冻')
  await loadWithdrawals()
}

async function onQueryTransfer(row) {
  try {
    await ElMessageBox.confirm(
      `向支付宝查询提现单 ${row.withdrawalNo}（¥${money(row.amount)}）的转账结果？`
        + '查询成功会即时入账；仍在受理中则继续保持「转账中」并按退避重试。',
      '查询转账结果',
      { type: 'info', confirmButtonText: '查询', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  try {
    const res = await queryWithdrawalTransfer(row.id)
    const latest = (res && res.data) || {}
    if (latest.status === 'PAID') ElMessage.success('查询成功：已确认打款')
    else if (latest.status === 'FAILED') ElMessage.error('查询结果：转账失败，冻结额已退回商家余额')
    else ElMessage.info('渠道仍在受理中，请稍后再查')
  } catch (e) {
    ElMessage.error(humanError(e, '查询失败，请稍后重试'))
  }
  await loadWithdrawals()
  // 查询转账结果后把最新提现状态带回视口
  await scrollToResult(withdrawalsRef)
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
  // 打款模式：默认线下（个人账号无法签约转账产品），后端开启时才切到实时转账
  adminWithdrawMode()
    .then((res) => {
      transferOnline.value = !!(res && res.data && res.data.transferOnline)
    })
    .catch(() => { transferOnline.value = false })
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

.result-alert {
  margin-bottom: 10px;
}

.done {
  color: var(--text-4);
  font-size: 12px;
}

.muted-col {
  color: var(--text-4);
  font-size: 12px;
}

.payee {
  color: var(--text-2);
  font-size: 12px;
  margin-top: 2px;
}

.fail-reason {
  color: var(--brand-price);
  font-size: var(--fs-xs);
  line-height: 1.4;
}
</style>
