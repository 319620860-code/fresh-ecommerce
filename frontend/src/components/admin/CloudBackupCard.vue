<template>
  <el-card shadow="hover" class="cloud-backup-card">
    <template #header>
      <div class="cb-head">
        <span class="cb-title">云端备份与恢复</span>
        <span class="cb-sub">WorkBuddy 云服务 · 快照存于云数据库（按账号隔离）</span>
      </div>
    </template>

    <!-- 未登录：WorkBuddy 账号登录入口 -->
    <template v-if="!session">
      <div class="cb-login">
        <div class="cb-desc">
          云端备份使用 WorkBuddy 云服务身份。登录后可把平台当前全量数据（商品/订单/用户等）
          备份为云端快照，并可随时覆盖式恢复到任意一份历史快照。
        </div>
        <el-button type="primary" :loading="logging" @click="loginWithWorkBuddy">
          使用 WorkBuddy 登录
        </el-button>
      </div>
    </template>

    <!-- 已登录：备份 / 快照列表 / 恢复 -->
    <template v-else>
      <el-alert
        v-if="backendUnsupported"
        class="cb-warn"
        type="warning"
        :closable="false"
        show-icon
        title="当前后端未提供整库快照接口"
        description="/api/system/export 与 /api/system/import 只在演示镜像（Node 内存态）上实现；Spring Boot + MySQL 后端请用 sql/ 目录下的导出与重建脚本备份。"
      />
      <div class="cb-session">
        <span class="cb-user">{{ session.user?.name || 'WorkBuddy 用户' }}</span>
        <el-button link type="primary" @click="refreshList">刷新</el-button>
        <el-button link type="info" @click="signOut">退出云登录</el-button>
        <el-button type="primary" :loading="backing" :disabled="backendUnsupported" @click="backupNow">备份当前数据到云端</el-button>
      </div>

      <el-table :data="snapshots" size="small" style="width: 100%; margin-top: 12px" empty-text="暂无云端快照，点击上方按钮创建第一份备份">
        <el-table-column prop="id" label="#" width="64" />
        <el-table-column prop="label" label="快照" min-width="200" show-overflow-tooltip />
        <el-table-column label="种子版本" width="90">
          <template #default="{ row }">{{ row.seed_version ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="大小" width="90">
          <template #default="{ row }">{{ formatSize(row.size_bytes) }}</template>
        </el-table-column>
        <el-table-column label="备份时间" width="170">
          <template #default="{ row }">{{ formatTime(row.created_at) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="warning" plain :disabled="backendUnsupported" :loading="restoringId === row.id" @click="restore(row)">
              恢复
            </el-button>
            <el-button size="small" type="danger" plain :loading="deletingId === row.id" @click="removeSnapshot(row)">
              删除
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </el-card>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { cloud } from '@/config/cloud'
import request from '@/api/request'
import { humanError } from '@/utils/error'

const session = ref(null)
const snapshots = ref([])
const logging = ref(false)
const backing = ref(false)
const restoringId = ref(null)
const deletingId = ref(null)
// 整库快照是镜像专有接口（Spring Boot + MySQL 后端没有 /api/system/export|import）
const backendUnsupported = ref(false)

/** 401/404 = 这条路由在当前后端不存在，与「真的没权限/真的失败」要分开表述 */
function isMissingRoute(e) {
  const s = e?.response?.status
  return s === 401 || s === 404
}

onMounted(async () => {
  // 登录回调成功回到本页时给出提示
  if (sessionStorage.getItem('cloud_backup_login_ok')) {
    sessionStorage.removeItem('cloud_backup_login_ok')
    ElMessage.success('WorkBuddy 云端登录成功')
  }
  const { data, error } = await cloud.auth.getSession()
  if (!error && data) {
    session.value = data
    await refreshList()
  }
})

/** 发起 WorkBuddy 账号登录：redirectTo 必须是站点根路径，业务参数（sharecode）保留 */
async function loginWithWorkBuddy() {
  logging.value = true
  try {
    const back = new URL(location.href)
    back.pathname = '/'
    for (const key of ['code', 'state', 'provider']) back.searchParams.delete(key)
    const { data, error } = await cloud.auth.signInWithOAuth({
      provider: 'workbuddy',
      redirectTo: back.toString(),
    })
    if (error) {
      ElMessage.error(error.message || '登录发起失败，请稍后重试')
      return
    }
    location.assign(data.url) // 同标签页跳转（PKCE proof 在本页 sessionStorage）
  } finally {
    logging.value = false
  }
}

