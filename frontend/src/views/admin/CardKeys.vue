<template>
  <div class="admin-cardkeys">
    <header class="page-head">
      <div>
        <p>按批次生成卡密（会员激活码 / 积分卡 / 专享券卡），一码一用。停用批次会把批内未兑换的码全部作废，已兑换的码保留核销痕迹。</p>
      </div>
      <el-button type="primary" @click="openCreate">新建批次</el-button>
    </header>

    <el-card shadow="never" v-loading="loading">
      <el-table :data="batches" size="default" empty-text="还没有卡密批次：点右上角「生成批次」创建第一批卡密">
        <el-table-column prop="batchNo" label="批次号" min-width="150" show-overflow-tooltip />
        <el-table-column prop="name" label="批次名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="权益" min-width="150">
          <template #default="{ row }">
            <el-tag size="small" :type="benefitTag(row.benefitType)" effect="plain">{{ row.benefitText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="生成" width="70" prop="total" />
        <el-table-column label="已兑换" width="80" prop="used" />
        <el-table-column label="未使用" width="80" prop="unused" />
        <el-table-column label="已作废" width="80" prop="revoked" />
        <el-table-column label="已过期" width="80" prop="expired" />
        <el-table-column label="兑换有效期" min-width="190">
          <template #default="{ row }">{{ row.startAt }} ~ {{ row.endAt }}</template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
              {{ row.status === 1 ? '启用' : '已停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button size="small" text @click="viewCodes(row)">查看卡密</el-button>
            <el-button
              v-if="row.status === 1"
              size="small"
              text
              type="danger"
              @click="onRevokeBatch(row)"
            >停用</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        class="pager"
        layout="total, prev, pager, next"
        :total="batchTotal"
        :page-size="batchSize"
        :current-page="batchPage"
        @current-change="(p) => { batchPage = p; loadBatches() }"
      />
    </el-card>

    <el-card shadow="never" class="code-card" v-loading="codeLoading">
      <div class="page-head">
        <div>
          <h3 class="sub-title">卡密明细</h3>
          <p>{{ codeFilter.batchId ? '当前批次的码' : '全部批次的码' }}，可按状态筛选。已兑换的码不可作废。</p>
        </div>
        <div class="filters">
          <el-select v-model="codeFilter.batchId" placeholder="全部批次" clearable size="default" @change="loadCodes">
            <el-option v-for="b in batches" :key="b.id" :label="`${b.batchNo} ${b.name}`" :value="b.id" />
          </el-select>
          <el-select v-model="codeFilter.status" placeholder="全部状态" clearable size="default" @change="loadCodes">
            <el-option label="未兑换" value="UNUSED" />
            <el-option label="已兑换" value="USED" />
            <el-option label="已作废" value="REVOKED" />
            <el-option label="已过期" value="EXPIRED" />
          </el-select>
          <el-button size="default" @click="loadCodes">刷新</el-button>
        </div>
      </div>
      <el-table :data="codes" size="default" empty-text="该批次暂无卡密：切换批次，或先在上方生成卡密批次">
        <el-table-column label="卡密" min-width="200">
          <template #default="{ row }"><span class="code-text">{{ row.code }}</span></template>
        </el-table-column>
        <el-table-column prop="batchName" label="批次" min-width="150" show-overflow-tooltip />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" size="small">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="兑换人" width="120">
          <template #default="{ row }">{{ row.redeemedBy || '—' }}</template>
        </el-table-column>
        <el-table-column label="兑换时间" min-width="160">
          <template #default="{ row }">{{ row.redeemedAt || '—' }}</template>
        </el-table-column>
        <el-table-column prop="expireAt" label="到期时间" min-width="160" />
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button size="small" text @click="copyCode(row)">复制</el-button>
            <el-button
              v-if="row.status === 'UNUSED'"
              size="small"
              text
              type="danger"
              @click="onRevokeCode(row)"
            >作废</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        class="pager"
        layout="total, prev, pager, next"
        :total="codeTotal"
        :page-size="codeSize"
        :current-page="codePage"
        @current-change="(p) => { codePage = p; loadCodes() }"
      />
    </el-card>

    <el-dialog v-model="dialogVisible" title="新建卡密批次" width="560px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="106px">
        <el-form-item label="批次号" prop="batchNo">
          <el-input v-model="form.batchNo" maxlength="32" placeholder="如 CARD-VIP-Y2611" />
          <span class="form-tip">字母/数字/下划线/短横线，4-32 位，重复会被拒绝</span>
        </el-form-item>
        <el-form-item label="批次名称" prop="name">
          <el-input v-model="form.name" maxlength="30" show-word-limit placeholder="如 金卡会员季卡激活码" />
        </el-form-item>
        <el-form-item label="权益类型">
          <el-radio-group v-model="form.benefitType">
            <el-radio value="MEMBER">会员激活</el-radio>
            <el-radio value="POINTS">积分</el-radio>
            <el-radio value="COUPON">优惠券</el-radio>
          </el-radio-group>
        </el-form-item>
        <template v-if="form.benefitType === 'MEMBER'">
          <el-form-item label="会员等级">
            <el-select v-model="form.memberLevelId" placeholder="选择激活的等级">
              <el-option v-for="l in levelOptions" :key="l.id" :label="l.name" :value="l.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="有效天数">
            <el-input-number v-model="form.durationDays" :min="1" :max="3650" />
            <span class="form-tip">兑换后按「未到期则顺延」累加到期时间</span>
          </el-form-item>
        </template>
        <el-form-item v-if="form.benefitType === 'POINTS'" label="积分数量">
          <el-input-number v-model="form.points" :min="1" :max="1000000" />
        </el-form-item>
        <el-form-item v-if="form.benefitType === 'COUPON'" label="券模板">
          <el-select v-model="form.couponTemplateId" placeholder="选择要发放的券">
            <el-option v-for="t in templates" :key="t.id" :label="`${t.name}（${t.type === 'DISCOUNT' ? '折扣券' : '满减券'}）`" :value="t.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="码前缀" prop="codePrefix">
          <el-input v-model="form.codePrefix" maxlength="3" placeholder="3 位大写字母，如 VIP" />
          <span class="form-tip">最终码形如 VIP-3H9K-M2Q4-7XRJ-8TNP，码体不含易混字母 I L O U</span>
        </el-form-item>
        <el-form-item label="生成数量">
          <el-input-number v-model="form.quantity" :min="1" :max="2000" />
          <span class="form-tip">单批最多 2000 个</span>
        </el-form-item>
        <el-form-item label="码有效期">
          <el-input-number v-model="form.validDays" :min="1" :max="3650" />
          <span class="form-tip">自创建日起 N 天内可兑换</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" maxlength="100" show-word-limit placeholder="渠道/用途，如 双十一直播间赠品" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSave">生成卡密</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminCouponList } from '@/api/admin'
import {
  adminCardKeyBatches, adminCardKeyBatchCreate, adminCardKeyBatchRevoke,
  adminCardKeyCodes, adminCardKeyCodeRevoke
} from '@/api/cardkey'

// 会员等级与种子数据同口径（member_level：1 普通 / 2 银卡 / 3 金卡）
const levelOptions = [
  { id: 1, name: '普通会员' },
  { id: 2, name: '银卡会员' },
  { id: 3, name: '金卡会员' }
]

const batches = ref([])
const batchTotal = ref(0)
const batchPage = ref(1)
const batchSize = 10
const loading = ref(false)

const codes = ref([])
const codeTotal = ref(0)
const codePage = ref(1)
const codeSize = 20
const codeLoading = ref(false)
const codeFilter = reactive({ batchId: null, status: '' })

const templates = ref([])
const dialogVisible = ref(false)
const saving = ref(false)
const formRef = ref(null)
const form = reactive({
  batchNo: '',
  name: '',
  benefitType: 'MEMBER',
  memberLevelId: 3,
  durationDays: 30,
  points: 500,
  couponTemplateId: null,
  codePrefix: 'VIP',
  quantity: 50,
  validDays: 90,
  remark: ''
})
const rules = {
  batchNo: [
    { required: true, message: '请填写批次号', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9_-]{4,32}$/, message: '字母/数字/下划线/短横线，4-32 位', trigger: 'blur' }
  ],
  name: [{ required: true, message: '请填写批次名称', trigger: 'blur' }],
  codePrefix: [{ pattern: /^[A-Z]{3}$/, message: '必须是 3 位大写字母', trigger: 'blur' }]
}

async function loadBatches() {
  loading.value = true
  try {
    const res = await adminCardKeyBatches({ current: batchPage.value, size: batchSize })
    const page = res.data || {}
    batches.value = page.records || []
    batchTotal.value = page.total || 0
  } finally {
    loading.value = false
  }
}

async function loadCodes() {
  codeLoading.value = true
  try {
    const params = { current: codePage.value, size: codeSize }
    if (codeFilter.batchId) params.batchId = codeFilter.batchId
    if (codeFilter.status) params.status = codeFilter.status
    const res = await adminCardKeyCodes(params)
    const page = res.data || {}
    codes.value = page.records || []
    codeTotal.value = page.total || 0
  } finally {
    codeLoading.value = false
  }
}

function viewCodes(row) {
  codeFilter.batchId = row.id
  codeFilter.status = ''
  codePage.value = 1
  loadCodes()
}

function openCreate() {
  dialogVisible.value = true
}

async function onSave() {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    saving.value = true
    try {
      const payload = { ...form, codePrefix: String(form.codePrefix || '').toUpperCase() }
      const res = await adminCardKeyBatchCreate(payload)
      ElMessage.success(`已生成 ${(res.data && res.data.total) || 0} 个卡密`)
      dialogVisible.value = false
      batchPage.value = 1
      await Promise.all([loadBatches(), loadCodes()])
    } finally {
      saving.value = false
    }
  })
}

