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
            天日均销量预测。注意：预警窗口为 7 天，工作台的「临期货值」按 D-3 口径计算。</span
          >
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
        </div>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe empty-text="暂无库存预警：当前没有低库存 / 临期商品，或已全部处理">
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
              <img v-if="isImageRef(row.productImage)" :src="withImageVersion(row.productImage)" class="prod-img" alt="" />
              <img v-else :src="PRODUCT_PLACEHOLDER" class="ph-img" alt="暂无图片" />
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
            <el-tag :type="statusType(row.status)">{{ row.statusText || label(STOCK_ALERT_STATUS, row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处置" min-width="220">
          <template #default="{ row }">
            <template v-if="row.status === 'HANDLED'">
              <div class="handle-main">
                <el-tag size="small" type="success" effect="plain">{{ row.handledActionText || '已处理' }}</el-tag>
                <span v-if="row.handledQuantity != null" class="handle-qty">+{{ row.handledQuantity }} 件</span>
                <span v-if="row.handledRefNo" class="handle-ref">{{ row.handledRefNo }}</span>
              </div>
              <div class="handle-meta">
                <span v-if="row.handledByName">{{ row.handledByName }}</span>
                <span v-if="row.handledAt">{{ formatTime(row.handledAt) }}</span>
              </div>
              <div v-if="row.handledRemark" class="handle-remark">{{ row.handledRemark }}</div>
            </template>
            <span v-else class="done">—</span>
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
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="openHandle(row)"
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

    <!-- 库存预警具体处置（补货 / 调阈值 / 下架 / 临期促销） -->
    <el-dialog v-model="handleVisible" title="处置库存预警" width="540px" :close-on-click-modal="false">
      <div v-if="handleRow" class="handle-head">
        <div>商品：<b>{{ handleRow.productName }}</b></div>
        <div>
          当前库存：<span class="stock-low">{{ handleRow.currentStock }}</span>
          ｜ 预警：{{ handleRow.alertTypeText || '低库存' }}
          <template v-if="handleRow.alertType !== 'EXPIRING'">（阈值 ≤ {{ handleRow.alertThreshold }}）</template>
        </div>
      </div>

      <el-form label-width="104px" style="margin-top: 12px">
        <el-form-item label="处置方式">
          <el-radio-group v-model="handleForm.action">
            <el-radio-button value="RESTOCK">补货</el-radio-button>
            <el-radio-button value="ADJUST_THRESHOLD">调整阈值</el-radio-button>
            <el-radio-button value="OFF_SHELF">下架商品</el-radio-button>
            <el-radio-button value="EXPIRING_PROMO">临期促销</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <template v-if="handleForm.action === 'RESTOCK'">
          <el-form-item label="补货数量">
            <el-input-number v-model="handleForm.quantity" :min="1" :max="99999" style="width: 100%" />
          </el-form-item>
          <el-form-item v-if="handleSuppliers.length" label="供应商">
            <el-select
              v-model="handleForm.supplierId"
              clearable
              filterable
              placeholder="可选，关联供应商档案"
              style="width: 100%"
            >
              <el-option
                v-for="s in handleSupplierOptions"
                :key="s.id"
                :label="s.expired ? `${s.name}（资质过期）` : s.name"
                :value="s.id"
                :disabled="s.expired"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="采购单价">
            <el-input-number
              v-model="handleForm.unitPrice"
              :min="0"
              :precision="2"
              placeholder="不填按最近采购价/成本价"
              style="width: 100%"
            />
          </el-form-item>
          <p class="handle-tip">提交后立即生成采购单并入库，库存、成本价与批次到期日同步更新。</p>
        </template>

        <template v-else-if="handleForm.action === 'ADJUST_THRESHOLD'">
          <el-form-item label="新预警阈值">
            <el-input-number v-model="handleForm.threshold" :min="1" :max="9999" style="width: 100%" />
          </el-form-item>
          <p class="handle-tip">库存低于该阈值时重新触发低库存预警。</p>
        </template>

        <template v-else-if="handleForm.action === 'OFF_SHELF'">
          <p class="handle-tip">下架后前台该商品不可购买，可再次上架。</p>
        </template>

        <template v-else-if="handleForm.action === 'EXPIRING_PROMO'">
          <el-form-item label="促销方式">
            <el-radio-group v-model="handleForm.promoMode">
              <el-radio value="RATE">折扣</el-radio>
              <el-radio value="PRICE">临期价</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="handleForm.promoMode === 'RATE'" label="折扣率">
            <el-input-number
              v-model="handleForm.discountRate"
              :min="0.1"
              :max="0.9"
              :step="0.1"
              :precision="1"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item v-else label="临期价">
            <el-input-number v-model="handleForm.promoPrice" :min="0.01" :precision="2" style="width: 100%" />
          </el-form-item>
          <p class="handle-tip">促销后会写入价格变更记录，可在「价格变更记录」回溯。</p>
        </template>

        <el-form-item label="备注">
          <el-input
            v-model="handleForm.remark"
            type="textarea"
            :rows="2"
            maxlength="200"
            show-word-limit
            placeholder="处置说明（可选）"
          />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="handleVisible = false">取消</el-button>
        <el-button type="primary" :loading="handleLoading" @click="submitHandle">确认处置</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { stockAlertPage, handleStockAlert, restockAdvice } from '@/api/stockAlert'
import { purchaseCreate, purchaseReceive, supplierList } from '@/api/merchant'
import { exportCsv } from '@/utils/exportCsv'
import { formatTime } from '@/utils/formatTime'
import { STOCK_ALERT_STATUS, label } from '@/utils/labels'
import { isImageRef, withImageVersion, PRODUCT_PLACEHOLDER } from '@/utils/productImage'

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

/* ---------------- 处置弹窗（补货 / 调阈值 / 下架 / 临期促销） ---------------- */
const handleVisible = ref(false)
const handleLoading = ref(false)
const handleRow = ref(null)
const handleSuppliers = ref([])
const handleForm = ref({
  action: 'RESTOCK',
  quantity: 10,
  supplierId: null,
  unitPrice: null,
  threshold: 10,
  promoMode: 'RATE',
  discountRate: 0.7,
  promoPrice: null,
  remark: ''
})
const handleSupplierOptions = computed(() =>
  handleSuppliers.value.map((s) => ({ ...s, expired: s.qualificationStatus === 'EXPIRED' }))
)

async function openHandle(row) {
  handleRow.value = row
  handleSuppliers.value = []
  handleForm.value = {
    action: 'RESTOCK',
    quantity: Math.max(10, (row.alertThreshold || 0) * 2 - (row.currentStock || 0)),
    supplierId: null,
    unitPrice: null,
    threshold: row.alertThreshold || 10,
    promoMode: 'RATE',
    discountRate: 0.7,
    promoPrice: null,
    remark: ''
  }
  handleVisible.value = true
  try {
    const res = await supplierList()
    handleSuppliers.value = res.data || []
  } catch (e) {
    handleSuppliers.value = []
  }
}

function actionPayload() {
  const f = handleForm.value
  const payload = { action: f.action, remark: f.remark }
  if (f.action === 'RESTOCK') {
    payload.quantity = f.quantity
    if (f.supplierId) payload.supplierId = f.supplierId
    if (f.unitPrice != null) payload.unitPrice = f.unitPrice
  } else if (f.action === 'ADJUST_THRESHOLD') {
    payload.threshold = f.threshold
  } else if (f.action === 'EXPIRING_PROMO') {
    if (f.promoMode === 'RATE') payload.discountRate = f.discountRate
    else payload.promoPrice = f.promoPrice
  }
  return payload
}

async function submitHandle() {
  if (!handleRow.value) return
  handleLoading.value = true
  try {
    const res = await handleStockAlert(handleRow.value.id, actionPayload())
    ElMessage.success(res.data?.message || '处置完成')
    handleVisible.value = false
    load()
  } finally {
    handleLoading.value = false
  }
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
      { prop: (r) => r.handledActionText || (r.status === 'HANDLED' ? '已处理' : ''), label: '处置方式' },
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
.done {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.handle-head {
  font-size: var(--fs-base);
  color: var(--text-2);
  line-height: 1.8;
}
.handle-tip {
  margin: 0 0 8px 104px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.handle-main {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.handle-qty {
  color: var(--brand-green);
  font-weight: 600;
}
.handle-ref {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.handle-meta {
  display: flex;
  gap: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}
.handle-remark {
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-top: 2px;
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
