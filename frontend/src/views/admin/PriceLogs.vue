<template>
  <div class="admin-price-logs">
    <el-alert
      :type="overviewType"
      :closable="false"
      show-icon
      :title="overviewText"
      class="overview-alert"
    />

    <el-card shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-select
            v-model="selectedId"
            filterable
            remote
            clearable
            reserve-keyword
            :remote-method="searchProducts"
            :loading="searching"
            placeholder="输入商品名称搜索（含下架商品）"
            style="width: 340px"
            @change="onProductChange"
          >
            <el-option v-for="p in productOptions" :key="p.id" :label="p.name" :value="p.id">
              <span class="opt-name">{{ p.name }}</span>
              <span class="opt-sub">#{{ p.id }} · ¥{{ money(p.price) }}</span>
            </el-option>
          </el-select>
          <el-button :loading="searching" @click="searchProducts('')">刷新商品</el-button>
          <el-button v-if="selectedProduct" @click="openProduct">查看商品</el-button>
          <el-button v-if="selectedProduct" text @click="copyProductId">复制商品 ID</el-button>
        </div>
        <div class="toolbar-right">
          <el-switch v-model="onlyWarning" active-text="只看有毛利告警" />
          <el-switch v-model="onlyDown" active-text="只看降价" />
          <el-select v-model="limit" style="width: 120px" @change="loadLogs">
            <el-option :value="50" label="最近 50 条" />
            <el-option :value="100" label="最近 100 条" />
            <el-option :value="200" label="最近 200 条" />
          </el-select>
          <el-button :disabled="!selectedId" :loading="logsLoading" @click="loadLogs(true)">
            刷新记录
          </el-button>
        </div>
      </div>

      <el-descriptions v-if="selectedProduct" :column="4" border size="small" class="product-desc">
        <el-descriptions-item label="商品">
          {{ selectedProduct.name }}
          <span class="cell-sub">#{{ selectedProduct.id }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="当前售价">
          ¥{{ money(selectedProduct.price) }}
        </el-descriptions-item>
        <el-descriptions-item label="商家 ID">
          {{ selectedProduct.merchantId ?? '--' }}
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="selectedProduct.status === 1 ? 'success' : 'info'" size="small">
            {{ selectedProduct.status === 1 ? '上架' : '下架' }}
          </el-tag>
        </el-descriptions-item>
      </el-descriptions>

      <div class="kpi-grid">
        <el-card shadow="hover" class="stat-card" @click="clearFilters">
          <div class="stat-body">
            <div class="stat-label">改价次数</div>
            <div class="stat-value">{{ logStats.count }}</div>
            <div class="stat-sub">当前商品最近 {{ limit }} 条记录内，已应用下方筛选</div>
          </div>
        </el-card>
        <el-card shadow="hover" class="stat-card down" @click="applyOnlyDown">
          <div class="stat-body">
            <div class="stat-label">降价次数</div>
            <div class="stat-value">{{ logStats.down }}</div>
            <div class="stat-sub">新售价低于原售价的条数；点击只看降价</div>
          </div>
        </el-card>
        <el-card shadow="hover" class="stat-card up">
          <div class="stat-body">
            <div class="stat-label">涨价次数</div>
            <div class="stat-value">{{ logStats.up }}</div>
            <div class="stat-sub">新售价高于原售价的条数</div>
          </div>
        </el-card>
        <el-card shadow="hover" class="stat-card warn" @click="applyOnlyWarning">
          <div class="stat-body">
            <div class="stat-label">有毛利告警</div>
            <div class="stat-value">{{ logStats.warnings }}</div>
            <div class="stat-sub">新售价低于成本 ×（1 + 毛利下限）的条数；点击只看告警</div>
          </div>
        </el-card>
      </div>

      <div class="meta-note">
        统计口径：只统计当前商品「最近 {{ limit }} 条」改价记录（已应用「只看告警 / 只看降价」），
        按变更时间倒序实时查询，不缓存；改价次数含涨价、降价与持平。
        <span v-if="logStats.latestAt">最近一次改价：{{ formatTime(logStats.latestAt) }}。</span>
        <span v-else>当前范围内没有改价记录。</span>
      </div>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <div class="result-bar">
        <span class="result-count">
          {{ selectedProduct ? selectedProduct.name : '未选择商品' }} · 共
          <b>{{ shownLogs.length }}</b> 条{{ filtersActive ? '（已筛选）' : '' }}
        </span>
        <span class="hint">列表按变更时间倒序；每条记录回答：谁、何时、原价 → 新价、来源、是否触及毛利下限</span>
      </div>

      <el-table ref="logsRef" :data="shownLogs" v-loading="logsLoading || probing" border stripe>
        <el-table-column label="变更时间" min-width="155">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作人" min-width="130">
          <template #default="{ row }">
            <span>{{ row.operatorName || '系统 / 未知' }}</span>
            <div v-if="row.operatorId" class="cell-sub">账号 #{{ row.operatorId }}</div>
          </template>
        </el-table-column>
        <el-table-column label="售价变更" min-width="210">
          <template #default="{ row }">
            <div class="price-change">
              <span class="price-old">¥{{ money(row.oldPrice) }}</span>
              <span class="arrow">→</span>
              <span class="price-new" :class="priceClass(row)">¥{{ money(row.newPrice) }}</span>
              <span class="delta" :class="priceClass(row)">{{ priceDelta(row) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="划线价变更" min-width="175">
          <template #default="{ row }">
            <span v-if="samePrice(row.oldOriginalPrice, row.newOriginalPrice)" class="cell-sub">
              未变化
            </span>
            <span v-else>
              ¥{{ money(row.oldOriginalPrice) }} → ¥{{ money(row.newOriginalPrice) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="120">
          <template #default="{ row }">
            <el-tooltip :content="'来源码：' + (row.source || '—')" placement="top">
              <el-tag :type="sourceType(row.source)" size="small" effect="plain">
                {{ sourceLabel(row) }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="来源单据" width="130">
          <template #default="{ row }">
            <span v-if="row.refId">{{ refLabel(row) }} #{{ row.refId }}</span>
            <span v-else class="cell-sub">—</span>
          </template>
        </el-table-column>
        <el-table-column label="毛利告警" min-width="170">
          <template #default="{ row }">
            <el-tooltip
              v-if="row.warningCode"
              :content="warningLabel(row.warningCode) + '（' + row.warningCode + '）：' + (row.warningMessage || '新售价低于成本安全线')"
              placement="top"
              :show-after="200"
            >
              <el-tag type="danger" size="small" class="warning-tag" @click="applyOnlyWarning">
                {{ warningLabel(row.warningCode) }}
              </el-tag>
            </el-tooltip>
            <span v-else class="cell-sub">未触及</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openProduct">查看商品</el-button>
            <el-button link @click="copyRowPrice(row)">复制价格</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <div class="empty-wrap">
            <el-empty :description="emptyDescription" />
            <div class="empty-actions">
              <el-button v-if="filtersActive" @click="clearFilters">清除筛选</el-button>
              <el-button type="primary" plain :loading="probing" @click="pickSampleProduct">
                找最近有改价的商品
              </el-button>
            </div>
            <div class="cell-sub empty-tip">
              改价记录在改价成功时写入，按商品分别保存；从未改价的商品、或超出「最近 N 条」范围的历史记录不会出现在这里。
            </div>
          </div>
        </template>
      </el-table>

      <div class="footnote">
        口径说明：变动额 = 新售价 − 原售价（单位：元，正数为涨价、负数为降价、0 为持平）。
        售价、划线价、变动额均为含税展示价；改价记录在每次改价成功时写入，按商品分别保存，
        列表按变更时间倒序、随点「刷新记录」更新。
        <br />
        告警阈值：毛利率 =（售价 − 成本）÷ 售价，低于 8% 记「毛利率过低」；折扣 = 1 − 售价 ÷ 划线价，
        超过 50% 记「折扣力度超 50%」；新售价低于成本 ×（1 + 商品毛利下限）记「低于毛利下限」。
        历史成本未单独留存，因此告警只作排查提示，不代表变更发生时的真实毛利。
        <br />
        告警处置：先点「查看商品」核对当前售价与成本，确认无误后到商品编辑页调价或复核成本；
        本页只做审计留痕，不提供直接改价，避免审计与改价相互覆盖。
      </div>
    </el-card>

    <!-- 剪贴板不可用时的兜底：把整行文本摊开，允许手动全选复制 -->
    <el-dialog v-model="fallbackVisible" title="请手动复制这行记录" width="560px" append-to-body>
      <div class="fallback-guide">
        浏览器当前不允许自动写入剪贴板。下方文本已全选，可直接按 Ctrl+C（Mac 为 ⌘+C）复制；
        也可以手动选中需要的部分。
      </div>
      <el-input
        ref="fallbackInputRef"
        v-model="fallbackText"
        type="textarea"
        :rows="5"
        readonly
        class="fallback-input"
        @focus="selectFallback"
      />
      <template #footer>
        <el-button @click="fallbackVisible = false">关闭</el-button>
        <el-button type="primary" @click="selectFallback">全选文本</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { adminPriceLogs, adminProductSearch } from '@/api/admin'
import { formatTime } from '@/utils/formatTime'
import { scrollToResult } from '@/utils/scrollToResult'
import { PRICE_SOURCE, PRICE_WARNING } from '@/utils/labels'
import { humanError } from '@/utils/error'

const route = useRoute()
const router = useRouter()

const productOptions = ref([])
const selectedId = ref(null)
const selectedProduct = ref(null)
const searching = ref(false)
const probing = ref(false)

const logs = ref([])
const logsLoading = ref(false)
const limit = ref(50)
const logsRef = ref(null)
const errorText = ref('')
const onlyWarning = ref(false)
const onlyDown = ref(false)

const SOURCE_TYPES = {
  ADMIN_PRICE_ADJUST: 'danger',
  MERCHANT_PRODUCT_EDIT: 'primary',
  PROMOTION_AUTO: 'success',
  STOCK_ALERT_PROMO: 'warning',
  MANUAL: 'primary',
  DYNAMIC_PRICING: 'success',
  SECKILL: 'warning',
  BATCH_IMPORT: 'info',
  COST_IMPORT: 'info',
  PRICE_GUARD: 'danger'
}
const REF_LABELS = { DYNAMIC_PRICING: '折扣提醒' }

function sourceType(source) {
  return SOURCE_TYPES[source] || 'info'
}
function sourceLabel(row) {
  if (row.sourceLabel) return row.sourceLabel
  if (!row.source) return '—'
  return PRICE_SOURCE[row.source] || `未识别（${row.source}）`
}
function warningLabel(code) {
  if (!code) return '—'
  return PRICE_WARNING[code] || `未识别（${code}）`
}
function refLabel(row) {
  return REF_LABELS[row.source] || '业务单'
}
function money(v) {
  return v == null ? '—' : Number(v).toFixed(2)
}
function samePrice(a, b) {
  if (a == null || b == null) return a == null && b == null
  return Number(a) === Number(b)
}
function priceDelta(row) {
  if (row.oldPrice == null || row.newPrice == null) return ''
  const delta = Number(row.newPrice) - Number(row.oldPrice)
  if (!delta) return '持平'
  return `${delta > 0 ? '+' : ''}${delta.toFixed(2)} 元`
}
function priceClass(row) {
  if (row.oldPrice == null || row.newPrice == null) return ''
  const delta = Number(row.newPrice) - Number(row.oldPrice)
  if (delta < 0) return 'down'
  if (delta > 0) return 'up'
  return ''
}

/* ---------- 筛选与统计（均基于当前已加载记录） ---------- */
const filtersActive = computed(() => onlyWarning.value || onlyDown.value)

const shownLogs = computed(() =>
  logs.value.filter((row) => {
    if (onlyWarning.value && !row.warningCode) return false
    if (onlyDown.value && !(Number(row.newPrice) < Number(row.oldPrice))) return false
    return true
  })
)

const logStats = computed(() => {
  const result = { count: shownLogs.value.length, down: 0, up: 0, warnings: 0, latestAt: '' }
  for (const row of shownLogs.value) {
    const oldPrice = Number(row.oldPrice)
    const newPrice = Number(row.newPrice)
    if (Number.isFinite(oldPrice) && Number.isFinite(newPrice)) {
      if (newPrice < oldPrice) result.down += 1
      if (newPrice > oldPrice) result.up += 1
    }
    if (row.warningCode) result.warnings += 1
    if (!result.latestAt) result.latestAt = row.createdAt
  }
  return result
})

const emptyDescription = computed(() => {
  if (!selectedId.value) {
    return '还没有选择商品：改价记录按商品查看，先在上方搜索并选择商品'
  }
  if (filtersActive.value && logs.value.length) {
    return '当前筛选条件下没有记录：关闭「只看有毛利告警 / 只看降价」即可看到全部改价'
  }
  return '该商品暂无改价记录：可能从未改过价，或记录超出最近 N 条范围'
})

const overviewType = computed(() => {
  if (errorText.value) return 'error'
  if (!selectedId.value) return 'info'
  if (logStats.value.warnings > 0) return 'warning'
  return 'success'
})
const overviewText = computed(() => {
  if (!selectedId.value) {
    return '价格审计按商品查看：请先搜索并选择商品；也可点列表空状态里的「找最近有改价的商品」自动定位。'
  }
  if (errorText.value) return '改价记录加载失败，可点「刷新记录」重试'
  if (!shownLogs.value.length) {
    return `商品「${selectedProduct.value?.name || selectedId.value}」在当前条件下没有改价记录；可关闭筛选或放宽到最近 ${limit.value} 条。`
  }
  const s = logStats.value
  return `商品「${selectedProduct.value?.name || selectedId.value}」最近 ${limit.value} 条内共 ${s.count} 次改价：降价 ${s.down}、涨价 ${s.up}、毛利告警 ${s.warnings}。` +
    (s.warnings > 0 ? '告警只作排查提示，请核对成本后到商品编辑页调价或复核。' : '当前没有毛利告警。')
})

function applyOnlyWarning() {
  onlyWarning.value = true
  onlyDown.value = false
}
function applyOnlyDown() {
  onlyDown.value = true
  onlyWarning.value = false
}
function clearFilters() {
  onlyWarning.value = false
  onlyDown.value = false
}

/* ---------- 商品搜索（管理端，含下架） ---------- */
async function searchProducts(keyword) {
  searching.value = true
  try {
    const res = await adminProductSearch({ keyword: keyword || undefined, limit: 20 })
    productOptions.value = res.data || []
    if (selectedId.value) {
      const hit = productOptions.value.find((p) => p.id === selectedId.value)
      if (hit) selectedProduct.value = hit
    }
  } catch (e) {
    errorText.value = humanError(e, '商品搜索失败，请稍后重试')
    productOptions.value = []
  } finally {
    searching.value = false
  }
}

async function onProductChange(id) {
  clearFilters()
  if (!id) {
    selectedProduct.value = null
    logs.value = []
    return
  }
  selectedProduct.value = productOptions.value.find((p) => p.id === id) || selectedProduct.value
  await loadLogs(true)
}

async function loadLogs(shouldScroll = false) {
  if (!selectedId.value) return
  logsLoading.value = true
  errorText.value = ''
  try {
    const res = await adminPriceLogs(selectedId.value, limit.value)
    logs.value = res.data || []
  } catch (e) {
    errorText.value = humanError(e, '改价记录加载失败，请稍后重试')
    logs.value = []
  } finally {
    logsLoading.value = false
  }
  // 选择商品/刷新后滚动到改价历史表
  if (shouldScroll) await scrollToResult(logsRef)
}

/* ---------- 真实动作 ---------- */
function openProduct() {
  if (!selectedId.value) return
  window.open(router.resolve(`/product/${selectedId.value}`).href, '_blank')
}

async function copyProductId() {
  if (!selectedId.value) return
  const text = String(selectedId.value)
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制商品 ID：' + text)
  } catch (e) {
    ElMessage.warning('浏览器不允许自动复制，请手动选择：' + text)
  }
}

async function copyRowPrice(row) {
  const text = rowCopyText(row)
  try {
    if (!navigator.clipboard || typeof navigator.clipboard.writeText !== 'function') {
      throw new Error('clipboard unavailable')
    }
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制整行改价记录')
  } catch (e) {
    // 不静默失败：弹窗摊开文本，允许手动全选复制
    fallbackText.value = text
    fallbackVisible.value = true
    await nextTick()
    selectFallback()
    ElMessage.warning('剪贴板不可用，请手动复制弹窗中的文本')
  }
}

/** 拼成 3 行可读文本，空字段用「无 / 未记录」，不出现 undefined / null */
function rowCopyText(row) {
  const name = selectedProduct.value?.name || '商品'
  const productId = row.productId ?? selectedId.value ?? '—'
  const oldPrice = row.oldPrice == null ? '—' : `¥${money(row.oldPrice)}`
  const newPrice = row.newPrice == null ? '—' : `¥${money(row.newPrice)}`
  const delta = priceDelta(row) || '—'
  const operator = row.operatorName || '系统 / 未知'
  const source = row.source ? sourceLabel(row) : '未记录'
  const refText = row.refId ? `${refLabel(row)} #${row.refId}` : '无'
  const warning = row.warningCode ? `是（${warningLabel(row.warningCode)}）` : '否'
  return [
    `商品：${name}（#${productId}）`,
    `改价：${oldPrice} → ${newPrice}（变动 ${delta}）｜${formatTime(row.createdAt)}`,
    `操作人：${operator}｜来源：${source}｜来源单号：${refText}｜毛利告警：${warning}`
  ].join('\n')
}

const fallbackVisible = ref(false)
const fallbackText = ref('')
const fallbackInputRef = ref(null)

function selectFallback() {
  fallbackInputRef.value?.select?.()
}

/* ---------- 自动挑选有改价记录的商品，避免首屏空白 ---------- */
async function pickSampleProduct() {
  probing.value = true
  try {
    let best = null
    for (const opt of productOptions.value) {
      try {
        const res = await adminPriceLogs(opt.id, limit.value)
        const rows = res.data || []
        if (rows.length && (!best || rows.length > best.rows.length)) best = { opt, rows }
      } catch (e) {
        console.warn('[admin/PriceLogs] 自动探测改价历史失败', opt.id, e)
      }
    }
    if (best) {
      clearFilters()
      selectedId.value = best.opt.id
      selectedProduct.value = best.opt
      logs.value = best.rows
      await scrollToResult(logsRef)
    } else {
      ElMessage.info('最近 6 个商品都没有改价记录，可换关键词搜索其他商品')
    }
  } finally {
    probing.value = false
  }
}

onMounted(async () => {
  await searchProducts('')
  const queryId = Number(route.query.productId)
  if (queryId) {
    selectedId.value = queryId
    const hit = productOptions.value.find((p) => p.id === queryId)
    selectedProduct.value = hit || { id: queryId, name: `商品 #${queryId}` }
    await loadLogs()
    return
  }
  // 未指定商品时自动选中「改价记录最多」的前几个候选，避免首屏空白
  await pickSampleProduct()
})
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.product-desc {
  margin-bottom: 14px;
}
.result-alert {
  margin-bottom: 10px;
}
.overview-alert {
  margin-bottom: 14px;
}
.opt-name {
  margin-right: 10px;
}
.opt-sub {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
.cell-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.stat-card {
  cursor: pointer;
  transition: border-color 0.2s;
}
.stat-card :deep(.el-card__body) {
  padding: 14px 16px;
}
.stat-label {
  color: var(--text-4);
  font-size: var(--fs-sm);
  margin-bottom: 4px;
}
.stat-value {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--text-1);
  line-height: 1.2;
}
.stat-sub {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.4;
}
.stat-card.down .stat-value {
  color: var(--brand-price);
}
.stat-card.up .stat-value {
  color: var(--el-color-success);
}
.stat-card.warn {
  border-color: var(--el-color-danger-light-7);
}
.stat-card.warn .stat-value {
  color: var(--el-color-danger);
}
.meta-note {
  margin-bottom: 12px;
  padding: 8px 12px;
  background: var(--el-fill-color-lighter);
  border-radius: 4px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.result-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.result-count {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.5;
}
.price-change {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.price-old {
  color: var(--text-4);
  text-decoration: line-through;
}
.price-new {
  font-weight: 700;
  color: var(--text-1);
}
.price-new.down {
  color: var(--brand-price);
}
.price-new.up {
  color: var(--el-color-success);
}
.arrow {
  color: var(--text-4);
}
.delta {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.delta.down {
  color: var(--brand-price);
}
.delta.up {
  color: var(--el-color-success);
}
.warning-tag {
  cursor: pointer;
}
.empty-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
}
.empty-actions {
  display: flex;
  gap: 10px;
}
.empty-tip {
  max-width: 560px;
  text-align: center;
  line-height: 1.6;
}
.footnote {
  margin-top: 12px;
  font-size: var(--fs-xs);
  color: var(--text-4);
  line-height: 1.6;
}
.fallback-guide {
  margin-bottom: 10px;
  font-size: var(--fs-sm);
  color: var(--text-3);
  line-height: 1.6;
}
.fallback-input :deep(.el-textarea__inner) {
  font-family: var(--font-mono, monospace);
  font-size: var(--fs-xs);
  line-height: 1.7;
}
@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
