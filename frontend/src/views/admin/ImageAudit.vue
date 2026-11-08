<template>
  <div class="admin-image-audit">
    <el-card shadow="never">
      <div class="toolbar">
        <span class="hint">全平台商品主图巡检（≥300px、建议 1:1、≤1MB）；不合规商品可向所属商家下发整改提醒</span>
        <div class="toolbar-right">
          <el-button :loading="notifying" :disabled="!audit.failed" type="primary" plain @click="onNotifyAll">
            一键提醒全部
          </el-button>
          <el-button :loading="loading" @click="load">重新巡检</el-button>
        </div>
      </div>

      <div class="summary">
        <div class="sum-item">
          <span class="sum-num">{{ audit.total }}</span>
          <span class="sum-label">扫描商品</span>
        </div>
        <div class="sum-item">
          <span class="sum-num">{{ audit.passed }}</span>
          <span class="sum-label">合规</span>
        </div>
        <div class="sum-item">
          <span class="sum-num warn">{{ audit.failed }}</span>
          <span class="sum-label">不合规</span>
        </div>
        <div class="sum-item">
          <span class="sum-num" :class="audit.passRate >= 90 ? 'good' : 'warn'">{{ audit.passRate }}%</span>
          <span class="sum-label">合规率</span>
        </div>
      </div>

      <el-table :data="audit.issues" v-loading="loading" border stripe empty-text="暂无待审图片：可切换状态筛选，或稍后刷新重试">
        <el-table-column label="商品" min-width="240">
          <template #default="{ row }">
            <div class="prod">
              <LazyImg :src="row.image" class="prod-img" alt="" />
              <span>{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="尺寸" width="140" align="center">
          <template #default="{ row }">
            <span>{{ row.width && row.height ? `${row.width} × ${row.height}` : '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="体积" width="110" align="center">
          <template #default="{ row }">{{ formatSize(row.sizeBytes) }}</template>
        </el-table-column>
        <el-table-column label="问题" min-width="220">
          <template #default="{ row }">
            <el-tag v-for="p in row.problems" :key="p" size="small" type="warning" effect="plain" class="prob-tag">
              {{ p }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :disabled="notifiedIds.has(row.productId)"
              @click="onNotify(row)"
            >
              {{ notifiedIds.has(row.productId) ? '已提醒' : '提醒整改' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminImageAudit, adminImageAuditNotify } from '@/api/admin'
import { humanError } from '@/utils/error'
import LazyImg from '@/components/LazyImg.vue'

const audit = reactive({ total: 0, passed: 0, failed: 0, passRate: 100, issues: [] })
const loading = ref(false)
const notifying = ref(false)
const notifiedIds = ref(new Set())

function formatSize(bytes) {
  if (!bytes && bytes !== 0) return '-'
  return bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(2)} MB` : `${Math.round(bytes / 1024)} KB`
}

async function load() {
  loading.value = true
  try {
    const res = await adminImageAudit()
    Object.assign(audit, res.data || {})
  } catch (e) {
    console.warn('[admin/ImageAudit] 巡检加载失败', e)
    audit.issues = []
    ElMessage.error(humanError(e, '图片巡检加载失败，请稍后重试'))
  } finally {
    loading.value = false
  }
}

async function doNotify(productIds, confirmText) {
  await ElMessageBox.confirm(confirmText, '下发整改提醒', { type: 'warning' })
  notifying.value = true
  try {
    const res = await adminImageAuditNotify(productIds)
    const { notified, skipped } = res.data || {}
    ElMessage.success(`已下发 ${notified} 条提醒${skipped ? `，${skipped} 条跳过（已提醒过或商家缺失）` : ''}`)
    if (productIds) {
      const next = new Set(notifiedIds.value)
      productIds.forEach((id) => next.add(id))
      notifiedIds.value = next
    } else {
      notifiedIds.value = new Set(audit.issues.map((i) => i.productId))
    }
  } finally {
    notifying.value = false
  }
}

function onNotify(row) {
  doNotify([row.productId], `确认就商品「${row.productName}」的图片问题向该商家下发整改提醒？`)
}

function onNotifyAll() {
  doNotify(null, `确认向全部 ${audit.failed} 个不合规商品的商家下发整改提醒？同一商品重复提醒会自动跳过。`)
}

onMounted(load)
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.toolbar-right {
  display: flex;
  gap: 10px;
  flex-shrink: 0;
}
.hint {
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.summary {
  display: flex;
  gap: 48px;
  padding: 4px 4px 16px;
}
.sum-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.sum-num {
  font-size: 26px;
  font-weight: 600;
  color: var(--text-1);
}
.sum-num.good {
  color: var(--brand-green);
}
.sum-num.warn {
  color: #c2571b;
}
.sum-label {
  color: var(--text-3);
  font-size: var(--fs-xs);
}
.prod {
  display: flex;
  align-items: center;
  gap: 10px;
}
.prod-img {
  width: 40px;
  height: 40px;
  object-fit: cover;
  border-radius: 6px;
  background: var(--bg-muted);
}
.prob-tag {
  margin-right: 6px;
}
</style>
