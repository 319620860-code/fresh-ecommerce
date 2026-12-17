<template>
  <div class="merchant-purchases">
    <el-row :gutter="12" class="stats-row">
      <el-col :span="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">已入库采购额</div>
          <div class="stat-value">¥{{ fmtMoney(stats.totalAmount) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">待入库（{{ stats.pendingCount || 0 }} 单）</div>
          <div class="stat-value">¥{{ fmtMoney(stats.pendingAmount) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">已作废</div>
          <div class="stat-value">{{ stats.cancelledCount || 0 }} 单</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">采购额最高供应商</div>
          <div class="stat-value stat-sm">{{ topSupplier || '—' }}</div>
        </el-card>
      </el-col>
    </el-row>

    <!-- 智能补货建议（以销定采联动）：预测 → 补货建议 → 一键生成采购单 -->
    <el-card v-if="suggestions.length || suggestionsLoading" shadow="never" class="sug-card">
      <template #header>
        <div class="sug-header">
          <span>智能补货建议（以销定采）</span>
          <span class="sug-sub">按近 14 天动销 + ABC 分级 + 动态安全库存计算 ROP，越快断货越靠前；供应商自动推荐（可改选，资质过期不可选），建议补货量与单价均可手动修改，单价留空按最近采购价/成本价</span>
        </div>
      </template>
      <el-table :data="suggestions" v-loading="suggestionsLoading" border size="small">
        <el-table-column label="商品" min-width="200">
          <template #default="{ row }">{{ row.productName }}</template>
        </el-table-column>
        <el-table-column label="当前库存 / ROP" width="130" align="center">
          <template #default="{ row }">{{ row.currentStock }} / {{ row.rop }}</template>
        </el-table-column>
        <el-table-column label="可售天数" width="90" align="center">
          <template #default="{ row }">{{ row.daysToStockout >= 999 ? '—' : row.daysToStockout }}</template>
        </el-table-column>
        <el-table-column prop="abcLevel" label="ABC" width="70" align="center" />
        <el-table-column label="建议补货" width="100" align="center">
          <template #default="{ row }">
            <span class="sug-qty">{{ row.suggestQty }} 件</span>
          </template>
        </el-table-column>
        <el-table-column label="建议单价" width="120" align="center">
          <template #default="{ row }">
            <el-input-number
              v-model="row.unitPrice"
              :min="0.01"
              :max="99999"
              :precision="2"
              :step="0.5"
              :controls="false"
              size="small"
              placeholder="填单价"
              style="width: 100px"
            />
          </template>
        </el-table-column>
        <el-table-column label="推荐供应商" min-width="200">
          <template #default="{ row }">
            <el-select
              v-model="row.supplierId"
              size="small"
              filterable
              clearable
              placeholder="请选择供应商"
              style="width: 100%"
            >
              <el-option
                v-for="s in supplierOptions"
                :key="s.id"
                :label="s.expired ? `${s.name}（资质过期）` : s.name"
                :value="s.id"
                :disabled="s.expired"
              />
            </el-select>
            <div v-if="!row.supplierId" class="sug-sup-tip">未选择供应商时不可生成</div>
          </template>
        </el-table-column>
        <el-table-column label="履约评分" width="120" align="center">
          <template #default="{ row }">
            <el-tooltip
              v-if="row.supplierWarning"
              :content="row.supplierWarning"
              placement="top"
            >
              <el-tag type="danger" size="small" effect="plain">
                {{ row.supplierScore ?? '—' }} · {{ row.supplierGrade || 'N' }}
              </el-tag>
            </el-tooltip>
            <el-tag v-else-if="row.supplierScore != null" type="success" size="small" effect="plain">
              {{ row.supplierScore }} · {{ row.supplierGrade }}
            </el-tag>
            <span v-else class="sug-sup-tip">无采购记录</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              type="primary"
              size="small"
              :loading="creatingSugId === row.productId"
              @click="onCreateFromSuggestion(row)"
              >一键生成采购单</el-button
            >
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never">
      <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px">
        <el-tabs v-model="statusFilter" @tab-change="onFilterChange">
          <el-tab-pane label="待入库" name="PENDING" />
          <el-tab-pane label="已入库" name="STOCKED" />
          <el-tab-pane label="已作废" name="CANCELLED" />
          <el-tab-pane label="全部" name="" />
        </el-tabs>
        <div>
          <el-button style="margin-right: 8px" @click="openBatches">临期批次</el-button>
          <el-button type="primary" @click="openCreate">新建采购单</el-button>
        </div>
      </div>

      <el-table :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="purchaseNo" label="采购单号" width="190" />
        <el-table-column label="商品" min-width="220">
          <template #default="{ row }">
            <div class="prod">
              <img v-if="isImageRef(row.productImage)" :src="withImageVersion(row.productImage)" class="prod-img" alt="" />
              <img v-else :src="PRODUCT_PLACEHOLDER" class="ph-img" alt="暂无图片" />
              <span>{{ row.productName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="quantity" label="采购数量" width="110" align="center" />
        <el-table-column label="供应商" min-width="130">
          <template #default="{ row }">
            <span v-if="row.supplier">{{ row.supplier }}</span>
            <span v-else class="sup-empty">待选供应商</span>
          </template>
        </el-table-column>
        <el-table-column label="采购单价" width="110" align="center">
          <template #default="{ row }">{{ row.unitPrice != null ? '¥' + row.unitPrice : '-' }}</template>
        </el-table-column>
        <el-table-column label="金额" width="120" align="center">
          <template #default="{ row }">{{ row.amount != null ? '¥' + row.amount : '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 'STOCKED' ? 'success' : row.status === 'CANCELLED' ? 'info' : 'warning'">{{ row.statusText }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" min-width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 'PENDING'">
              <el-button link type="primary" @click="openEditSupplier(row)">改供应商</el-button>
              <el-button link type="success" :loading="receivingId === row.id" @click="onReceive(row)">入库</el-button>
              <el-button link type="danger" :loading="cancellingId === row.id" @click="onCancel(row)">作废</el-button>
            </template>
            <template v-else-if="row.status === 'STOCKED'">
              <el-button
                v-if="(row.returnedQty || 0) < row.quantity"
                link
                type="warning"
                @click="openReturn(row)"
                >退货</el-button
              >
              <span class="stocked-at">{{ formatTime(row.stockedAt, '') }}</span>
            </template>
            <span v-else-if="row.status === 'CANCELLED'" class="cancelled-text">已作废（不可操作）</span>
            <span v-else class="stocked-at">—</span>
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

    <!-- 新建采购单弹窗（多商品批量） -->
    <el-dialog v-model="dialogVisible" title="新建采购单（支持多商品一次提交）" width="680px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
        <div v-for="(it, idx) in form.items" :key="idx" class="item-row">
          <span class="row-no">{{ idx + 1 }}</span>
          <el-form-item :prop="'items.' + idx + '.productId'" class="cell-prod">
            <el-select v-model="it.productId" filterable placeholder="选择商品" class="w-prod">
              <el-option v-for="p in products" :key="p.id" :label="p.name" :value="p.id" />
            </el-select>
          </el-form-item>
          <el-form-item :prop="'items.' + idx + '.quantity'" class="cell-qty">
            <el-input-number v-model="it.quantity" :min="1" :max="999999" :controls="false" placeholder="数量" class="w-qty" />
          </el-form-item>
          <el-input-number v-model="it.unitPrice" :min="0.01" :precision="2" :step="0.5" :controls="false" placeholder="单价" class="w-price" />
          <el-date-picker
            v-model="it.expiresAt"
            type="datetime"
            placeholder="到期日（选填）"
            value-format="YYYY-MM-DDTHH:mm:ss"
            class="w-date"
          />
          <el-button v-if="form.items.length > 1" link type="danger" @click="removeItem(idx)">删除</el-button>
        </div>
        <el-button link type="primary" style="margin: 4px 0 14px 26px" @click="addItem">+ 添加商品</el-button>
        <el-form-item label="供应商">
          <el-select v-model="form.supplierId" clearable filterable placeholder="选择供应商（可选，批内共享）" style="width: 100%">
            <el-option
              v-for="s in supplierOptions"
              :key="s.id"
              :label="s.expired ? `${s.name}（资质过期）` : s.name"
              :value="s.id"
              :disabled="s.expired"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="100" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSave">保存（{{ form.items.length }} 行）</el-button>
      </template>
    </el-dialog>

    <!-- 待入库单：改供应商 / 采购单价 -->
    <el-dialog v-model="supplierDialogVisible" title="修改供应商 / 采购单价" width="460px">
      <el-form label-width="90px">
        <el-form-item label="采购单">
          <span>{{ supplierRow?.purchaseNo }} · {{ supplierRow?.productName }}</span>
        </el-form-item>
        <el-form-item label="供应商">
          <el-select
            v-model="supplierForm.supplierId"
            filterable
            clearable
            placeholder="待选供应商"
            style="width: 100%"
          >
            <el-option
              v-for="s in supplierOptions"
              :key="s.id"
              :label="s.expired ? `${s.name}（资质过期）` : s.name"
              :value="s.id"
              :disabled="s.expired"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="采购单价">
          <el-input-number
            v-model="supplierForm.unitPrice"
            :min="0.01"
            :precision="2"
            :step="0.5"
            :controls="false"
            placeholder="留空表示暂未定价"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="supplierDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="supplierSaving" @click="onSaveSupplier">保存</el-button>
      </template>
    </el-dialog>

    <!-- 采购退货弹窗 -->
    <el-dialog v-model="returnDialogVisible" title="采购退货" width="420px">
      <el-form ref="returnFormRef" :model="returnForm" :rules="returnRules" label-width="90px">
        <el-form-item label="商品">
          <span>{{ returnRow?.productName }}（本单采购 {{ returnRow?.quantity }} 件，已退 {{ returnRow?.returnedQty || 0 }} 件）</span>
        </el-form-item>
        <el-form-item label="退货数量" prop="quantity">
          <el-input-number
            v-model="returnForm.quantity"
            :min="1"
            :max="returnMaxQty"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="退货原因">
          <el-input v-model="returnForm.reason" maxlength="100" placeholder="选填，如：破损/变质/到货差异" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="returnDialogVisible = false">取消</el-button>
        <el-button type="warning" :loading="returning" @click="onReturn">确认退货</el-button>
      </template>
    </el-dialog>
    <!-- 临期批次弹窗（FIFO：按到期日升序，先到期先出） -->
    <el-dialog v-model="batchDialogVisible" title="批次库存（按到期日升序，先到期先出）" width="760px">
      <el-table :data="batchRows" v-loading="batchLoading" border stripe size="small">
        <el-table-column label="批次号" width="150">
          <template #default="{ row }">{{ row.batchNo || row.purchaseNo }}</template>
        </el-table-column>
        <el-table-column prop="productName" label="商品" min-width="150" />
        <el-table-column prop="remaining" label="剩余量" width="90" align="center" />
        <el-table-column prop="supplier" label="供应商" min-width="110">
          <template #default="{ row }">{{ row.supplier || '—' }}</template>
        </el-table-column>
        <el-table-column label="到期时间" width="160">
          <template #default="{ row }">{{ formatTime(row.expiresAt, '') }}</template>
        </el-table-column>
        <el-table-column label="距到期" width="100" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.daysLeft == null" type="info">—</el-tag>
            <el-tag v-else-if="row.daysLeft < 0" type="danger">已过期</el-tag>
            <el-tag v-else-if="row.daysLeft <= 3" type="danger">{{ row.daysLeft }} 天</el-tag>
            <el-tag v-else-if="row.daysLeft <= 7" type="warning">{{ row.daysLeft }} 天</el-tag>
            <el-tag v-else type="success">{{ row.daysLeft }} 天</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="!batchLoading && batchRows.length === 0" description="暂无带到期日的已入库批次" :image-size="80" />
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, onMounted, reactive, computed } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  purchaseList,
  purchaseBatchCreate,
  purchaseReceive,
  purchaseCancel,
  purchaseUpdate,
  purchaseReturn,
  purchaseStats,
  purchaseBatches,
  merchantProducts,
  supplierList
} from '@/api/merchant'
import { restockPurchase, restockSuggestions } from '@/api/stockAlert'
import { formatTime } from '@/utils/formatTime'
import { isImageRef, withImageVersion, PRODUCT_PLACEHOLDER } from '@/utils/productImage'

const rows = ref([])
const loading = ref(false)
const total = ref(0)
const page = ref(1)
const size = ref(10)
const statusFilter = ref('PENDING')

// ---- 采购统计卡 ----
const stats = ref({})
const topSupplier = computed(() => {
  const first = (stats.value.supplierRank || [])[0]
  return first ? `${first.supplierName}（¥${fmtMoney(first.amount)}）` : ''
})

function fmtMoney(v) {
  if (v == null) return '0.00'
  return Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

async function loadStats() {
  try {
    const res = await purchaseStats()
    stats.value = res.data || {}
  } catch (e) {
    /* 统计失败不阻塞主列表 */
  }
}

// ---- 临期批次（FIFO） ----
const batchDialogVisible = ref(false)
const batchLoading = ref(false)
const batchRows = ref([])

async function openBatches() {
  batchDialogVisible.value = true
  batchLoading.value = true
  try {
    const res = await purchaseBatches({})
    batchRows.value = res.data || []
  } catch (e) {
    console.warn('[merchant/Purchases] 批次加载失败', e)
    batchRows.value = []
  } finally {
    batchLoading.value = false
  }
}

const dialogVisible = ref(false)
const saving = ref(false)
const receivingId = ref(null)
const cancellingId = ref(null)
const products = ref([])
const suppliers = ref([])
const supplierOptions = computed(() =>
  suppliers.value.map((s) => ({ ...s, expired: s.qualificationStatus === 'EXPIRED' }))
)

async function loadSuppliers() {
  try {
    const res = await supplierList()
    suppliers.value = res.data || []
  } catch (e) {
    suppliers.value = []
  }
}
const formRef = ref(null)

/** 空白明细行 */
function newItem() {
  return { productId: null, quantity: 100, unitPrice: null, batchNo: '', producedAt: null, expiresAt: null }
}
const form = reactive({ items: [newItem()], supplierId: null, remark: '' })

function addItem() {
  if (form.items.length >= 20) {
    ElMessage.warning('单次最多提交 20 行明细')
    return
  }
  form.items.push(newItem())
}

function removeItem(idx) {
  form.items.splice(idx, 1)
}
const rules = {
  productId: [{ required: true, message: '请选择商品', trigger: 'change' }],
  quantity: [{ required: true, message: '请填写采购数量', trigger: 'blur' }]
}

async function load() {
  loading.value = true
  try {
    const res = await purchaseList({ status: statusFilter.value, page: page.value, size: size.value })
    rows.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (e) {
    console.warn('[merchant/Purchases] 采购单加载失败', e)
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

async function openCreate() {
  // 两个下拉数据源互不依赖：任一侧失败也要打开弹窗，避免「按钮点了没反应」
  const [prod, sup] = await Promise.allSettled([
    merchantProducts({ page: 1, size: 500 }),
    supplierList()
  ])
  products.value = prod.status === 'fulfilled' ? prod.value.data?.records || [] : []
  suppliers.value = sup.status === 'fulfilled' ? sup.value.data || [] : []
  Object.assign(form, { items: [newItem()], supplierId: null, remark: '' })
  dialogVisible.value = true
}

async function onSave() {
  // 统一走 el-form 校验（rules 此前定义了却没绑，属死代码；服务端虽兜底，提示体验差）
  try {
    await formRef.value.validate()
  } catch (e) {
    return
  }
  saving.value = true
  try {
    await purchaseBatchCreate({
      items: form.items.map((it) => ({
        productId: it.productId,
        quantity: it.quantity,
        unitPrice: it.unitPrice == null ? null : it.unitPrice,
        batchNo: it.batchNo || null,
        producedAt: it.producedAt,
        expiresAt: it.expiresAt
      })),
      supplierId: form.supplierId,
      remark: form.remark
    })
    ElMessage.success(`已创建 ${form.items.length} 张采购单，记得入库`)
    dialogVisible.value = false
    await load()
    loadStats()
  } finally {
    saving.value = false
  }
}

/** 作废待入库采购单 */
async function onCancel(row) {
  await ElMessageBox.confirm(`确认作废采购单「${row.purchaseNo}」？作废后不可恢复。`, '作废采购单', {
    type: 'warning',
    confirmButtonText: '确认作废',
    cancelButtonText: '取消'
  })
  cancellingId.value = row.id
  try {
    await purchaseCancel(row.id)
    ElMessage.success('采购单已作废')
    await load()
    loadStats()
  } finally {
    cancellingId.value = null
  }
}

// ---- 采购退货 ----
const returnDialogVisible = ref(false)
const returning = ref(false)
const returnRow = ref(null)
const returnFormRef = ref(null)
const returnForm = reactive({ quantity: 1, reason: '' })
const returnMaxQty = computed(() =>
  returnRow.value ? Math.max(1, returnRow.value.quantity - (returnRow.value.returnedQty || 0)) : 1
)
const returnRules = {
  quantity: [{ required: true, message: '请填写退货数量', trigger: 'blur' }]
}

function openReturn(row) {
  returnRow.value = row
  Object.assign(returnForm, { quantity: 1, reason: '' })
  returnDialogVisible.value = true
}

async function onReturn() {
  if (!returnFormRef.value) return
  try { await returnFormRef.value.validate() } catch { return }
  returning.value = true
  try {
    await purchaseReturn(returnRow.value.id, { ...returnForm })
    ElMessage.success('退货成功，库存已扣减')
    returnDialogVisible.value = false
    await load()
    loadStats()
  } finally {
    returning.value = false
  }
}

async function onReceive(row) {
  await ElMessageBox.confirm(`确认「${row.productName}」入库 ${row.quantity} 件？入库后库存相应增加。`, '入库', {
    type: 'warning',
    confirmButtonText: '确认入库',
    cancelButtonText: '取消'
  })
  receivingId.value = row.id
  try {
    await purchaseReceive(row.id)
    ElMessage.success('入库成功，库存已更新')
    await load()
    loadStats()
  } finally {
    receivingId.value = null
  }
}

onMounted(() => {
  load()
  loadStats()
  loadSuppliers()
  loadSuggestions()
})

/* ---- 智能补货建议（以销定采联动：预测 → 补货建议 → 采购单） ---- */
const suggestions = ref([])
const suggestionsLoading = ref(false)
const creatingSugId = ref(null)

async function loadSuggestions() {
  suggestionsLoading.value = true
  try {
    if (!suppliers.value.length) await loadSuppliers()
    const res = await restockSuggestions()
    const usable = new Map(supplierOptions.value.filter((s) => !s.expired).map((s) => [s.id, s]))
    const list = Array.isArray(res.data) ? res.data : []
    // 服务端已剔除过期供应商；前端再兜底一次，避免供应商档案刚过期时仍默认选中
    suggestions.value = list.map((row) => {
      const hit = usable.get(row.supplierId)
      return { ...row, supplierId: hit ? hit.id : null, supplierName: hit ? hit.name : '待选供应商' }
    })
  } catch (e) {
    suggestions.value = []
  } finally {
    suggestionsLoading.value = false
  }
}

async function onCreateFromSuggestion(row) {
  const supplier = supplierOptions.value.find((s) => s.id === row.supplierId && !s.expired)
  if (!supplier) {
    ElMessage.warning(`请先为「${row.productName}」选择供应商；如无可用供应商，请到「供应商档案」新增或更新资质有效期`)
    return
  }
  try {
    await ElMessageBox.confirm(
      `按补货建议为「${row.productName}」生成采购单：补 ${row.suggestQty} 件，单价 ${
        row.unitPrice != null ? '¥' + row.unitPrice : '按最近采购价/成本价'
      }，供应商 ${supplier.name}。确认生成？`,
      '智能补货 → 采购单',
      { type: 'info', confirmButtonText: '生成采购单', cancelButtonText: '再想想' }
    )
  } catch (e) {
    return
  }
  creatingSugId.value = row.productId
  try {
    await restockPurchase(row.productId, undefined, supplier.id, row.unitPrice ?? undefined)
    ElMessage.success('采购单已生成（待入库），可在「待入库」中收货')
    load()
    loadStats()
    loadSuggestions()
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '生成失败，请稍后重试')
  } finally {
    creatingSugId.value = null
  }
}

/* ---- 待入库单改供应商 / 单价 ---- */
const supplierDialogVisible = ref(false)
const supplierSaving = ref(false)
const supplierRow = ref(null)
const supplierForm = reactive({ supplierId: null, unitPrice: null })

async function openEditSupplier(row) {
  supplierRow.value = row
  supplierForm.supplierId = row.supplierId ?? null
  supplierForm.unitPrice = row.unitPrice ?? null
  if (!suppliers.value.length) await loadSuppliers()
  supplierDialogVisible.value = true
}

async function onSaveSupplier() {
  supplierSaving.value = true
  try {
    await purchaseUpdate(supplierRow.value.id, {
      supplierId: supplierForm.supplierId ?? null,
      unitPrice: supplierForm.unitPrice == null ? null : supplierForm.unitPrice
    })
    ElMessage.success('采购单已更新')
    supplierDialogVisible.value = false
    await load()
    loadStats()
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '保存失败，请稍后重试')
  } finally {
    supplierSaving.value = false
  }
}
</script>

<style scoped>
.sug-card {
  margin-bottom: 16px;
}
.sug-header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.sug-sub {
  font-size: 12px;
  color: var(--text-3);
}
.sug-qty {
  font-weight: 700;
  color: var(--brand-green-deep, #15803d);
}
.sug-sup-tip {
  margin-top: 2px;
  font-size: 11px;
  color: var(--el-color-warning, #e6a23c);
}
.sup-empty {
  color: var(--text-3, #909399);
}
.item-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.row-no {
  width: 18px;
  color: var(--text-4);
  font-size: var(--fs-xs);
  text-align: right;
}
.w-prod {
  width: 220px;
}
.w-qty {
  width: 90px;
}
.w-price {
  width: 100px;
}
/* 明细行内嵌 el-form-item：去自带边距/内容行高，保持原有单行紧凑布局 */
.item-row :deep(.el-form-item) {
  margin: 0;
}
.item-row :deep(.el-form-item__content) {
  margin-left: 0 !important;
}
.item-row :deep(.el-form-item__error) {
  position: absolute;
  white-space: nowrap;
}
.w-date {
  width: 180px;
}
.stats-row {
  margin-bottom: 12px;
}
.stat-card :deep(.el-card__body) {
  padding: 14px 16px;
}
.stat-label {
  color: var(--text-4);
  font-size: var(--fs-xs);
  margin-bottom: 6px;
}
.stat-value {
  font-size: 22px;
  font-weight: 600;
  color: var(--text-1);
}
.stat-value.stat-sm {
  font-size: 16px;
  line-height: 30px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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
.stocked-at {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
.cancelled-text {
  color: var(--text-3, #909399);
  font-size: var(--fs-xs, 12px);
}
</style>
