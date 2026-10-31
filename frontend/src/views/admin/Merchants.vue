<template>
  <div class="admin-merchants">
    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="auditFilter" @change="load">
          <el-radio-button label="待审核" value="PENDING" />
          <el-radio-button label="已通过" value="APPROVED" />
          <el-radio-button label="已驳回" value="REJECTED" />
          <el-radio-button label="全部" value="" />
        </el-radio-group>
        <el-input v-model="keyword" placeholder="店铺名" clearable style="width: 200px" @keyup.enter="load" />
        <el-button type="primary" @click="load">查询</el-button>
        <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column label="店铺" min-width="200">
          <template #default="{ row }">
            <div class="m-cell">
              <span class="m-logo">{{ row.logo }}</span>
              <div>
                <div class="m-name">{{ row.shopName }}</div>
                <div class="m-sub">@{{ row.username }}</div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="contactName" label="联系人" width="100" />
        <el-table-column prop="contactPhone" label="电话" width="130" />
        <el-table-column prop="address" label="地址" min-width="180" show-overflow-tooltip />
        <el-table-column label="冷链" width="80">
          <template #default="{ row }">
            <el-tag v-if="row.coldChainCertified === 1" type="success">有资质</el-tag>
            <span v-else class="muted">无</span>
          </template>
        </el-table-column>
        <el-table-column label="审核状态" width="100">
          <template #default="{ row }">
            <el-tag :type="auditType(row.auditStatus)">{{ row.auditStatusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <template v-if="row.auditStatus === 'PENDING'">
              <el-button link type="success" @click="audit(row, 'approve')">通过</el-button>
              <el-button link type="danger" @click="audit(row, 'reject')">驳回</el-button>
            </template>
            <template v-else-if="row.auditStatus === 'APPROVED'">
              <el-button link type="primary" @click="toggleCold(row)">
                {{ row.coldChainCertified === 1 ? '取消冷链' : '认证冷链' }}
              </el-button>
            </template>
            <span v-else class="muted">已处理</span>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        style="margin-top: 16px; justify-content: flex-end"
        @current-change="load"
      />
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminMerchants, auditMerchant, setMerchantColdChain } from '@/api/admin'
import { exportCsv } from '@/utils/exportCsv'

const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const auditFilter = ref('PENDING')
const keyword = ref('')

/** 导出当前筛选条件下的商家列表 */
async function doExport() {
  const res = await adminMerchants({
    auditStatus: auditFilter.value || '',
    keyword: keyword.value,
    page: 1,
    size: 500
  })
  const n = exportCsv(
    '平台商家',
    [
      { prop: 'id', label: 'ID' },
      { prop: 'shopName', label: '店铺名' },
      { prop: 'username', label: '账号' },
      { prop: (r) => r.auditStatusText || r.auditStatus, label: '审核状态' },
      { prop: 'createdAt', label: '入驻时间' }
    ],
    res.data?.records || []
  )
  ElMessage.success(`已导出 ${n} 条`)
}

const auditTypeMap = { PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger' }
function auditType(s) {
  return auditTypeMap[s] || 'info'
}

async function load() {
  loading.value = true
  try {
    const res = await adminMerchants({
      auditStatus: auditFilter.value || '',
      keyword: keyword.value,
      page: page.value,
      size: size.value
    })
    rows.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (e) {
    console.warn('[admin/Merchants] 商家列表加载失败', e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

async function audit(row, action) {
  let remark = ''
  if (action === 'reject') {
    const { value } = await ElMessageBox.prompt('驳回原因', '驳回商家', { inputType: 'textarea' })
    remark = value
  } else {
    await ElMessageBox.confirm(`确认通过商家「${row.shopName}」？`, '提示', { type: 'success' })
  }
  await auditMerchant(row.id, action, remark)
  ElMessage.success('已处理')
  load()
}

async function toggleCold(row) {
  const next = row.coldChainCertified === 1 ? 0 : 1
  await ElMessageBox.confirm(
    next === 1
      ? `确认认证「${row.shopName}」的冷链资质？认证后商品页会展示冷链认证标识。`
      : `确认取消「${row.shopName}」的冷链资质？取消后商品页不再展示冷链认证标识。`,
    '冷链资质',
    { type: 'warning' }
  )
  await setMerchantColdChain(row.id, next)
  ElMessage.success(next === 1 ? '已认证' : '已取消')
  load()
}

onMounted(load)
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: 12px;
  align-items: center;
  margin-bottom: 16px;
}
.m-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}
.m-logo {
  font-size: 22px;
}
.m-name {
  font-weight: 600;
}
.m-sub {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
.muted {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
</style>
