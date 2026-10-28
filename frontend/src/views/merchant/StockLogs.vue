<template>
  <div class="merchant-stock-logs">
    <!-- 库存健康度：把「损耗率」与「缺货风险」两个方向的失衡放在一起量化 -->
    <el-card shadow="never" class="health-card">
      <template #header>
        <div class="health-header">
          <span>库存健康度</span>
          <span class="health-sub">生鲜核心矛盾：备货多了 → 损耗；备货少了 → 缺货</span>
        </div>
      </template>
      <el-row :gutter="16">
        <el-col :span="6">
          <div class="metric">
            <div class="metric-label">损耗率（损耗 ÷ 入库总量）</div>
            <div class="metric-value" :class="{ warn: health.lossRate >= 8 }">
              {{ health.lossRate != null ? health.lossRate : 0 }}%
            </div>
            <div class="metric-foot">
              {{ health.lossQty || 0 }} 件损耗 / {{ health.inQty || 0 }} 件入库 ·
              行业平均 8%（叮咚 1.5%）
            </div>
          </div>
        </el-col>
        <el-col :span="6">
          <div class="metric">
            <div class="metric-label">缺货风险占比</div>
            <div class="metric-value" :class="{ warn: health.stockoutRiskRate >= 20 }">
              {{ health.stockoutRiskRate != null ? health.stockoutRiskRate : 0 }}%
            </div>
            <div class="metric-foot">
              {{ health.stockoutRiskCount || 0 }} 个商品预计 3 天内断货
            </div>
          </div>
        </el-col>
        <el-col :span="6">
          <div class="metric">
            <div class="metric-label">在售商品</div>
            <div class="metric-value">{{ health.onSaleCount || 0 }}</div>
            <div class="metric-foot">参与健康度统计的范围</div>
          </div>
        </el-col>
        <el-col :span="6">
          <div class="metric">
            <div class="metric-label">临期风险商品</div>
            <div class="metric-value" :class="{ warn: health.expiringCount > 0 }">
              {{ health.expiringCount || 0 }}
            </div>
            <div class="metric-foot">7 天内到期，建议提前折扣出清</div>
          </div>
        </el-col>
      </el-row>
      <el-alert
        v-if="health.conclusion"
        :type="healthType"
        :closable="false"
        show-icon
        :title="health.conclusion"
        style="margin-top: 14px"
      />
      <div v-if="health.topLoss && health.topLoss.length" class="loss-rank">
        <span class="loss-rank-label">损耗 TOP：</span>
        <el-tag
          v-for="x in health.topLoss"
          :key="x.productId"
          :type="Number(x.lossRate) >= 8 ? 'danger' : 'info'"
          size="small"
          effect="plain"
          class="loss-tag"
        >
          {{ x.productName }} {{ x.lossQty }} 件（{{ x.lossRate }}%）
        </el-tag>
      </div>
    </el-card>

    <el-card shadow="never" class="logs-card">
      <div class="toolbar">
        <div class="filters">
          <el-select v-model="bizType" placeholder="业务类型" clearable style="width: 160px" @change="onFilterChange">
            <el-option label="下单预占" value="ORDER_RESERVE" />
            <el-option label="取消回补" value="ORDER_CANCEL" />
            <el-option label="采购入库" value="PURCHASE_IN" />
            <el-option label="损耗出库" value="DAMAGE" />
            <el-option label="过期报废" value="EXPIRE" />
            <el-option label="后台调整" value="MANUAL" />
          </el-select>
          <el-input
            v-model="productIdInput"
            placeholder="商品 ID（选填）"
            clearable
            style="width: 150px"
            @keyup.enter="onFilterChange"
            @clear="onFilterChange"
          />
          <el-button type="primary" @click="onFilterChange">查询</el-button>
        </div>
        <div class="ops">
          <el-button type="warning" plain @click="openLoss">登记损耗 / 报废</el-button>
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
        </div>
      </div>

      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="每一笔库存变动都会在此记账：下单预占、取消/超时回补、采购入库、损耗出库/过期报废、后台调整——损耗登记后库存立即扣减并自动复查预警。"
        style="margin-bottom: 12px"
      />

      <div class="table-grow">
        <el-table :data="rows" v-loading="loading" border stripe max-height="100%">
        <el-table-column label="时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="商品" min-width="200">
          <template #default="{ row }">
            <span>{{ row.productName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110" align="center">
          <template #default="{ row }">
            <el-tag :type="bizTypeTag(row.bizType)" size="small" effect="plain">{{ row.bizTypeText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="变动" width="110" align="center">
          <template #default="{ row }">
            <span :class="row.changeQty > 0 ? 'qty-in' : 'qty-out'">
              {{ row.changeQty > 0 ? '+' + row.changeQty : row.changeQty }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="库存变化" width="140" align="center">
          <template #default="{ row }">
            {{ row.beforeStock }} → <b>{{ row.afterStock }}</b>
          </template>
        </el-table-column>
        <el-table-column label="单号" min-width="180">
          <template #default="{ row }">
            <span class="biz-no">{{ row.bizNo || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="备注" min-width="180">
          <template #default="{ row }">
            <span class="remark">{{ row.remark || '-' }}</span>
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

    <!-- 损耗 / 报废登记 -->
    <el-dialog v-model="lossVisible" title="登记损耗 / 过期报废" width="460px">
      <el-form label-width="90px">
        <el-form-item label="商品" required>
          <el-select v-model="lossForm.productId" filterable placeholder="搜索并选择商品" style="width: 100%">
            <el-option
              v-for="p in productOptions"
              :key="p.id"
              :label="`${p.name}（库存 ${p.stock}）`"
              :value="p.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="类型" required>
          <el-radio-group v-model="lossForm.lossType">
            <el-radio value="DAMAGE">损耗出库（破损/变质）</el-radio>
            <el-radio value="EXPIRE">过期报废</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="数量" required>
          <el-input-number v-model="lossForm.quantity" :min="1" :max="999999" style="width: 100%" />
        </el-form-item>
        <el-form-item label="原因">
          <el-input v-model="lossForm.reason" maxlength="80" placeholder="如：运输挤压破损 / 今日到期未售完" />
        </el-form-item>
      </el-form>
      <p class="loss-tip">
        登记后将立即扣减库存并记入流水（负向），若库存因此低于预警阈值会自动生成预警。
      </p>
      <template #footer>
        <el-button @click="lossVisible = false">取消</el-button>
        <el-button type="warning" :loading="lossSaving" @click="submitLoss">确认登记</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  stockLogList,
  stockLossRegister,
  stockHealth,
  merchantProducts
} from '@/api/merchant'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'

const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const bizType = ref('')
const productIdInput = ref('')

// 健康度
const health = reactive({
  lossQty: 0,
  inQty: 0,
  lossRate: 0,
  onSaleCount: 0,
  stockoutRiskCount: 0,
  stockoutRiskRate: 0,
  expiringCount: 0,
  conclusion: '',
  topLoss: []
})
const healthType = computed(() => {
  const loss = Number(health.lossRate) || 0
  const risk = Number(health.stockoutRiskRate) || 0
  if (loss >= 8 || risk >= 20) return 'warning'
  return 'success'
})

// 损耗登记
const lossVisible = ref(false)
const lossSaving = ref(false)
const productOptions = ref([])
const lossForm = reactive({ productId: null, quantity: 10, lossType: 'DAMAGE', reason: '' })

const bizTypeTagMap = {
  ORDER_RESERVE: 'danger',
  ORDER_CANCEL: 'success',
  PURCHASE_IN: 'primary',
  MANUAL: 'warning',
  DAMAGE: 'danger',
  EXPIRE: 'info'
}
function bizTypeTag(t) {
  return bizTypeTagMap[t] || 'info'
}

async function load() {
  loading.value = true
  try {
    const params = { page: page.value, size: size.value }
    if (bizType.value) params.bizType = bizType.value
    const pid = Number(productIdInput.value)
    if (productIdInput.value && Number.isFinite(pid) && pid > 0) params.productId = pid
    const res = await stockLogList(params)
    rows.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (e) {
    console.warn('[merchant/StockLogs] 库存流水加载失败', e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

async function loadHealth() {
  try {
    const res = await stockHealth()
    Object.assign(health, res.data)
  } catch (e) {
    // 健康度加载失败不阻塞流水列表
  }
}

function onFilterChange() {
  page.value = 1
  load()
}

async function openLoss() {
  lossVisible.value = true
  if (!productOptions.value.length) {
    const res = await merchantProducts({ page: 1, size: 200 })
    productOptions.value = res.data.records || []
  }
  lossForm.productId = null
  lossForm.quantity = 10
  lossForm.lossType = 'DAMAGE'
  lossForm.reason = ''
}

async function submitLoss() {
  if (!lossForm.productId) {
    ElMessage.warning('请选择商品')
    return
  }
  lossSaving.value = true
  try {
    await stockLossRegister({
      productId: lossForm.productId,
      quantity: lossForm.quantity,
      lossType: lossForm.lossType,
      reason: lossForm.reason || undefined
    })
    ElMessage.success('损耗已登记，库存与流水已更新')
    lossVisible.value = false
    await Promise.all([load(), loadHealth()])
  } catch (e) {
    // 库存不足等错误由拦截器提示
  } finally {
    lossSaving.value = false
  }
}

/** 导出当前筛选条件下的库存流水 */
async function doExport() {
  const params = { page: 1, size: 500 }
  if (bizType.value) params.bizType = bizType.value
  const pid = Number(productIdInput.value)
  if (productIdInput.value && Number.isFinite(pid) && pid > 0) params.productId = pid
  const res = await stockLogList(params)
  const n = exportCsv(
    '库存流水',
    [
      { prop: 'createdAt', label: '时间', format: formatTime },
      { prop: 'productName', label: '商品' },
      { prop: 'bizTypeText', label: '类型' },
      { prop: 'changeQty', label: '变动数量' },
      { prop: 'beforeStock', label: '变动前' },
      { prop: 'afterStock', label: '变动后' },
      { prop: 'bizNo', label: '单号' },
      { prop: 'remark', label: '备注' }
    ],
    res.data?.records || []
  )
  ElMessage.success(`已导出 ${n} 条`)
}

onMounted(() => {
  load()
  loadHealth()
})
</script>

<style scoped>
/* 整页撑满主内容区：健康度卡自然高，流水卡吃掉剩余高度，表格内部滚动、分页常驻可见 */
.merchant-stock-logs {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}
.logs-card {
  flex: 1;
  min-height: 320px;
  display: flex;
  flex-direction: column;
}
.logs-card :deep(.el-card__body) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.logs-card :deep(.el-card__body) > * {
  flex: none;
}
.logs-card :deep(.el-card__body) > .table-grow {
  flex: 1;
  min-height: 0;
}
.table-grow {
  flex: 1;
  min-height: 0;
}
.health-card {
  margin-bottom: 16px;
  flex: none;
}
.health-header {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.health-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
  font-weight: 400;
}
.metric {
  text-align: center;
  padding: 6px 0;
}
.metric-label {
  font-size: 12px;
  color: var(--text-4);
}
.metric-value {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--brand-green);
  margin: 4px 0;
  font-variant-numeric: tabular-nums;
}
.metric-value.warn {
  color: var(--brand-price);
}
.metric-foot {
  font-size: 12px;
  color: var(--text-4);
  line-height: 1.5;
}
.loss-rank {
  margin-top: 10px;
  font-size: 12px;
}
.loss-rank-label {
  color: var(--text-4);
}
.loss-tag {
  margin-right: 6px;
}
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}
.filters {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.ops {
  display: flex;
  gap: 8px;
}
.qty-in {
  color: var(--brand-green);
  font-weight: 700;
}
.qty-out {
  color: var(--brand-price);
  font-weight: 700;
}
.biz-no,
.remark {
  color: var(--text-2);
  font-size: 12px;
}
.loss-tip {
  font-size: 12px;
  color: var(--text-4);
  margin: 0;
}
</style>
