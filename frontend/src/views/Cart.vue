<template>
  <div class="cart-page page-container">
    <div class="page-head"><span class="page-title">我的购物车</span><span class="page-sub">共 {{ validList.length }} 件可结算</span></div>

    <el-card class="custom-card" v-if="!userStore.isLoggedIn">
      <el-empty description="登录后即可同步购物车">
        <el-button type="primary" @click="$router.push('/login')">去登录</el-button>
      </el-empty>
    </el-card>

    <template v-else>
      <el-card class="custom-card" v-loading="loading">
        <el-table :data="validList" style="width: 100%" @selection-change="onSelectionChange">
          <el-table-column type="selection" width="44" :selectable="() => true" />
          <el-table-column label="商品" min-width="320">
            <template #default="{ row }">
              <div class="goods-cell" @click="$router.push(`/product/${row.productId}`)">
                <div class="goods-img" :class="imgClass(row)">
                  <LazyImg :src="row.mainImage" class="prod-img" alt="" />
                </div>
                <div class="goods-info">
                  <div class="goods-name">{{ row.name }}</div>
                  <div class="goods-sub">{{ row.subtitle }}</div>
                  <div class="goods-tags">
                    <el-tag :type="freshnessType(row.freshnessLevel)" size="small" round>{{
                      freshnessText(row.freshnessLevel)
                    }}</el-tag>
                    <el-tag
                      v-if="row.coldChainRequired === 1"
                      type="primary"
                      size="small"
                      effect="plain"
                      round
                      >冷链</el-tag
                    >
                  </div>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="单价" width="130">
            <template #default="{ row }">
              <div class="price-cell">
                <span class="price">¥{{ format(row.price) }}</span>
                <del v-if="row.originalPrice" class="original">¥{{ format(row.originalPrice) }}</del>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="数量" width="160">
            <template #default="{ row }">
              <el-input-number
                size="small"
                :min="1"
                :max="row.stock"
                :model-value="row.quantity"
                @change="(val) => onQtyChange(row, val)"
              />
            </template>
          </el-table-column>
          <el-table-column label="小计" width="110">
            <template #default="{ row }">
              <span class="price subtotal">¥{{ format(row.subtotal) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button type="danger" size="small" text @click="onRemove(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

        <!-- 失效商品：已下架 / 售罄 / 库存不足，提示并支持清理（不再静默丢弃） -->
        <div v-if="invalidList.length" class="invalid-block">
          <div class="invalid-head">
            <el-tag type="info" size="small" effect="plain">失效商品 {{ invalidList.length }} 件</el-tag>
            <el-button type="danger" size="small" text @click="onClearInvalid">一键清理</el-button>
          </div>
          <div v-for="row in invalidList" :key="row.id" class="invalid-item">
            <div class="goods-img"><LazyImg :src="row.mainImage" class="prod-img" alt="" /></div>
            <div class="goods-info">
              <div class="goods-name">{{ row.name }}</div>
              <div class="invalid-reason">{{ row.invalidReason }}</div>
            </div>
            <el-button type="danger" size="small" text @click="onRemove(row)">删除</el-button>
          </div>
        </div>

        <el-empty v-if="!loading && !list.length" description="购物车还是空的，去挑点新鲜好货吧">
          <el-button type="primary" @click="$router.push('/products')">去逛逛</el-button>
        </el-empty>

        <!-- 满额免运费凑单提示（驱动客单价） -->
        <div
          v-if="validList.length && freeFreightEnabled"
          class="free-freight"
          :class="{ reached: freeFreightReached }"
        >
          <div class="ff-head">
            <el-icon class="ff-icon"><Van /></el-icon>
            <span v-if="freeFreightReached"
              >已满 <b>¥{{ format(freeFreightThreshold) }}</b>，本单免运费</span
            >
            <span v-else
              >再买 <b>¥{{ format(freeFreightGap) }}</b> 即可免运费</span
            >
            <span class="ff-threshold">门槛 ¥{{ format(freeFreightThreshold) }}</span>
          </div>
          <div class="ff-bar"><span :style="{ width: ffPercent + '%' }" /></div>
        </div>

        <!-- 会员日提醒：当天 / 前一天提示积分双倍 -->
        <div
          class="memberday-tip"
          :class="{ today: memberDay && memberDay.isMemberDay }"
          v-if="memberDay && (memberDay.isMemberDay || memberDay.daysToMemberDay === 1)"
          @click="router.push('/profile')"
        >
          <span class="mdt-badge">{{ memberDay.isMemberDay ? '今天会员日' : '明天会员日' }}</span>
          <span class="mdt-text">
            {{ memberDay.isMemberDay ? '本单结算积分双倍，成长值照常累计' : '明天结算积分双倍，先挑好放进购物车' }}
          </span>
          <span class="mdt-action">查看权益 →</span>
        </div>

        <!-- 结算栏 -->
        <div class="cart-bar" v-if="validList.length">
          <div class="bar-left">
            <el-checkbox v-model="allChecked" @change="onToggleAll">全选</el-checkbox>
            <el-tooltip :disabled="!!selected.length" content="请先勾选要删除的商品" placement="top">
              <el-button type="danger" size="small" text :disabled="!selected.length" @click="onRemoveSelected"
                >删除选中</el-button
              >
            </el-tooltip>
            <span class="selected-tip">已选 {{ selected.length }} 件</span>
          </div>
          <div class="bar-right">
            <span class="total-label">合计：</span>
            <span class="total-price">¥{{ format(total) }}</span>
            <el-tooltip :disabled="!!selected.length" content="请先勾选要结算的商品" placement="top">
              <el-button size="large" round class="checkout-btn" :disabled="!selected.length" @click="onCheckout"
                >去结算</el-button
              >
            </el-tooltip>
          </div>
        </div>
      </el-card>

      <!-- 搭配购：按全站订单共现推荐「常一起买」（P1-5） -->
      <el-card v-if="crossSell.length" class="custom-card cross-sell">
        <div class="cs-head">
          <span class="cs-title">常一起买</span>
          <span class="cs-sub">{{ crossSummary }}</span>
        </div>
        <div class="cs-row">
          <div v-for="p in crossSell" :key="p.id" class="cs-item">
            <div class="cs-img" @click="onCrossClick(p)">
              <LazyImg :src="p.mainImage" class="prod-img" :alt="p.name" />
            </div>
            <div class="cs-name" @click="onCrossClick(p)">{{ p.name }}</div>
            <div class="cs-reason">{{ p.reason }}</div>
            <div class="cs-foot">
              <span class="cs-price">¥{{ format(p.price) }}</span>
              <el-button size="small" type="primary" round @click="onCrossAdd(p)">加购</el-button>
            </div>
          </div>
        </div>
      </el-card>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import LazyImg from '@/components/LazyImg.vue'
import { cartList, cartUpdate, cartRemove, cartAdd } from '@/api/cart'
import { configFreight } from '@/api/order'
import { cartCrossSell } from '@/api/growth'
import { memberInfo } from '@/api/member'
import { trackExpose, trackClick, TRACK_SOURCE } from '@/utils/track'

const router = useRouter()
const userStore = useUserStore()

const list = ref([])
const loading = ref(false)
const memberDay = ref(null)
const selected = ref([])
const allChecked = ref(false)

// 失效商品单独归类（已下架 / 售罄 / 库存不足），不进入结算
const validList = computed(() => list.value.filter((i) => !i.invalid))
const invalidList = computed(() => list.value.filter((i) => i.invalid))

const total = computed(() => selected.value.reduce((sum, item) => sum + Number(item.subtotal || 0), 0))

/* ===== 搭配购（P1-5）：服务端按订单共现计算，空车时退化为热销推荐 ===== */
const crossSell = ref([])
const crossSummary = ref('')

async function loadCrossSell() {
  if (!userStore.isLoggedIn) {
    crossSell.value = []
    return
  }
  try {
    const res = await cartCrossSell(4)
    const d = res.data || {}
    crossSell.value = d.items || []
    crossSummary.value = d.summary || ''
    trackExpose(crossSell.value, TRACK_SOURCE.CART_CROSS)
  } catch (e) {
    crossSell.value = []
  }
}

function onCrossClick(p) {
  trackClick(p, TRACK_SOURCE.CART_CROSS)
  router.push(`/product/${p.id}`)
}

async function onCrossAdd(p) {
  trackClick(p, TRACK_SOURCE.CART_CROSS)
  try {
    await cartAdd({ productId: p.id, quantity: 1 })
    ElMessage.success(`已加购：${p.name}`)
    await load()
  } catch (e) {
    /* 请求层已提示 */
  }
}

// 满额免运费门槛（凑单提示）：基于全局配置，与结算页一致
const freeFreightEnabled = ref(false)
const freeFreightThreshold = ref(0)
const freeFreightReached = computed(
  () => freeFreightEnabled.value && total.value >= freeFreightThreshold.value
)
const freeFreightGap = computed(() =>
  freeFreightEnabled.value && !freeFreightReached.value
    ? Math.max(0, freeFreightThreshold.value - total.value)
    : 0
)
// 免运费进度：已选金额占门槛的百分比（满额即 100%）
const ffPercent = computed(() => {
  const threshold = Number(freeFreightThreshold.value || 0)
  if (!threshold) return 0
  if (freeFreightReached.value) return 100
  return Math.max(4, Math.min(100, Math.round((total.value / threshold) * 100)))
})

async function loadMemberDay() {
  if (!userStore.isLoggedIn) {
    memberDay.value = null
    return
  }
  try {
    const res = await memberInfo()
    memberDay.value = res.data || null
  } catch (e) {
    memberDay.value = null
  }
}

async function load() {
  if (!userStore.isLoggedIn) return
  loading.value = true
  try {
    const res = await cartList()
    list.value = res.data || []
    selected.value = list.value.filter((i) => !i.invalid && i.checked === 1)
    syncAllChecked()
    // 拉取满额免运费门槛（凑单提示）
    try {
      const fr = await configFreight()
      freeFreightEnabled.value = fr.data?.enabled || false
      freeFreightThreshold.value = Number(fr.data?.freeFreightThreshold || 0)
    } catch (e) {
      freeFreightEnabled.value = false
    }
    await loadCrossSell()
    await loadMemberDay()
  } finally {
    loading.value = false
  }
}

function syncAllChecked() {
  allChecked.value = validList.value.length > 0 && validList.value.every((i) => i.checked === 1)
}

function onSelectionChange(rows) {
  selected.value = rows
  syncAllChecked()
}

async function onToggleAll(val) {
  // 逐条同步勾选状态到后端
  await Promise.all(validList.value.map((item) => cartUpdate(item.id, { checked: val ? 1 : 0 })))
  await load()
}

async function onQtyChange(row, val) {
  try {
    await cartUpdate(row.id, { quantity: val })
    await load()
  } catch (e) {
    await load() // 库存不足等错误由拦截器提示，刷新回原值
  }
}

async function onRemove(row) {
  await ElMessageBox.confirm(`确认删除购物车中的「${row.name}」？`, '提示', { type: 'warning' })
  await cartRemove(row.id)
  ElMessage.success('已删除')
  await load()
}

async function onClearInvalid() {
  await Promise.all(invalidList.value.map((item) => cartRemove(item.id)))
  ElMessage.success('已清理失效商品')
  await load()
}

async function onRemoveSelected() {
  await ElMessageBox.confirm(`确定删除选中的 ${selected.value.length} 件商品？`, '提示', { type: 'warning' })
  await Promise.all(selected.value.map((item) => cartRemove(item.id)))
  ElMessage.success('已删除')
  await load()
}

function onCheckout() {
  const ids = selected.value.map((i) => i.id)
  if (!ids.length) {
    ElMessage.warning('请先选择要结算的商品')
    return
  }
  router.push({ path: '/order/confirm', query: { cartItemIds: ids.join(',') } })
}

function imgClass(row) {
  return {
    'img-fresh': row.freshnessLevel === 'FRESH',
    'img-cold': row.freshnessLevel === 'COLD',
    'img-frozen': row.freshnessLevel === 'FROZEN'
  }
}
function freshnessText(level) {
  return { FRESH: '生鲜', COLD: '冰鲜', FROZEN: '冷冻' }[level] || '生鲜'
}
function freshnessType(level) {
  return { FRESH: 'success', COLD: 'primary', FROZEN: 'info' }[level] || 'success'
}
function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

onMounted(load)
</script>

<style scoped>
.page-title {
  font-size: var(--fs-xl);
  margin-bottom: 16px;
  color: var(--text-1);
}

/* ===== 搭配购（P1-5） ===== */
.cross-sell {
  margin-top: 16px;
}

.cs-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 12px;
}

.cs-title {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text-1);
}

