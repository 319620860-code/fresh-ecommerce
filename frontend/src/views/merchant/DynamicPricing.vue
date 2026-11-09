<template>
  <div class="merchant-pricing">
    <el-alert type="success" :closable="false" show-icon style="margin-bottom: 14px">
      <template #title>
        智能定价：系统按
        <b>临期紧迫度 + 库存周转 + 动销热度</b> 自动给出建议折扣，采纳后前台商品页即时显示折后价。
      </template>
    </el-alert>

    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="filter" @change="() => {}">
          <el-radio-button value="ACTION">需调价</el-radio-button>
          <el-radio-button value="ALL">全部在售</el-radio-button>
        </el-radio-group>
        <div class="right">
          <span class="hint">共 {{ rows.length }} 件，其中 {{ actionableCount }} 件建议调价</span>
          <el-button type="primary" :disabled="actionableCount === 0" @click="applyAll">
            一键采纳全部建议（{{ actionableCount }}）
          </el-button>
        </div>
      </div>

      <el-table :data="displayRows" v-loading="loading" border stripe empty-text="暂无可调价建议：先点「生成建议」，或放宽库存 / 可售天数筛选">
        <el-table-column label="商品" min-width="230">
          <template #default="{ row }">
            <div class="prod-cell">
              <LazyImg :src="row.productImage" class="prod-img" alt="" />
              <span class="prod-name">{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="日均" width="70" align="center">
          <template #default="{ row }">{{ row.avgDaily }}</template>
        </el-table-column>
        <el-table-column label="可售" width="85" align="center">
          <template #default="{ row }">{{
            row.daysToStockout > 900 ? '-' : row.daysToStockout + ' 天'
          }}</template>
        </el-table-column>
        <el-table-column label="建议折扣" width="100" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.suggestRate < 1" :type="urgencyType(row.urgency)" size="small">
              {{ rateText(row.suggestRate) }} 折
            </el-tag>
            <span v-else class="muted">维持原价</span>
          </template>
        </el-table-column>
        <el-table-column label="建议价(可改)" width="140" align="center">
          <template #default="{ row }">
            <el-input-number
              v-if="Number(row.suggestRate) < 1"
              v-model="row.editPrice"
              :min="0.01"
              :max="Number(row.price)"
              :step="0.1"
              :precision="2"
              size="small"
              controls-position="right"
              style="width: 118px"
            />
            <span v-else class="muted">¥{{ row.price }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="依据" min-width="150" show-overflow-tooltip />
        <el-table-column label="操作" width="200" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.suggestRate < 1" link type="primary" @click="onApply(row)">采纳</el-button>
            <el-button v-if="row.currentRate" link type="danger" @click="onRevert(row)">撤销折扣</el-button>
            <span v-if="row.currentRate" class="cur">现行 {{ rateText(row.currentRate) }} 折</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { pricingSuggestions, applyPricing, revertPricing } from '@/api/dynamicPricing'
import LazyImg from '@/components/LazyImg.vue'

const rows = ref([])
const loading = ref(false)
const filter = ref('ACTION')

const actionableCount = computed(() => rows.value.filter((r) => Number(r.suggestRate) < 1).length)
const displayRows = computed(() =>
  filter.value === 'ACTION'
    ? rows.value.filter((r) => Number(r.suggestRate) < 1 || r.currentRate)
    : rows.value
)

const urgencyTypeMap = { HIGH: 'danger', MEDIUM: 'warning', LOW: 'info', NONE: 'info' }
function urgencyType(u) {
  return urgencyTypeMap[u] || 'info'
}
function rateText(r) {
  return (Number(r) * 10).toFixed(1)
}

async function load() {
  loading.value = true
  try {
    const res = await pricingSuggestions()
    // 每行带一个可编辑价：默认填 AI 建议价，商家可改后再采纳
    rows.value = (res.data || []).map((r) => ({
      ...r,
      editPrice: Number(r.suggestRate) < 1 ? Number(r.suggestPrice) : Number(r.price)
    }))
  } finally {
    loading.value = false
  }
}

/** 由编辑后的价格反算折扣率（后端 apply 只收 rate） */
function rateFromEditedPrice(row) {
  const price = Number(row.editPrice)
  const origin = Number(row.price)
  if (!(price > 0) || origin <= 0) return null
  return Math.round((price / origin) * 10000) / 10000
}

async function onApply(row) {
  const rate = rateFromEditedPrice(row)
  if (rate === null) {
    ElMessage.warning('请输入大于 0 的有效价格')
    return
  }
  const price = Number(row.editPrice).toFixed(2)
  await ElMessageBox.confirm(
    `采纳：${row.productName} 按 ¥${price}（${rateText(rate)} 折）上架促销？`,
    '采纳建议',
    { type: 'warning' }
  )
  await applyPricing(row.productId, rate)
  ElMessage.success('已采纳，前台已显示折后价')
  load()
}

async function onRevert(row) {
  await ElMessageBox.confirm(`撤销「${row.productName}」的动态折扣？`, '撤销折扣', { type: 'warning' })
  await revertPricing(row.productId)
  ElMessage.success('已撤销')
  load()
}

async function applyAll() {
  const list = rows.value.filter((r) => Number(r.suggestRate) < 1)
  await ElMessageBox.confirm(`一键采纳全部 ${list.length} 件商品的建议折扣？采纳后仍可逐件修改`, '批量采纳', {
    type: 'warning'
  })
  for (const r of list) {
    const rate = rateFromEditedPrice(r)
    if (rate !== null) await applyPricing(r.productId, rate)
  }
  ElMessage.success(`已采纳 ${list.length} 件`)
  load()
}

// 接口异常已由全局请求拦截器提示；此处兜底 catch，避免 load() 的 reject 冒泡到
// App.vue 的 onErrorCaptured 把整页替换成「页面出现异常」兜底页（与结算页同口径）
onMounted(() => load().catch(() => {}))
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}
.toolbar .right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.hint {
  color: var(--text-4);
  font-size: 12px;
}
.emoji {
  margin-right: 6px;
}

.prod-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.prod-name {
  font-size: var(--fs-sm);
  color: var(--text-1);
  line-height: 1.4;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.prod-img {
  width: 36px;
  height: 36px;
  object-fit: contain;
  border-radius: 4px;
  margin-right: 0;
  flex: none;
  display: block;
}
.warn {
  color: var(--brand-accent-text);
  font-weight: 600;
}
.muted {
  color: var(--text-4);
}
.replenish {
  color: var(--brand-price);
}
.cur {
  color: var(--text-4);
  font-size: var(--fs-xs);
  margin-left: 6px;
}
</style>
