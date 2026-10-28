<template>
  <div class="merchant-stock-alerts">
    <el-card shadow="never">
      <div class="toolbar">
        <el-radio-group v-model="statusFilter" @change="onFilterChange">
          <el-radio-button value="PENDING">待处理</el-radio-button>
          <el-radio-button value="HANDLED">已处理</el-radio-button>
          <el-radio-button value="">全部</el-radio-button>
        </el-radio-group>
        <div style="display: flex; align-items: center; gap: 12px">
          <span class="hint"
            >库存低于阈值、或商品临近到期（7 天内）时会自动出现在这里（每 5 分钟扫描一次）；「预计断货」按近 14
            天日均销量预测</span
          >
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
        </div>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column label="类型" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="row.alertType === 'EXPIRING' ? 'danger' : 'warning'" size="small" effect="plain">
              {{ row.alertTypeText || '低库存' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="商品" min-width="260">
          <template #default="{ row }">
            <div class="prod">
              <img v-if="isImageRef(row.productImage)" :src="row.productImage" class="prod-img" alt="" />
              <img v-else src="/products/placeholder.svg" class="ph-img" alt="暂无图片" />
              <span>{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="当前库存" width="120" align="center">
          <template #default="{ row }">
            <span class="stock-low">{{ row.currentStock }}</span>
          </template>
        </el-table-column>
        <el-table-column label="预警阈值" width="110" align="center">
          <template #default="{ row }">
            <span v-if="row.alertType === 'EXPIRING'" class="threshold">{{ row.remark || '-' }}</span>
            <span v-else class="threshold">≤ {{ row.alertThreshold }}</span>
          </template>
        </el-table-column>
        <el-table-column label="日均销量" width="100" align="center">
          <template #default="{ row }">
            <span>{{ row.avgDaily != null ? row.avgDaily : '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="预计断货" min-width="180">
          <template #default="{ row }">
            <span :class="{ danger: row.daysToStockout != null && row.daysToStockout < 7 }">
              {{ row.stockoutHint || '-' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ row.statusText || row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="预警时间" min-width="180">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="260" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'PENDING' && row.alertType !== 'EXPIRING'"
              link
              type="success"
              @click="openRestock(row)"
              >一键补货</el-button
            >
            <el-button v-if="row.status === 'PENDING' && row.alertType === 'EXPIRING'" link type="warning" @click="goPricing"
              >去动态定价</el-button
            >
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="onHandle(row)"
              >处理</el-button
            >
            <el-button link type="primary" @click="goProducts">去补货</el-button>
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

    <!-- 补货建议（先取后端双约束建议：防缺货 vs 防损耗） -->
    <el-dialog v-model="restockVisible" title="补货建议" width="530px">
      <template v-if="restockRow">
        <div class="restock-head">
          商品：<b>{{ restockRow.productName }}</b> 当前库存
          <span class="stock-low">{{ restockRow.currentStock }}</span>，预警阈值 ≤
          {{ restockRow.alertThreshold }}
        </div>

        <!-- 双约束建议卡片 -->
        <div
          v-if="advice"
          class="advice-box"
          :class="advice.decision === 'DISCOUNT' ? 'advice-warn' : 'advice-ok'"
        >
          <div class="advice-top">
            <el-tag
              :type="advice.decision === 'DISCOUNT' ? 'danger' : advice.decision === 'RESTOCK' ? 'success' : 'info'"
              effect="dark"
              size="small"
            >
              {{ advice.decisionText }}
            </el-tag>
            <span v-if="advice.decision === 'RESTOCK'" class="advice-qty"
              >建议补货 {{ advice.suggestQty }} 件</span
            >
          </div>
          <div class="advice-metrics">
            <span>日均销量 <b>{{ advice.avgDaily ?? '-' }}</b> 件</span>
            <span>预计可售 <b>{{ advice.daysToStockout ?? '-' }}</b> 天</span>
            <span>
              剩余保质期
              <b :class="{ 'text-danger': advice.shelfLeft != null && advice.shelfLeft <= 2 }">
                {{ advice.shelfLeft != null ? advice.shelfLeft + ' 天' : '不限' }}
              </b>
            </span>
            <span>覆盖天数 <b>{{ advice.coverDays }}</b></span>
          </div>
          <div class="advice-params">
            <div class="params-title">补货策略 · ABC 分类 / 动态安全库存 / 再订货点</div>
            <div class="params-grid">
              <div class="param">
                <span class="param-label">ABC 等级</span>
                <el-tag size="small" effect="dark" :type="abcType(advice.abcLevel)">{{ advice.abcLevel ?? '-' }}</el-tag>
              </div>
              <div class="param">
                <span class="param-label">采购周期</span>
                <span class="param-value num">{{ advice.leadTimeDays ?? '-' }} 天</span>
              </div>
              <div class="param">
                <span class="param-label">动态安全库存</span>
                <span class="param-value num">{{ advice.safetyStock ?? '-' }} 件</span>
              </div>
              <div class="param">
                <span class="param-label">再订货点 ROP</span>
                <span class="param-value rop">{{ advice.rop ?? '-' }} 件</span>
              </div>
            </div>
          </div>
          <p class="advice-reason">{{ advice.reason }}</p>
        </div>

        <el-form v-if="!advice || advice.decision === 'RESTOCK'" label-width="90px" style="margin-top: 12px">
          <el-form-item label="补货数量">
            <el-input-number v-model="restockQty" :min="1" :max="999999" style="width: 100%" />
          </el-form-item>
          <el-form-item label="供应商">
            <el-select
              v-if="restockSuppliers.length"
              v-model="restockSupplierId"
              clearable
              filterable
              placeholder="选择供应商（可选，关联供应商档案）"
              style="width: 100%"
            >
              <el-option
                v-for="s in restockSupplierOptions"
                :key="s.id"
                :label="s.expired ? `${s.name}（资质过期）` : s.name"
                :value="s.id"
                :disabled="s.expired"
              />
            </el-select>
            <el-input
              v-else
              v-model="restockSupplier"
              maxlength="50"
              placeholder="供应商档案加载失败，可手动填写名称"
            />
          </el-form-item>
          <p v-if="expiredSupplierCount" class="expired-sup-tip">
            有 {{ expiredSupplierCount }} 家供应商资质已过期，已禁止选择；请先到「供应商档案」更新证照有效期。
          </p>
        </el-form>
        <p class="restock-tip">
          <template v-if="advice && advice.decision === 'DISCOUNT'">
            此时补货到货即面临过期，等于直接制造损耗；建议改为临期折扣清仓，先消化现有库存。
          </template>
          <template v-else>
            提交后将创建采购单并立即入库，库存相应增加，低库存预警自动解除。
          </template>
        </p>
      </template>
      <template #footer>
        <el-button @click="restockVisible = false">取消</el-button>
        <el-button v-if="advice && advice.decision === 'DISCOUNT'" type="warning" @click="goPricing"
          >去折扣清仓</el-button
        >
        <el-button v-else type="success" :loading="restocking" @click="onRestock">补货入库</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { stockAlertPage, handleStockAlert, restockAdvice } from '@/api/stockAlert'
import { purchaseCreate, purchaseReceive, supplierList } from '@/api/merchant'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'
import { isImageRef } from '@/utils/productImage'

const router = useRouter()
const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('PENDING')

const statusTypeMap = { PENDING: 'warning', HANDLED: 'success', IGNORED: 'info' }
function statusType(s) {
  return statusTypeMap[s] || 'info'
}
// ABC 分类标签配色（论文 4.2）：A 重点品 / B 次重点 / C 长尾
const abcTypeMap = { A: 'danger', B: 'warning', C: 'info' }
function abcType(level) {
  return abcTypeMap[level] || 'info'
}

async function load() {
  loading.value = true
  try {
    const res = await stockAlertPage({ status: statusFilter.value, page: page.value, size: size.value })
    rows.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (e) {
    console.warn('[merchant/StockAlerts] 库存预警加载失败', e)
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  page.value = 1
  load()
}

async function onHandle(row) {
  await ElMessageBox.confirm(`确认将「${row.productName}」的库存预警标记为已处理？`, '处理预警', { type: 'warning' })
  await handleStockAlert(row.id)
  ElMessage.success('已处理')
  load()
}

function goProducts() {
  router.push('/merchant/products')
}

/** 临期预警 → 跳动态定价（做临期折扣清仓） */
function goPricing() {
  router.push('/merchant/dynamic-pricing')
}

// 补货建议（后端双约束算法：防缺货 vs 防损耗）
const restockVisible = ref(false)
const restocking = ref(false)
const restockRow = ref(null)
const restockQty = ref(100)
const restockSupplier = ref('')
const restockSupplierId = ref(null)
const restockSuppliers = ref([])
const advice = ref(null)
// 过期资质不可选：补货会立即入库，过期供应商必然被服务端拦截，提前在控件上禁用
const restockSupplierOptions = computed(() =>
  restockSuppliers.value.map((s) => ({ ...s, expired: s.qualificationStatus === 'EXPIRED' }))
)
const expiredSupplierCount = computed(
  () => restockSupplierOptions.value.filter((s) => s.expired).length
)

async function openRestock(row) {
  restockRow.value = row
  restockSupplier.value = ''
  restockSupplierId.value = null
  restockQty.value = 10
  advice.value = null
  restockVisible.value = true
  // 加载供应商档案：补货单优先关联档案（supplierId），加载失败时回落自由文本
  try {
    const sr = await supplierList()
    restockSuppliers.value = sr.data || []
  } catch (e) {
    restockSuppliers.value = []
  }
  try {
    // 先取后端建议：覆盖天数受剩余保质期约束，冲突时给出折扣清仓结论
    const res = await restockAdvice(row.productId)
    advice.value = res.data
    if (res.data.decision === 'RESTOCK' && res.data.suggestQty > 0) {
      restockQty.value = res.data.suggestQty
    } else {
      // 建议补货但数量为 0 / 无销量数据时，回落到「补到阈值 2 倍」的经验值
      restockQty.value = Math.max(10, (row.alertThreshold || 0) * 2 - (row.currentStock || 0))
    }
  } catch (e) {
    // 建议接口异常时保持经验值，不阻塞补货流程
    restockQty.value = Math.max(10, (row.alertThreshold || 0) * 2 - (row.currentStock || 0))
  }
}

async function onRestock() {
  if (!restockRow.value) return
  restocking.value = true
  try {
    const created = await purchaseCreate({
      productId: restockRow.value.productId,
      quantity: restockQty.value,
      supplierId: restockSupplierId.value,
      supplier: restockSupplier.value
    })
    await purchaseReceive(created.data.id)
    ElMessage.success('入库成功，库存已更新，预警已解除')
    restockVisible.value = false
    load()
  } finally {
    restocking.value = false
  }
}

/** 导出当前筛选条件下的库存预警 */
async function doExport() {
  const res = await stockAlertPage({ status: statusFilter.value, page: 1, size: 500 })
  const n = exportCsv(
    '库存预警',
    [
      { prop: (r) => r.alertTypeText || '低库存', label: '类型' },
      { prop: 'productName', label: '商品' },
      { prop: 'currentStock', label: '当前库存' },
      { prop: 'alertThreshold', label: '预警阈值' },
      { prop: 'avgDaily', label: '日均销量' },
      { prop: 'daysToStockout', label: '预计可售天数' },
      { prop: 'stockoutHint', label: '断货提示' },
      { prop: (r) => r.statusText || r.status, label: '状态' },
      { prop: 'createdAt', label: '预警时间', format: formatTime }
    ],
    res.data?.records || []
  )
  ElMessage.success(`已导出 ${n} 条`)
}

onMounted(load)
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
.hint {
  color: var(--text-4);
  font-size: 12px;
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
.stock-low {
  color: var(--brand-price);
  font-weight: 700;
}
.danger {
  color: var(--brand-price);
  font-weight: 600;
}
.threshold {
  color: var(--text-4);
}

.restock-head {
  font-size: var(--fs-base);
  color: var(--text-2);
}

.restock-tip {
  font-size: 12px;
  color: var(--text-4);
  margin: 0;
}

.expired-sup-tip {
  font-size: 12px;
  color: var(--brand-price);
  margin: -4px 0 8px 90px;
}

/* 补货建议卡片（双约束：防缺货 vs 防损耗） */
.advice-box {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 8px;
  border: 1px solid var(--green-tint-soft);
  background: var(--green-tint-soft);
}
.advice-box.advice-warn {
  border-color: var(--red-tint-soft);
  background: var(--red-tint-soft);
}
.advice-top {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}
.advice-qty {
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--brand-green);
}
.advice-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--text-2);
}
.advice-metrics b {
  color: var(--text-1);
}
.advice-params {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed rgba(0, 0, 0, 0.08);
}
.params-title {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-bottom: 8px;
  letter-spacing: 0.02em;
}
.params-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(104px, 1fr));
  gap: 12px;
}
.param {
  display: flex;
  flex-direction: column;
  gap: 5px;
  align-items: flex-start;
}
.param-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.param-value {
  font-size: 15px;
  font-weight: 700;
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
.param-value.rop {
  color: var(--brand-green);
}
.text-danger {
  color: var(--brand-price) !important;
}
.advice-reason {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--text-2);
  line-height: 1.6;
}
</style>