.cs-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.cs-row {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 14px;
}

.cs-item {
  border: 1px solid var(--border-2);
  border-radius: var(--radius-md);
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.cs-img {
  aspect-ratio: 1 / 1;
  border-radius: var(--radius-sm);
  background: var(--green-tint-soft);
  overflow: hidden;
  cursor: pointer;
}

.cs-name {
  font-size: var(--fs-sm);
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.cs-reason {
  font-size: var(--fs-xs);
  color: var(--brand-green);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cs-foot {
  margin-top: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.cs-price {
  font-size: var(--fs-md);
  font-weight: 600;
  color: var(--danger);
}

.goods-cell {
  display: flex;
  align-items: center;
  gap: 12px;
  cursor: pointer;
}

.goods-img {
  width: 72px;
  height: 72px;
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  padding: 5px;
  box-shadow: inset 0 0 0 1px var(--border-2);
  transition: transform var(--transition-base);
}
.goods-cell:hover .goods-img {
  transform: scale(1.04);
}

.goods-img .emoji {
  font-size: 32px;
}
.goods-img .prod-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  border-radius: inherit;
  display: block;
}

.img-fresh {
  background: linear-gradient(135deg, var(--tint-fresh-from), var(--tint-fresh-to));
}
.img-cold {
  background: linear-gradient(135deg, var(--teal-tint-bg), var(--teal-tint));
}
.img-frozen {
  background: linear-gradient(135deg, var(--tint-frozen-from), var(--tint-frozen-to));
}

.goods-name {
  font-size: var(--fs-base);
  font-weight: 500;
  color: var(--text-1);
}

.goods-sub {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 2px 0;
}

.price {
  color: var(--brand-price);
  font-weight: 600;
}

/* 现价与划线价上下排，避免窄列里被挤断行 */
.price-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.original {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.subtotal {
  font-size: 15px;
}

/* 会员日提醒条（6b） */
.memberday-tip {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin: 10px 0 2px;
  padding: 9px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--brand-green-border, rgba(22, 163, 74, 0.18));
  background: linear-gradient(120deg, var(--brand-green-tint) 0%, var(--bg-card) 78%);
  cursor: pointer;
}
.memberday-tip.today {
  border-color: rgba(245, 158, 11, 0.35);
  background: linear-gradient(120deg, rgba(245, 158, 11, 0.12) 0%, var(--bg-card) 78%);
}
.mdt-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  color: #fff;
  background: var(--brand-green);
}
.memberday-tip.today .mdt-badge {
  color: #1f2937;
  background: #f59e0b;
}
.mdt-text {
  flex: 1;
  min-width: 180px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.mdt-action {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--brand-green);
}

.cart-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px solid var(--border-1);
}

.bar-left {
  display: flex;
  align-items: center;
  gap: 16px;
}

.selected-tip {
  font-size: var(--fs-sm);
  color: var(--text-4);
}

.bar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.total-label {
  font-size: var(--fs-base);
  color: var(--text-2);
}

.total-price {
  color: var(--brand-price);
  font-size: var(--fs-2xl);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* 结算按钮：暖橙渐变（电商购买强引导） */
.checkout-btn {
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  border: none;
  color: var(--text-invert);
  font-weight: 700;
  padding: 0 28px;
  box-shadow: var(--shadow-accent);
  transition: all var(--transition-fast);
}
.checkout-btn:hover {
  background: linear-gradient(120deg, var(--amber-mid), var(--orange-mid));
  transform: translateY(-1px);
  box-shadow: var(--shadow-accent-hover);
}
.checkout-btn.is-disabled {
  background: var(--border-1);
  color: var(--border-3);
  box-shadow: none;
  transform: none;
}

/* 失效商品分区 */
.invalid-block {
  margin-top: 16px;
  padding: 12px 16px;
  border: 1px dashed var(--border-1);
  border-radius: 10px;
  background: var(--bg-2, transparent);
}
.invalid-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.invalid-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
  border-top: 1px solid var(--border-1);
}
.invalid-item .goods-info {
  flex: 1;
  min-width: 0;
}
.invalid-reason {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}

/* 满额免运费凑单进度 */
.free-freight {
  margin-top: 16px;
  padding: 12px 16px 14px;
  border-radius: var(--radius-sm);
  background: linear-gradient(160deg, var(--amber-tint-soft), var(--accent-tint-warm));
  border: 1px solid var(--accent-border-warm);
}
.ff-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-sm);
  color: var(--brand-accent-text);
}
.ff-icon {
  font-size: 16px;
}
.ff-head b {
  color: var(--brand-price);
  font-size: var(--fs-md);
  font-variant-numeric: tabular-nums;
}
.ff-threshold {
  margin-left: auto;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.ff-bar {
  margin-top: 9px;
  height: 6px;
  border-radius: var(--radius-full);
  background: rgba(180, 83, 9, 0.14);
  overflow: hidden;
}
.ff-bar span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--amber-mid), var(--orange-mid));
  transition: width 0.45s var(--ease-spring);
}
.free-freight.reached {
  background: linear-gradient(160deg, var(--brand-green-tint), var(--brand-green-mint));
  border-color: var(--mint-border);
}
.free-freight.reached .ff-head {
  color: var(--brand-green-deep);
  font-weight: 600;
}
.free-freight.reached .ff-bar {
  background: rgba(13, 128, 54, 0.14);
}
.free-freight.reached .ff-bar span {
  background: linear-gradient(90deg, var(--green-mid), var(--brand-green-deep));
}