async function refreshList() {
  const { data, error } = await cloud.database
    .from('app_snapshots')
    .select('id,label,seed_version,size_bytes,created_at')
    .order('created_at', { ascending: false })
    .limit(10)
  if (error) {
    ElMessage.error(`读取云端快照失败：${error.message || '请检查云服务状态'}`)
    return
  }
  snapshots.value = data || []
}

/** 备份：先取平台全量导出（脱敏），再整包写入云数据库 */
async function backupNow() {
  backing.value = true
  try {
    // silent：Spring Boot 后端没有这条路由会回 401，非 silent 的 401 会清掉本地会话，
    // 把正在备份的管理员踢到登录页——降级成「本后端不支持」的提示，而不是断登录。
    const res = await request.get('/system/export', { timeout: 60000, silent: true })
    const state = res && res.data ? res.data : null
    if (!state) throw new Error('导出结果为空')
    const json = JSON.stringify(state)
    const label = `手动备份 ${new Date().toLocaleString('zh-CN', { hour12: false })}`
    const { error } = await cloud.database.from('app_snapshots').insert({
      label,
      seed_version: state.seedVersion ?? null,
      payload: state,
      size_bytes: json.length,
      owner_name: session.value?.user?.name ?? null,
    })
    if (error) throw error
    ElMessage.success('已备份到云端')
    await refreshList()
  } catch (e) {
    if (isMissingRoute(e)) {
      backendUnsupported.value = true
      ElMessage.warning('当前后端未提供整库快照接口，请用 sql/ 目录的导出与重建脚本备份')
    } else {
      ElMessage.error(humanError(e, '备份失败，请稍后重试'))
    }
  } finally {
    backing.value = false
  }
}

/** 恢复：读回快照 → 二次确认 → 覆盖式导入平台 */
async function restore(row) {
  try {
    await ElMessageBox.confirm(
      '将用该云端快照覆盖平台当前全部演示数据（商品/订单/用户等），操作不可撤销。确认恢复？',
      '覆盖式恢复',
      { type: 'warning', confirmButtonText: '确认恢复', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消
  }
  restoringId.value = row.id
  try {
    const { data, error } = await cloud.database
      .from('app_snapshots')
      .select('payload')
      .eq('id', row.id)
      .maybeSingle()
    if (error) throw error
    if (!data || !data.payload) throw new Error('快照不存在或无权读取')
    const res = await request.post('/system/import', data.payload, { timeout: 120000, silent: true })
    const tables = res?.data?.tables
    ElMessage.success(`恢复完成${tables != null ? `（${tables} 张表）` : ''}`)
  } catch (e) {
    if (isMissingRoute(e)) {
      backendUnsupported.value = true
      ElMessage.warning('当前后端未提供整库导入接口，无法覆盖式恢复')
    } else {
      ElMessage.error(humanError(e, '恢复失败，请稍后重试'))
    }
  } finally {
    restoringId.value = null
  }
}

async function removeSnapshot(row) {
  try {
    await ElMessageBox.confirm('删除后不可找回，确认删除该云端快照？', '删除快照', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  deletingId.value = row.id
  try {
    const { data, error } = await cloud.database.from('app_snapshots').delete().eq('id', row.id).select('id')
    if (error) throw error
    if (!Array.isArray(data) || data.length === 0) throw new Error('删除未生效（快照不存在或无权操作）')
    ElMessage.success('已删除')
    await refreshList()
  } catch (e) {
    ElMessage.error(humanError(e, '删除失败，请稍后重试'))
  } finally {
    deletingId.value = null
  }
}

async function signOut() {
  const { error } = await cloud.auth.signOut()
  if (error) {
    ElMessage.error(error.message || '退出失败')
    return
  }
  session.value = null
  snapshots.value = []
  ElMessage.success('已退出云登录')
}

function formatSize(bytes) {
  if (!bytes && bytes !== 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(2)} MB`
}

function formatTime(ts) {
  if (!ts) return '-'
  const d = new Date(ts)
  return Number.isNaN(d.getTime()) ? String(ts) : d.toLocaleString('zh-CN', { hour12: false })
}
</script>

<style scoped>
.cb-warn {
  margin-bottom: 12px;
}
.cb-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.cb-title {
  font-weight: 600;
  font-size: 15px;
}
.cb-sub {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.cb-desc {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.7;
  margin-bottom: 12px;
}
.cb-session {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}
.cb-user {
  font-weight: 600;
  margin-right: 8px;
}
</style>
