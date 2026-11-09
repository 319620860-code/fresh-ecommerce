<template>
  <div class="activity-mine">
    <div class="toolbar">
      <el-button type="primary" plain style="margin-left:auto" @click="goRecommend">
        <el-icon><Promotion /></el-icon> 去采纳推荐
      </el-button>
    </div>

    <el-tabs v-model="activeTab" class="mine-tabs" @tab-change="onTabChange">
      <el-tab-pane label="秒杀 / 预售" name="seckill" />
      <el-tab-pane label="惜食盲盒" name="blind-box" />
    </el-tabs>

    <el-card v-if="activeTab === 'seckill'" class="mine-card" shadow="never" v-loading="loading">
      <template #header>
        <div class="card-head">
          <span class="chain-title"><el-icon><List /></el-icon> 活动列表（{{ activities.length }}）</span>
          <el-radio-group v-model="filter" size="small">
            <el-radio-button value="ALL">全部</el-radio-button>
            <el-radio-button value="SECKILL">秒杀</el-radio-button>
            <el-radio-button value="PRESALE">预售</el-radio-button>
            <el-radio-button value="SOLAR">节气</el-radio-button>
          </el-radio-group>
        </div>
      </template>

      <el-table :data="displayRows" border size="small" class="mine-table" :header-cell-style="{ fontWeight: 600 }">
        <el-table-column label="类型" width="84">
          <template #default="{ row }">
            <el-tag :type="row.type === 'SECKILL' ? 'danger' : 'warning'" size="small" effect="light">{{ row.type === 'SECKILL' ? '秒杀' : '预售' }}</el-tag>
            <span v-if="row.source === 'solar-term'" class="solar-flag">节气</span>
          </template>
        </el-table-column>
        <el-table-column label="商品" min-width="150">
          <template #default="{ row }">
            <div class="cell-prod">
              <LazyImg v-if="isImageRef(row.productImage)" :src="row.productImage" class="cell-img" />
              <span v-else class="cell-emoji"><el-icon><Box /></el-icon></span>
              <span class="cell-name">{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="title" label="标题" min-width="160" show-overflow-tooltip />
        <el-table-column label="活动价" width="86" align="center">
          <template #default="{ row }"><b class="cell-price">¥{{ row.price }}</b></template>
        </el-table-column>
        <el-table-column prop="stock" label="剩余" width="64" align="center" />
        <el-table-column prop="limitPerUser" label="限购" width="56" align="center" />
        <el-table-column label="起止" min-width="200">
          <template #default="{ row }">
            <div class="cell-time">{{ fmt(row.startTime) }} ~ {{ fmt(row.endTime) }}</div>
            <div v-if="row.deliveryTime" class="cell-delivery">发货：{{ fmt(row.deliveryTime) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="88" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row)">{{ statusText(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="132" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" size="small" @click="disable(row)">停用</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-tip">还没有活动，去「活动推荐」采纳一条吧～</div>
        </template>
      </el-table>

      <!-- 分页：右下角，支持切换每页条数与页码 -->
      <div class="pager" v-if="total > 0">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          background
          @size-change="onSizeChange"
        />
      </div>
    </el-card>

    <!-- 惜食盲盒：与秒杀/预售并列的活动类型，复用商家侧盲盒管理实现 -->
    <BlindBoxManage v-else embedded />

    <!-- 编辑弹窗 -->
    <el-dialog v-model="editVisible" :title="`编辑活动 · ${editForm.type === 'SECKILL' ? '秒杀' : '预售'}`" width="460px">
      <el-form label-width="80px">
        <el-form-item label="标题">
          <el-input v-model="editForm.title" />
        </el-form-item>
        <el-form-item :label="editForm.type === 'SECKILL' ? '秒杀价' : '预售价'">
          <el-input-number v-model="editForm.price" :min="0.01" :precision="2" :step="1" controls-position="right" />
        </el-form-item>
        <el-form-item label="活动库存">
          <el-input-number v-model="editForm.stock" :min="0" :step="5" controls-position="right" />
        </el-form-item>
        <el-form-item label="限购">
          <el-input-number v-model="editForm.limitPerUser" :min="1" :max="10" controls-position="right" />
        </el-form-item>
        <el-form-item label="开始">
          <el-date-picker v-model="editForm.startTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" />
        </el-form-item>
        <el-form-item label="结束">
          <el-date-picker v-model="editForm.endTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" />
        </el-form-item>
        <el-form-item v-if="editForm.type === 'PRESALE'" label="发货">
          <el-date-picker v-model="editForm.deliveryTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, watch, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import LazyImg from '@/components/LazyImg.vue'
import BlindBoxManage from './BlindBoxManage.vue'
import { isImageRef } from '@/utils/productImage'
import { merchantActivities, updateActivity, deleteActivity } from '@/api/merchantActivity'

const router = useRouter()
const route = useRoute()

/* 活动类型页签：惜食盲盒与秒杀/预售并列为一种活动，?tab=blind-box 可直达
   （商家菜单深链与旧的 /merchant/blind-boxes 路由都归到这里，避免两处维护同一功能） */
const TAB_BLIND_BOX = 'blind-box'
const activeTab = ref(route.query.tab === TAB_BLIND_BOX ? TAB_BLIND_BOX : 'seckill')

function onTabChange(name) {
  const query = { ...route.query }
  if (name === TAB_BLIND_BOX) query.tab = TAB_BLIND_BOX
  else delete query.tab
  router.replace({ path: route.path, query })
}

watch(
  () => route.query.tab,
  (v) => { activeTab.value = v === TAB_BLIND_BOX ? TAB_BLIND_BOX : 'seckill' }
)

const activities = ref([])
const loading = ref(false)
const filter = ref('ALL')

// 分页状态（客户端分页）
const page = ref(1)
const pageSize = ref(10)

const filtered = computed(() => {
  if (filter.value === 'ALL') return activities.value
  if (filter.value === 'SOLAR') return activities.value.filter((r) => r.type === 'SECKILL' && r.source === 'solar-term')
  return activities.value.filter((r) => r.type === filter.value)
})
const total = computed(() => filtered.value.length)
const displayRows = computed(() => filtered.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))

// 筛选变化或数据刷新后回到第一页，避免停在越界页码
watch(filter, () => { page.value = 1 })
watch(total, (n) => { if (n > 0 && (page.value - 1) * pageSize.value >= n) page.value = 1 })

function onSizeChange() {
  page.value = 1
}

const editVisible = ref(false)
const saving = ref(false)
const editForm = reactive({ id: null, type: 'SECKILL', productId: null, title: '', price: 0, stock: 0, limitPerUser: 1, startTime: '', endTime: '', deliveryTime: '' })

async function load() {
  loading.value = true
  try {
    const a = await merchantActivities()
    activities.value = a.data || []
  } finally {
    loading.value = false
  }
}

function goRecommend() {
  router.push('/merchant/activity-recommend')
}

function openEdit(row) {
  editForm.id = row.id
  editForm.type = row.type
  editForm.productId = row.productId
  editForm.title = row.title
  editForm.price = row.price
  editForm.stock = row.stock
  editForm.limitPerUser = row.limitPerUser
  editForm.startTime = row.startTime
  editForm.endTime = row.endTime
  editForm.deliveryTime = row.deliveryTime || ''
  editVisible.value = true
}

async function saveEdit() {
  saving.value = true
  try {
    const payload = {
      type: editForm.type,
      productId: editForm.productId,
      title: editForm.title,
      price: editForm.price,
      stock: editForm.stock,
      limitPerUser: editForm.limitPerUser,
      startTime: editForm.startTime,
      endTime: editForm.endTime
    }
    if (editForm.type === 'PRESALE') payload.deliveryTime = editForm.deliveryTime
    await updateActivity(editForm.id, payload)
    ElMessage.success('活动已保存')
    editVisible.value = false
    load()
  } finally {
    saving.value = false
  }
}

async function disable(row) {
  await ElMessageBox.confirm(`确认停用「${row.title}」？停用后前台不再展示。`, '停用活动', { type: 'warning' })
  await deleteActivity(row.id, row.type)
  ElMessage.success('已停用')
  load()
}

function fmt(t) {
  if (!t) return '--'
  const d = new Date(String(t).replace(' ', 'T'))
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getMonth() + 1}月${d.getDate()}日 ${p(d.getHours())}:${p(d.getMinutes())}`
}
function statusType(row) {
  if (row.status === 0) return 'info'
  return row.activityStatus === 'ONGOING' ? 'success' : row.activityStatus === 'UPCOMING' ? 'primary' : 'info'
}
function statusText(row) {
  if (row.status === 0) return '已停用'
  return row.activityStatus === 'ONGOING' ? '进行中' : row.activityStatus === 'UPCOMING' ? '即将开始' : '已结束'
}

// 接口异常已由全局请求拦截器提示；此处兜底 catch，避免 load() 的 reject 冒泡到
// App.vue 的 onErrorCaptured 把整页替换成「页面出现异常」兜底页（与结算页同口径）
onMounted(() => load().catch(() => {}))
</script>

<style scoped>
.mine-tabs {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 16px;
}
.mine-card {
  border-radius: var(--radius-md);
}
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 12px;
}
.chain-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 700;
  color: var(--text-1);
}
.mine-table {
  border-radius: var(--radius-sm);
}
.cell-prod {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.cell-img {
  width: 32px;
  height: 32px;
  border-radius: var(--radius-sm);
  overflow: hidden;
  flex: none;
  background: var(--bg-hover);
}
.cell-emoji {
  font-size: 20px;
  flex: none;
}
.solar-flag {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 7px;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
  color: #fff;
  background: linear-gradient(135deg, #f59e0b, #ea580c);
  border-radius: 999px;
  vertical-align: middle;
}
.cell-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cell-price {
  color: var(--brand-price);
  font-variant-numeric: tabular-nums;
}
.cell-time {
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.cell-delivery {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.empty-tip {
  color: var(--text-4);
  font-size: var(--fs-sm);
  padding: 16px 0;
}
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}
@media (max-width: 768px) {
  .toolbar {
    flex-direction: column;
  }
}
</style>
