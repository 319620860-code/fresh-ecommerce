<template>
  <div class="admin-merchants">
    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="auditFilter" @change="reload">
          <el-radio-button label="待审核" value="PENDING" />
          <el-radio-button label="已通过" value="APPROVED" />
          <el-radio-button label="已驳回" value="REJECTED" />
          <el-radio-button label="全部" value="" />
        </el-radio-group>
        <el-input v-model="keyword" placeholder="店铺名" clearable style="width: 200px" @keyup.enter="reload" />
        <el-button type="primary" @click="reload">查询</el-button>
        <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
      </div>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <el-table ref="tableRef" :data="rows" v-loading="loading" border stripe empty-text="暂无符合条件的商家">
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
        <el-table-column label="坐标" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.coordStatus === 'SWAPPED'" type="warning" size="small">已纠正</el-tag>
            <el-tag v-else-if="row.coordStatus && row.coordStatus !== 'OK' && row.coordStatus !== 'UNKNOWN'" type="danger" size="small">
              {{ coordText(row.coordStatus) }}
            </el-tag>
            <span v-else class="muted">正常</span>
          </template>
        </el-table-column>
        <el-table-column label="营业时段" width="150">
          <template #default="{ row }">
            <div class="m-sub">线上 {{ slotText(row.businessStart, row.businessEnd) }}</div>
            <div class="m-sub">到店 {{ slotText(row.offlineStart, row.offlineEnd) }}</div>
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
        @current-change="() => load()"
      />
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminMerchants, auditMerchant, setMerchantColdChain, adminMerchantQuality } from '@/api/admin'
import { exportCsv } from '@/utils/exportCsv'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'

const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const auditFilter = ref('PENDING')
const keyword = ref('')
const tableRef = ref(null)
const errorText = ref('')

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
      { prop: (r) => slotText(r.businessStart, r.businessEnd), label: '线上时段' },
      { prop: (r) => slotText(r.offlineStart, r.offlineEnd), label: '到店时段' },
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

const coordTextMap = { SWAPPED: '已纠正', MISSING: '缺坐标', OUT_OF_RANGE: '越界' }
function coordText(s) {
  return coordTextMap[s] || s
}

/** 时段展示：后端 LocalTime 可能是 08:00 或 08:00:00；空时段统一「以门店公告为准」 */
const hhmm = (v) => (v ? String(v).slice(0, 5) : '')
function slotText(start, end) {
  return start && end ? `${hhmm(start)}–${hhmm(end)}` : '以门店公告为准'
}

const qualityCodeText = {
  COORD_MISSING: '坐标缺失',
  COORD_SWAPPED: '经纬度互换',
  COORD_OUT_OF_RANGE: '坐标越界',
  HOURS_EMPTY: '半小时达时段为空',
  RADIUS_MISSING: '配送半径缺失'
}

async function load({ scroll = false } = {}) {
  loading.value = true
  errorText.value = ''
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
    errorText.value = humanError(e, '商家列表加载失败，请稍后重试')
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
  // 仅用户主动筛选/查询时滚动到商家表
  if (scroll) await scrollToResult(tableRef)
}

/** 筛选条件变化：回到第一页再查询，避免停留在旧页码 */
function reload() {
  page.value = 1
  load({ scroll: true })
}

async function audit(row, action) {
  let remark = ''
  if (action === 'reject') {
    const { value } = await ElMessageBox.prompt('驳回原因', '驳回商家', { inputType: 'textarea' })
    remark = value
  } else {
    // 审核通过前先跑主数据闸门：阻断项直接展示，避免脏门店上线
    const res = await adminMerchantQuality(row.id)
    const q = res.data || {}
    const tips = (q.checks || []).map(
      (c) => `${c.severity === 'BLOCK' ? '阻断' : '警告'}·${qualityCodeText[c.checkCode] || c.checkCode}：${c.detail}`
    )
    if (q.coordCorrected) {
      tips.unshift(`经纬度疑似互换，已自动对调为 ${q.latitude}, ${q.longitude}`)
    }
    if (q.blocking) {
      await ElMessageBox.alert(
        `门店主数据校验存在阻断项，无法通过审核：${tips.join('；') || q.blockingText}`,
        '主数据校验未通过',
        { type: 'error', confirmButtonText: '知道了' }
      )
      await load()
      return
    }
    await ElMessageBox.confirm(
      `确认通过商家「${row.shopName}」？${tips.length ? ' 校验提示：' + tips.join('；') : ''}`,
      '提示',
      { type: 'success' }
    )
  }
  await auditMerchant(row.id, action, remark)
  ElMessage.success('已处理')
  await load()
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
  await load()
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
.result-alert {
  margin-bottom: 10px;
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