/* 移动端：结算栏上下两行，避免文字挤压与按钮被裁 */
@media (max-width: 640px) {
  /* 会员日提醒条（6b） */
.memberday-tip {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin: 10px 0 2px;
  padding: 9px 14px;
  border-radius: var(--radius-md);
  border: 1px solid var(--brand-green-border, rgba(22, 163, 74, 0.18));
  background: linear-gradient(120deg, var(--brand-green-tint) 0%, var(--bg-card) 78%);
  cursor: pointer;
}
.memberday-tip.today {
  border-color: rgba(245, 158, 11, 0.35);
  background: linear-gradient(120deg, rgba(245, 158, 11, 0.12) 0%, var(--bg-card) 78%);
}
.mdt-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  color: #fff;
  background: var(--brand-green);
}
.memberday-tip.today .mdt-badge {
  color: #1f2937;
  background: #f59e0b;
}
.mdt-text {
  flex: 1;
  min-width: 180px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.mdt-action {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--brand-green);
}

.cart-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 12px;
  }
  .bar-left {
    justify-content: space-between;
    gap: 10px;
  }
  .bar-right {
    justify-content: space-between;
    gap: 10px;
  }
  .total-price {
    font-size: var(--fs-xl);
  }
  .checkout-btn {
    flex: 1;
    padding: 0 20px;
  }
  /* 购物车行内删除按钮是高频操作：size=small 实测仅 24px 高，补足到 32px 热区 */
  .el-button--small {
    min-height: 32px;
    padding: 8px 12px;
  }
}
</style>
