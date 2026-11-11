<template>
  <div class="admin-users">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="filters">
          <el-input
            v-model="keyword"
            placeholder="用户名 / 昵称"
            clearable
            style="width: 200px"
            @keyup.enter="reload"
          />
          <el-select v-model="roleFilter" placeholder="角色" clearable style="width: 130px" @change="reload">
            <el-option label="消费者" value="USER" />
            <el-option label="商家" value="MERCHANT" />
            <el-option label="管理员" value="ADMIN" />
          </el-select>
          <el-select v-model="statusFilter" placeholder="状态" clearable style="width: 130px" @change="reload">
            <el-option label="正常" value="1" />
            <el-option label="已禁用" value="0" />
          </el-select>
          <el-button type="primary" @click="reload">查询</el-button>
        </div>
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

      <el-table ref="tableRef" :data="rows" v-loading="loading" border stripe empty-text="暂无符合条件的用户">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="username" label="用户名" width="140" />
        <el-table-column prop="nickname" label="昵称" width="140" />
        <el-table-column prop="phone" label="手机号" width="140" />
        <el-table-column label="角色" width="100">
          <template #default="{ row }"
            ><el-tag>{{ row.roleText }}</el-tag></template
          >
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'danger'">
              {{ row.statusText }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="注册时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.role !== 'ADMIN'"
              link
              :type="row.status === 1 ? 'danger' : 'success'"
              @click="toggleStatus(row)"
            >
              {{ row.status === 1 ? '禁用' : '启用' }}
            </el-button>
            <span v-else class="muted">不可操作</span>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        style="margin-top: 10px; justify-content: flex-end"
        @current-change="() => load()"
      />
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminUsers, setUserStatus } from '@/api/admin'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'

const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const keyword = ref('')
const roleFilter = ref('')
const statusFilter = ref('')
const tableRef = ref(null)
const errorText = ref('')

/** 导出当前筛选条件下的用户列表 */
async function doExport() {
  const res = await adminUsers({
    keyword: keyword.value,
    role: roleFilter.value,
    status: statusFilter.value === '' ? null : Number(statusFilter.value),
    page: 1,
    size: 500
  })
  const n = exportCsv(
    '平台用户',
    [
      { prop: 'id', label: 'ID' },
      { prop: 'username', label: '用户名' },
      { prop: 'nickname', label: '昵称' },
      { prop: 'phone', label: '手机号' },
      { prop: (r) => r.roleText || r.role, label: '角色' },
      { prop: (r) => r.statusText || r.status, label: '状态' },
      { prop: 'createdAt', label: '注册时间' }
    ],
    res.data?.records || []
  )
  ElMessage.success(`已导出 ${n} 条`)
}

async function load({ scroll = false } = {}) {
  loading.value = true
  errorText.value = ''
  try {
    const res = await adminUsers({
      keyword: keyword.value,
      role: roleFilter.value,
      status: statusFilter.value === '' ? null : Number(statusFilter.value),
      page: page.value,
      size: size.value
    })
    rows.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (e) {
    errorText.value = humanError(e, '用户列表加载失败，请稍后重试')
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
  // 仅用户主动查询时滚动到用户表
  if (scroll) await scrollToResult(tableRef)
}

/** 筛选条件变化：回到第一页再查询，否则会停留在旧页码导致空列表 */
function reload() {
  page.value = 1
  load({ scroll: true })
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  const tip = next === 0 ? '确认禁用该用户？' : '确认启用该用户？'
  await ElMessageBox.confirm(tip, '提示', { type: 'warning' })
  await setUserStatus(row.id, next)
  ElMessage.success('已更新')
  load()
}

onMounted(load)
</script>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  margin-bottom: 16px;
}
.filters {
  display: flex;
  gap: 10px;
}
.result-alert {
  margin-bottom: 10px;
}
.muted {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
</style>
