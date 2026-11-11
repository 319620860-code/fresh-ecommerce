<template>
  <div class="merchant-reviews">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-radio-group v-model="hasReply" @change="load(1)">
            <el-radio-button :value="''">全部</el-radio-button>
            <el-radio-button :value="0">待回复</el-radio-button>
            <el-radio-button :value="1">已回复</el-radio-button>
          </el-radio-group>
          <el-select v-model="rating" placeholder="全部评分" clearable style="width: 130px" @change="load(1)">
            <el-option v-for="s in [5, 4, 3, 2, 1]" :key="s" :label="`${s} 星`" :value="s" />
          </el-select>
        </div>
        <div class="toolbar-right">
          <span class="hint">共 {{ total }} 条评价 · 回复会展示在商品评价下方</span>
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
        </div>
      </div>

      <div class="table-grow">
        <el-table :data="rows" v-loading="loading" border stripe max-height="100%" empty-text="暂无评价：可切换评分 / 回复状态筛选，或等待用户完成评价">
        <el-table-column label="商品" min-width="160">
          <template #default="{ row }">
            <div class="prod">
              <img v-if="isImageRef(row.productImage)" :src="withImageVersion(row.productImage)" class="prod-img" alt="" />
              <img v-else :src="PRODUCT_PLACEHOLDER" class="ph-img" alt="暂无图片" />
              <span>{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="orderNo" label="订单号" width="155" />
        <el-table-column prop="userNickname" label="评价人" width="85" />
        <el-table-column label="评分" width="150" align="center">
          <template #default="{ row }">
            <el-rate :model-value="row.rating" disabled size="small" />
          </template>
        </el-table-column>
        <el-table-column label="评价内容" min-width="195">
          <template #default="{ row }">
            <div class="content">{{ row.content }}</div>
            <div v-if="row.images && row.images.length" class="imgs">
              <el-image
                v-for="(img, i) in row.images"
                :key="i"
                :src="isImageRef(img) ? withImageVersion(img) : PRODUCT_PLACEHOLDER"
                :preview-src-list="row.images.filter(isImageRef).map(withImageVersion)"
                :initial-index="i"
                fit="cover"
                preview-teleported
                class="img"
              />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="商家回复" min-width="150">
          <template #default="{ row }">
            <span v-if="row.reply" class="reply">{{ row.reply }}</span>
            <el-tag v-else type="warning" size="small">待回复</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="评价时间" width="135">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="85" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openReply(row)">
              {{ row.reply ? '修改回复' : '回复' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      </div>

      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        style="margin-top: 16px; justify-content: flex-end"
        @current-change="load"
      />
    </el-card>

    <el-dialog v-model="dialog" :title="current.reply ? '修改回复' : '回复评价'" width="520px">
      <div class="quote">
        <div class="quote-head">
          <el-rate :model-value="current.rating" disabled size="small" />
          <span class="quote-user">{{ current.userNickname }}</span>
        </div>
        <div class="quote-body">{{ current.content }}</div>
      </div>
      <el-input
        v-model="content"
        type="textarea"
        :rows="3"
        maxlength="200"
        show-word-limit
        placeholder="请输入回复内容（最多 200 字）"
      />
      <template #footer>
        <el-button @click="dialog = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantReviews, replyReview } from '@/api/merchant'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'
import { isImageRef, withImageVersion, PRODUCT_PLACEHOLDER } from '@/utils/productImage'

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)
const hasReply = ref('')
const rating = ref('')
const dialog = ref(false)
const submitting = ref(false)
const content = ref('')
const current = ref({})

async function load(p) {
  if (p) page.value = p
  loading.value = true
  try {
    const params = { page: page.value, size: size.value }
    if (hasReply.value !== '' && hasReply.value !== null) params.hasReply = hasReply.value
    if (rating.value) params.rating = rating.value
    const res = await merchantReviews(params)
    rows.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    console.warn('[merchant/Reviews] 评价列表加载失败', e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function openReply(row) {
  current.value = row
  content.value = row.reply || ''
  dialog.value = true
}

async function submit() {
  if (!content.value || !content.value.trim()) {
    ElMessage.warning('请填写回复内容')
    return
  }
  submitting.value = true
  try {
    await replyReview(current.value.id, content.value.trim())
    ElMessage.success('回复已保存')
    dialog.value = false
    load()
  } finally {
    submitting.value = false
  }
}

function doExport() {
  const n = exportCsv(
    '本店评价',
    [
      { prop: 'productName', label: '商品' },
      { prop: 'orderNo', label: '订单号' },
      { prop: 'userNickname', label: '评价人' },
      { prop: 'rating', label: '评分' },
      { prop: 'content', label: '评价内容' },
      { prop: 'reply', label: '商家回复' },
      { prop: 'createdAt', label: '评价时间', format: formatTime }
    ],
    rows.value
  )
  ElMessage.success(`已导出 ${n} 条`)
}

onMounted(() => load(1))
</script>

<style scoped>
/* 整页撑满主内容区：表格吃掉剩余高度内部滚动，分页常驻底部可见 */
.merchant-reviews {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}
.merchant-reviews > .el-card {
  flex: 1;
  min-height: 320px;
  display: flex;
  flex-direction: column;
}
.merchant-reviews > .el-card :deep(.el-card__body) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.merchant-reviews > .el-card :deep(.el-card__body) > * {
  flex: none;
}
.merchant-reviews > .el-card :deep(.el-card__body) > .table-grow {
  flex: 1;
  min-height: 0;
}
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.toolbar-left {
  display: flex;
  align-items: center;
  gap: 10px;
}
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.prod {
  display: flex;
  align-items: center;
  gap: 8px;
}
.emoji {
  font-size: var(--fs-xl);
}

.prod-img {
  width: 36px;
  height: 36px;
  object-fit: contain;
  border-radius: 4px;
  display: block;
}
.content {
  color: var(--text-1);
}
.imgs {
  margin-top: 4px;
  display: flex;
  gap: 6px;
}
.img {
  width: 40px;
  height: 40px;
  border-radius: 4px;
  display: block;
}
.reply {
  color: var(--brand-green);
}
.quote {
  background: var(--brand-green-tint);
  border-radius: 6px;
  padding: 10px 12px;
  margin-bottom: 12px;
}
.quote-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.quote-user {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.quote-body {
  font-size: var(--fs-sm);
  color: var(--text-1);
}
</style>
