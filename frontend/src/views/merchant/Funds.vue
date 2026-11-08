<template>
  <div class="merchant-funds">
    <el-row :gutter="14" class="stat-row">
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat">
          <div class="stat-label">可提现余额</div>
          <div class="stat-value primary">¥{{ money(funds.balance) }}</div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat">
          <div class="stat-label">提现审核中</div>
          <div class="stat-value">¥{{ money(funds.frozenBalance) }}</div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat">
          <div class="stat-label">累计结算（已扣佣）</div>
          <div class="stat-value">¥{{ money(funds.totalSettled) }}</div>
        </el-card>
      </el-col>
      <el-col :xs="12" :sm="6">
        <el-card shadow="never" class="stat">
          <div class="stat-label">累计平台佣金</div>
          <div class="stat-value muted">¥{{ money(funds.totalCommission) }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never">
      <div class="head">
        <span class="hint"
          >订单确认收货后自动结算：(实付 − 已退款 − 平台赔付) × (1 − {{ rateText }}) 计入可提现余额；已结算订单退款按同比例冲回。
          平台佣金按结算净额计提；履约费当前由平台承担（费率 0，不单独扣款），后续如开征会在账单中单列科目。</span
        >
        <el-button type="primary" @click="openWithdraw">申请提现</el-button>
      </div>

      <el-alert
        v-if="loadErrorText"
        class="load-error"
        :title="loadErrorText"
        type="error"
        :closable="false"
        show-icon
      />

      <el-alert
        class="account-bar"
        :type="funds.withdrawAccount ? 'success' : 'warning'"
        :closable="false"
        show-icon
      >
        <template #title>
          <span>
            提现收款账户：{{
              funds.withdrawAccount || '未设置（平台将走线下打款登记，到账较慢）'
            }}
          </span>
          <el-button link type="primary" size="small" @click="openAccount">设置 / 修改</el-button>
        </template>
      </el-alert>

      <el-tabs v-model="tab">
        <el-tab-pane label="结算流水" name="settle">
          <el-table :data="settlements" v-loading="loading" border stripe max-height="460" :empty-text="settleFailed ? '结算流水加载失败，请重试' : '暂无结算流水：所选时间内没有成交结算，可放宽日期范围'">
            <el-table-column prop="orderNo" label="订单号" width="220" />
            <el-table-column label="类型" width="110">
              <template #default="{ row }">
                <el-tag :type="row.type === 'SETTLE' ? 'success' : 'warning'" size="small">{{
                  row.type === 'SETTLE' ? '结算入账' : '退款冲回'
                }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="金额" width="120" align="right">
              <template #default="{ row }">
                <span :class="Number(row.amount) >= 0 ? 'plus' : 'minus'"
                  >{{ Number(row.amount) >= 0 ? '+' : '' }}{{ money(row.amount) }}</span
                >
              </template>
            </el-table-column>
            <el-table-column label="佣金" width="110" align="right">
              <template #default="{ row }">¥{{ money(row.commission) }}</template>
            </el-table-column>
            <el-table-column label="记账后余额" width="130" align="right">
              <template #default="{ row }">¥{{ money(row.balanceAfter) }}</template>
            </el-table-column>
            <el-table-column prop="remark" label="说明" min-width="180" show-overflow-tooltip />
            <el-table-column label="时间" width="170">
              <template #default="{ row }">{{ shortTime(row.createdAt) }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="提现记录" name="withdraw">
          <el-table :data="withdrawals" border stripe max-height="460" :empty-text="withdrawFailed ? '提现记录加载失败，请重试' : '暂无提现记录：可点「申请提现」提交首笔申请'">
            <el-table-column prop="withdrawalNo" label="提现单号" width="220" />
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
            <el-table-column prop="remark" label="收款备注" min-width="140" show-overflow-tooltip />
            <el-table-column prop="auditRemark" label="审核备注" min-width="140" show-overflow-tooltip />
            <el-table-column label="打款凭证" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">
                <div v-if="row.bankSerialNo">
                  <div>流水号 {{ row.bankSerialNo }}</div>
                  <div class="muted">{{ shortTime(row.paidAt) }}</div>
                </div>
                <span v-else class="muted">待平台登记</span>
              </template>
            </el-table-column>
            <el-table-column label="申请时间" width="170">
              <template #default="{ row }">{{ shortTime(row.applyTime) }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog v-model="accountVisible" title="提现收款支付宝账号" width="440px">
      <el-form label-width="92px">
        <el-form-item label="支付宝账号">
          <el-input
            v-model="accountInput"
            placeholder="手机号 / 邮箱 / 2088 开头用户 ID"
            maxlength="64"
            clearable
          />
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="设置后平台审核通过时自动实时转账到该支付宝账户；留空则走线下打款登记模式。"
      />
      <template #footer>
        <el-button @click="accountVisible = false">取消</el-button>
        <el-button type="primary" :loading="accountSaving" @click="saveAccount">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="withdrawVisible" title="申请提现" width="460px">
      <el-form label-width="92px">
        <el-form-item label="可提现">¥{{ money(funds.balance) }}</el-form-item>
        <el-form-item label="收款账户">
          <span :class="funds.withdrawAccount ? '' : 'account-warn'">{{
            funds.withdrawAccount || '未设置，建议先设置收款支付宝账号'
          }}</span>
        </el-form-item>
        <el-form-item label="提现金额">
          <el-input-number
            v-model="withdrawAmount"
            :min="0.01"
            :max="wdMax"
            :precision="2"
            :step="10"
          />
        </el-form-item>
        <el-form-item label="收款备注">
          <el-input v-model="withdrawRemark" placeholder="如：对公账户 6222 **** 1234" maxlength="100" />
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="申请后金额立即冻结，平台审核通过后打款；驳回则解冻退回可提现余额。"
      />
      <template #footer>
        <el-button @click="withdrawVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitWithdraw">提交申请</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  merchantFunds,
  merchantSettlements,
  merchantWithdrawals,
  merchantWithdraw,
  setWithdrawAccount
} from '@/api/merchant'
import { WITHDRAW_STATUS, label } from '@/utils/labels'

const funds = ref({ balance: 0, frozenBalance: 0, totalSettled: 0, totalCommission: 0 })
const settlements = ref([])
const withdrawals = ref([])
const loading = ref(false)
const fundsFailed = ref(false)
const settleFailed = ref(false)
const withdrawFailed = ref(false)
const tab = ref('settle')

const accountVisible = ref(false)
const accountInput = ref('')
const accountSaving = ref(false)

const withdrawVisible = ref(false)
const withdrawAmount = ref(0.01)
const withdrawRemark = ref('')
const submitting = ref(false)

const rateText = computed(() => {
  const r = Number(funds.value.commissionRate || 0)
  return `${(r * 100).toFixed(r * 100 % 1 === 0 ? 0 : 1)}%`
})

// max 必须始终 ≥ min(0.01)，否则 ElementPlus 抛 [InputNumber] min should not be greater than max：
// 余额为 0 或接口未返回时旧的 `Number(funds.balance) || 0` 会让 max=0 < min，弹窗一打开就报错
const wdMax = computed(() => Math.max(0.01, Number(funds.value.balance) || 0))

function money(v) {
  return Number(v || 0).toFixed(2)
}

function shortTime(t) {
  return t ? String(t).replace('T', ' ').substring(0, 19) : ''
}

function wdStatusText(s) {
  return label(WITHDRAW_STATUS, s)
}

function wdTagType(s) {
  return {
    APPLIED: 'warning', PROCESSING: 'warning', PAID: 'success',
    FAILED: 'danger', REJECTED: 'danger'
  }[s] || 'info'
}

async function load() {
  loading.value = true
  try {
    // allSettled：余额/结算/提现三个接口互不依赖，任一失败不应清空另外两组数据
    const [f, s, w] = await Promise.allSettled([
      merchantFunds(),
      merchantSettlements(100),
      merchantWithdrawals()
    ])
    fundsFailed.value = f.status === 'rejected'
    settleFailed.value = s.status === 'rejected'
    withdrawFailed.value = w.status === 'rejected'
    if (f.status === 'fulfilled') funds.value = f.value.data || funds.value
    settlements.value = s.status === 'fulfilled' ? s.value.data || [] : []
    withdrawals.value = w.status === 'fulfilled' ? w.value.data || [] : []
    if (fundsFailed.value || settleFailed.value || withdrawFailed.value) {
      console.warn('[merchant/Funds] 部分资金数据加载失败', f, s, w)
    }
  } finally {
    loading.value = false
  }
}

/** 失败与空数据必须区分：接口挂了不能显示成「暂无流水」，否则商家会误判没有结算/提现记录 */
const loadErrorText = computed(() => {
  const parts = []
  if (fundsFailed.value) parts.push('余额汇总')
  if (settleFailed.value) parts.push('结算流水')
  if (withdrawFailed.value) parts.push('提现记录')
  return parts.length ? `${parts.join('、')}加载失败，请检查网络后重试` : ''
})

function openWithdraw() {
  withdrawAmount.value = Math.max(0.01, Number(funds.value.balance || 0))
  withdrawRemark.value = ''
  withdrawVisible.value = true
}

function openAccount() {
  accountInput.value = funds.value.withdrawAccount || ''
  accountVisible.value = true
}

async function saveAccount() {
  accountSaving.value = true
  try {
    await setWithdrawAccount(accountInput.value.trim())
    ElMessage.success(accountInput.value.trim() ? '收款账户已保存' : '收款账户已清除')
    accountVisible.value = false
    await load()
  } catch (e) {
    console.warn('[merchant/Funds] 收款账户保存失败', e)
  } finally {
    accountSaving.value = false
  }
}

async function submitWithdraw() {
  if (Number(funds.value.balance || 0) < 0.01) {
    ElMessage.warning('可提现余额不足，暂无法申请提现')
    return
  }
  if (!withdrawAmount.value || Number(withdrawAmount.value) < 0.01) {
    ElMessage.warning('提现金额至少 0.01 元')
    return
  }
  // 资金出账属破坏性操作：二次确认明确金额与到账账户，避免误触全额提现
  try {
    await ElMessageBox.confirm(
      `确认申请提现 ¥${Number(withdrawAmount.value).toFixed(2)}？${
        funds.value.withdrawAccount
          ? '审核通过后将自动转账至收款支付宝账号 ' + funds.value.withdrawAccount
          : '平台将线下打款，建议先设置收款支付宝账号加快到账'
      }，提交后金额立即冻结。`,
      '确认提现',
      { type: 'warning', confirmButtonText: '确认提现', cancelButtonText: '再想想' }
    )
  } catch (e) {
    return
  }
  submitting.value = true
  try {
    await merchantWithdraw({ amount: withdrawAmount.value, remark: withdrawRemark.value })
    ElMessage.success('提现申请已提交，等待平台审核')
    withdrawVisible.value = false
    tab.value = 'withdraw'
    await load()
  } catch (e) {
    console.warn('[merchant/Funds] 提现申请失败', e)
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.merchant-funds {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.load-error { margin-bottom: 12px; }

.stat-row {
  row-gap: 14px;
}

.stat {
  border-radius: var(--radius-md);
}

.stat-label {
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-bottom: 6px;
}

.stat-value {
  font-size: var(--fs-xl);
  font-weight: 500;
  color: var(--text-1);
}

.stat-value.primary {
  color: var(--brand-price);
}

.stat-value.muted {
  color: var(--text-2);
}

.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 6px;
}

.hint {
  color: var(--text-4);
  font-size: 12px;
}

.plus {
  color: var(--el-color-success);
}

.minus {
  color: var(--el-color-danger);
}

.account-bar {
  margin-bottom: 10px;
  border-radius: var(--radius-sm);
}

.account-warn {
  color: var(--el-color-warning);
}
</style>