async function onRevokeBatch(row) {
  try {
    await ElMessageBox.confirm(
      `停用批次 ${row.batchNo} 会作废批内 ${row.unused} 个未兑换码，已兑换的码不受影响。是否继续？`,
      '停用批次',
      { type: 'warning', confirmButtonText: '停用并作废', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  const res = await adminCardKeyBatchRevoke(row.id)
  ElMessage.success(`已作废 ${(res.data && res.data.revoked) || 0} 个卡密`)
  await Promise.all([loadBatches(), loadCodes()])
}

async function onRevokeCode(row) {
  await adminCardKeyCodeRevoke(row.id)
  ElMessage.success('该卡密已作废')
  await Promise.all([loadBatches(), loadCodes()])
}

async function copyCode(row) {
  try {
    await navigator.clipboard.writeText(row.code)
    ElMessage.success('卡密已复制')
  } catch (e) {
    ElMessage.info(`卡密：${row.code}`)
  }
}

const benefitTag = (t) => (t === 'MEMBER' ? 'warning' : t === 'POINTS' ? 'success' : 'primary')
const statusTag = (s) => (s === 'USED' ? 'success' : s === 'REVOKED' ? 'info' : s === 'EXPIRED' ? 'danger' : 'warning')

onMounted(async () => {
  await Promise.all([loadBatches(), loadCodes()])
  try {
    const res = await adminCouponList()
    templates.value = (res.data || []).filter((t) => t.status === 1)
  } catch (e) {
    templates.value = []
  }
})
</script>

<style scoped>
.admin-cardkeys {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}
.page-head h2 {
  margin: 0 0 4px;
  font-size: var(--fs-xl);
}
.page-head p {
  margin: 0;
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.sub-title {
  margin: 0 0 4px;
  font-size: var(--fs-lg);
}
.code-card {
  margin-top: 4px;
}
.filters {
  display: flex;
  gap: 10px;
  align-items: center;
}
.code-text {
  font-family: Menlo, Consolas, monospace;
  letter-spacing: 1px;
  color: var(--brand-accent);
}
.pager {
  margin-top: 14px;
  justify-content: flex-end;
}
.form-tip {
  margin-left: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
</style>
