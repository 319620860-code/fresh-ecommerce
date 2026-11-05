<template>
  <div class="confirm-page page-container" v-loading="loading">
    <div class="page-head"><span class="page-title">确认订单</span></div>

    <!-- 收货地址 -->
    <el-card class="section custom-card">
      <template #header>
        <div class="section-header">
          <span>收货地址</span>
          <el-button type="primary" size="small" text @click="addressDialogVisible = true"
            >新增收货地址</el-button
          >
        </div>
      </template>
      <div v-if="addresses.length" class="address-list">
        <div
          v-for="addr in addresses"
          :key="addr.id"
          class="address-item"
          :class="{ active: selectedAddressId === addr.id }"
          @click="selectedAddressId = addr.id"
        >
          <div class="address-main">
            <span class="receiver">{{ addr.receiver }}</span>
            <span class="phone">{{ maskPhone(addr.phone) }}</span>
            <el-tag v-if="addr.isDefault === 1" type="danger" size="small" round>默认</el-tag>
            <el-tag v-if="addr.inColdZone === 1" type="primary" size="small" effect="plain" round
              >冷链覆盖</el-tag
            >
            <el-tag v-else type="info" size="small" effect="plain" round>非冷链区</el-tag>
          </div>
          <div class="address-detail">{{ fullAddress(addr) }}</div>
        </div>
      </div>
      <el-empty v-else description="还没有收货地址，请先新增" :image-size="60" />
    </el-card>

    <!-- 配送时间 -->
    <el-card class="section custom-card">
      <template #header><span>配送时间</span></template>
      <div class="delivery-time">
        <div class="dt-row">
          <span class="dt-label">送达日期</span>
          <el-radio-group v-model="deliveryDateType" size="small" @change="onDeliveryDateTypeChange">
            <el-radio-button label="asap">尽快送达</el-radio-button>
            <el-radio-button label="today">今天</el-radio-button>
            <el-radio-button label="tomorrow">明天</el-radio-button>
          </el-radio-group>
        </div>
        <div class="dt-row" v-if="deliveryDateType !== 'asap'">
          <span class="dt-label">配送时段</span>
          <el-select v-model="deliverySlot" placeholder="请选择配送时段" size="small" style="width: 220px">
            <el-option v-for="s in slotOptions" :key="s" :label="s" :value="s" />
          </el-select>
        </div>
        <div class="dt-tip" v-if="deliveryDateType !== 'asap'">
          您期望 <b>{{ deliveryDateText }} {{ deliverySlot || '任意时段' }}</b> 送达
        </div>
        <div class="dt-eta" v-else>
          <el-icon><Van /></el-icon>
          <span>冷链直送 · 预计 30 分钟内送达</span>
        </div>
      </div>
    </el-card>

    <!-- 商品清单 -->
    <el-card class="section custom-card">
      <template #header><span>商品清单</span></template>
      <div class="goods-head">
        <span class="gh-name">商品</span>
        <span class="goods-price">单价</span>
        <span class="goods-qty">数量</span>
        <span class="goods-subtotal">小计</span>
      </div>
      <div class="goods-list">
        <template v-for="group in groupedItems" :key="group.key">
          <div v-if="merchantCount > 1" class="shop-group-head">
            <div class="shop-group-line">
              <span class="shop-group-name">店铺：{{ group.merchantName || (group.merchantId != null ? '店铺 #' + group.merchantId : '店铺') }}</span>
              <span class="shop-group-subtotal">商品小计 ¥{{ format(group.subtotal) }}</span>
            </div>
            <!-- 该店的分摊结果：运费、券/积分按商品金额比例分摊，尾差归金额最大的店铺 -->
            <div v-if="groupShares[group.key]" class="shop-group-share">
              <span>运费 {{ groupShares[group.key].freight > 0 ? '¥' + format(groupShares[group.key].freight) : '免运费' }}</span>
              <span v-if="groupShares[group.key].couponShare > 0"
                >券分摊 -¥{{ format(groupShares[group.key].couponShare) }}</span
              >
              <span v-if="groupShares[group.key].pointsUsed > 0"
                >积分 {{ groupShares[group.key].pointsUsed }} 分 -¥{{ format(groupShares[group.key].pointsShare) }}</span
              >
              <span class="shop-group-pay">本店实付 ¥{{ format(groupShares[group.key].pay) }}</span>
              <el-tag v-if="groupShares[group.key].belowMin" type="danger" size="small" effect="plain"
                >未达起送价 ¥{{ format(minOrderAmount) }}</el-tag
              >
            </div>
          </div>
          <div v-for="item in group.items" :key="item.key" class="goods-row">
            <div class="goods-img" :class="imgClass(item)">
              <LazyImg :src="item.mainImage" class="prod-img" alt="" />
            </div>
            <div class="goods-info">
              <div class="goods-name">{{ item.name }}<span class="goods-qty-inline">×{{ item.quantity }}</span></div>
              <div class="goods-tags">
                <el-tag :type="freshnessType(item.freshnessLevel)" size="small" round>{{
                  freshnessText(item.freshnessLevel)
                }}</el-tag>
                <el-tag v-if="item.coldChainRequired === 1" type="primary" size="small" effect="plain" round
                  >冷链配送</el-tag
                >
                <el-tag v-if="item.discountPrice" type="danger" size="small" effect="dark" round
                  >临期折扣</el-tag
                >
              </div>
              <div v-if="coldIssueOf(item)" class="cold-issue-label">
                温控异常 · 当前 {{ coldIssueOf(item).temp }}℃ · 冷藏要求
                {{ coldIssueOf(item).min }}~{{ coldIssueOf(item).max }}℃ · 门店复检中
              </div>
            </div>
            <div class="goods-price">¥{{ format(item.price) }}</div>
            <div class="goods-qty">x{{ item.quantity }}</div>
            <div class="goods-subtotal">¥{{ format(item.subtotal) }}</div>
          </div>
        </template>
      </div>
      <div v-if="coldIssues.length" class="cold-banner">
        <el-icon><WarningFilled /></el-icon>
        有 {{ coldIssues.length }} 件商品温控采样异常，提交前需先处理
      </div>
    </el-card>

    <!-- 金额与提交 -->
    <el-card class="section custom-card">
      <div class="amount-panel">
        <div class="amount-row">
          <span>商品总额</span>
          <span>¥{{ format(totalAmount) }}</span>
        </div>

        <!-- 会员价提示 -->
        <div v-if="memberData && memberRateLabel" class="member-hint">
          <span class="member-badge">{{ memberData.levelName }}</span>
          <span>会员 {{ memberRateLabel }}，已省 <b>¥{{ format(memberDiscount) }}</b></span>
        </div>

        <!-- 优惠券选择 -->
        <div class="promo-row">
          <span class="promo-label">优惠券</span>
          <el-select
            ref="couponSelectRef"
            v-model="selectedCouponIds"
            class="coupon-select"
            :class="{ 'is-reminding': couponReminderVisible }"
            placeholder="不使用优惠券（可叠加满减 + 折扣）"
            size="small"
            multiple
            collapse-tags
            collapse-tags-tooltip
            clearable
            style="width: 320px"
            :loading="promoLoading"
            @change="recalculate"
          >
            <el-option
              v-for="c in availableCoupons"
              :key="c.id"
              :label="couponLabel(c)"
              :value="c.id"
            />
          </el-select>
          <span v-if="!availableCoupons.length" class="promo-empty">暂无可用券</span>
        </div>
        <div v-if="couponReminderVisible" class="coupon-reminder">
          <span>有 {{ availableCoupons.length }} 张可用优惠券未使用</span>
          <el-button link type="primary" size="small" @click="openCouponMenu">去选择</el-button>
        </div>

        <!-- 积分抵扣 -->
        <div class="promo-row" v-if="memberPoints > 0">
          <span class="promo-label">积分抵扣</span>
          <el-switch v-model="usePoints" size="small" @change="recalculate" />
          <span class="promo-tip">可用 {{ memberPoints }} 积分（100 积分 = 1 元，最高抵 50%）</span>
        </div>

        <!-- 优惠明细 -->
        <div class="amount-row discount" v-if="memberDiscount > 0">
          <span>会员折扣</span>
          <span class="discount-val">-¥{{ format(memberDiscount) }}</span>
        </div>
        <div class="amount-row discount" v-if="couponDiscount > 0">
          <span>优惠券</span>
          <span class="discount-val">-¥{{ format(couponDiscount) }}</span>
        </div>
        <div class="amount-row discount" v-if="pointsDiscount > 0">
          <span>积分抵扣（{{ pointsUsed }} 积分）</span>
          <span class="discount-val">-¥{{ format(pointsDiscount) }}</span>
        </div>

        <div class="amount-row">
          <span>运费</span>
          <span v-if="displayFreight === 0">免运费</span>
          <span v-else>¥{{ format(displayFreight) }}</span>
        </div>
        <div v-if="merchantCount > 1" class="multi-store-freight-hint">
          运费按店铺分别计算（共 {{ merchantCount }} 家店铺，合计 ¥{{ format(displayFreight) }}）；
          券/积分按各店商品金额比例分摊，尾差归商品金额最大的店铺。分摊结果为结算预估，支付金额以支付页为准。
        </div>
        <div v-if="belowMinOrder && merchantCount === 1" class="min-order-hint">
          该区域起送价 ¥{{ format(minOrderAmount) }}，还差 ¥{{ format(minOrderAmount - totalAmount) }}
        </div>
        <!-- 满额免运费凑单提示（驱动客单价与结算转化）；多店铺逐店判定，见上方每店分摊行 -->
        <div v-if="freeFreightEnabled && merchantCount <= 1" class="free-freight-hint" :class="{ reached: freeFreightReached }">
          <template v-if="freeFreightReached"><el-icon><Present /></el-icon> 已享满 ¥{{ format(freeFreightThreshold) }} 免运费</template>
          <template v-else>再买 <b>¥{{ format(freeFreightThreshold - totalAmount) }}</b> 即可免运费（满 ¥{{ format(freeFreightThreshold) }}）</template>
        </div>
        <!-- 配送时效预判（半小时达：门店覆盖区 + 营业时段内） -->
        <div v-if="halfHourPreview" class="arrival-hint half-hour">
          <el-icon><Zap /></el-icon> 预计 30 分钟内送达（{{ arrivalPreviewTime }} 前）
        </div>
        <div v-else-if="matchedZone" class="arrival-hint">
          标准配送{{ outOfHours ? '（当前为非营业时段，商家将于恢复营业后尽快发货）' : '，下单后尽快发出' }}
        </div>
        <div class="amount-row total">
          <span>实付款</span>
          <span class="total-price">¥{{ format(payAmount) }}</span>
        </div>
      </div>
      <div class="remark-row">
        <el-input v-model="remark" placeholder="订单备注（选填，如：希望周末送达）" maxlength="100" />
      </div>
      <div class="submit-row">
        <el-button size="large" round @click="$router.back()">返回</el-button>
        <el-button
          size="large"
          round
          class="submit-btn"
          :loading="submitting"
          :disabled="!canSubmit"
          @click="onSubmit"
          >{{ submitText }}</el-button
        >
      </div>
    </el-card>

    <!-- 新增地址弹窗 -->
    <el-dialog v-model="addressDialogVisible" title="新增收货地址" width="460px">
      <el-form ref="formRef" :model="addressForm" :rules="addressRules" label-width="90px">
        <el-form-item label="收货人" prop="receiver">
          <el-input v-model="addressForm.receiver" maxlength="20" />
        </el-form-item>
        <el-form-item label="电话" prop="phone">
          <el-input v-model="addressForm.phone" maxlength="11" />
        </el-form-item>
        <el-form-item label="所在地区" prop="province" required>
          <div class="region-row">
            <el-select
              v-model="addressForm.province"
              placeholder="省"
              filterable
              allow-create
              default-first-option
              style="flex: 1.2"
            >
              <el-option v-for="p in PROVINCES" :key="p" :label="p" :value="p" />
            </el-select>
            <el-input v-model="addressForm.city" placeholder="市" style="flex: 1" />
            <el-input v-model="addressForm.district" placeholder="区/县" style="flex: 1" />
          </div>
        </el-form-item>
        <el-form-item label="详细地址" prop="detail">
          <el-input v-model="addressForm.detail" type="textarea" :rows="2" maxlength="100" />
        </el-form-item>
        <el-form-item label="冷链配送">
          <span class="cold-hint" :class="coldInfo.covered ? 'is-ok' : 'is-no'">
            {{ coldText }}
          </span>
        </el-form-item>
        <el-form-item label="默认地址">
          <el-checkbox v-model="addressForm.isDefault" :true-label="1" :false-label="0"
            >设为默认收货地址</el-checkbox
          >
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="addressDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingAddress" @click="onSaveAddress">保存</el-button>
      </template>
    </el-dialog>

    <!-- 冷链温控异常弹窗（提交前拦截，给可执行的处理方式） -->
    <el-dialog
      v-model="coldDialogVisible"
      title="冷链温控异常，暂无法结算"
      width="520px"
      :close-on-click-modal="false"
    >
      <div class="cold-dialog-tip">
        以下商品最近温控采样超出合规区间，门店正在复检。为避免收到品质异常的商品，请选择处理方式：
      </div>
      <div v-for="issue in coldIssues" :key="issue.key" class="cold-issue-card">
        <div class="ci-name">{{ issue.name }}</div>
        <div class="ci-row"><span>实测温度</span><b>{{ issue.breachTemp }}℃</b></div>
        <div class="ci-row"><span>合规区间</span><b>{{ issue.min }}~{{ issue.max }}℃</b></div>
        <div class="ci-row"><span>采样时间</span><span>{{ formatTime(issue.breachAt) }}</span></div>
      </div>
      <template #footer>
        <el-button @click="coldDialogVisible = false">暂不结算</el-button>
        <template v-if="coldIssues.length === 1 && items.length === 1">
          <el-button @click="onArrivalReminder(coldIssues[0])">到货提醒</el-button>
          <el-button type="primary" @click="onSwitchSimilar(coldIssues[0])">换购同类商品</el-button>
        </template>
        <el-button v-else-if="items.length > 1" type="danger" plain @click="onRemoveColdItems">
          移除该商品继续结算
        </el-button>
      </template>
    </el-dialog>

    <!-- 支付弹窗 -->
    <PaymentDialog v-model="payDialogVisible" :order="createdOrder" @paid="onPaid" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { PROVINCES } from '@/utils/regions'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { addressList, addressAdd, deliveryZoneList, coldChainCheck } from '@/api/address'
import { cartList } from '@/api/cart'
import { productDetail, productColdChain, productArrivalReminder } from '@/api/product'
import { orderCreate, configFreight } from '@/api/order'
import { memberInfo } from '@/api/member'
import { promotionCalculate } from '@/api/promotion'
import PaymentDialog from '@/components/PaymentDialog.vue'
import LazyImg from '@/components/LazyImg.vue'
import { maskPhone } from '@/utils/phone'
import { formatTime } from '@/utils/formatTime'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const loading = ref(false)
const submitting = ref(false)

// 两种来源：cartItemIds（购物车结算） / productId+quantity（直接购买）
const cartItemIds = computed(() =>
  route.query.cartItemIds ? String(route.query.cartItemIds).split(',') : []
)
const directProductId = computed(() => (route.query.productId ? Number(route.query.productId) : null))
// 数量只信任 1~999 的整数：URL 可被手工改成 0/-5/1e9/abc，未经限幅会造出 0 价单或 NaN 单
const directQuantity = computed(() => {
  const n = Math.floor(Number(route.query.quantity))
  return Number.isFinite(n) ? Math.min(Math.max(n, 1), 999) : 1
})

const addresses = ref([])
const selectedAddressId = ref(null)
const items = ref([])

const remark = ref('')
const totalAmount = computed(() => items.value.reduce((s, i) => s + Number(i.subtotal || 0), 0))

// 跨店合单：按店铺分组展示（单店铺时不显示分组标题，保持原视觉）
const groupedItems = computed(() => {
  const groups = new Map()
  for (const item of items.value) {
    const key = item.merchantId != null ? String(item.merchantId) : 'unknown'
    if (!groups.has(key)) {
      groups.set(key, {
        key,
        merchantId: item.merchantId,
        merchantName: item.merchantName || '',
        items: [],
        subtotal: 0
      })
    }
    const group = groups.get(key)
    group.items.push(item)
    group.subtotal += Number(item.subtotal || 0)
    if (!group.merchantName && item.merchantName) group.merchantName = item.merchantName
  }
  return [...groups.values()]
})
const merchantCount = computed(() => groupedItems.value.length)
const submitText = computed(() =>
  merchantCount.value > 1
    ? `合并支付 ¥${format(payAmount.value)}（${merchantCount.value} 家店铺）`
    : '提交订单'
)

// 配送时间选择
const deliveryDateType = ref('asap') // asap-尽快送达 today-今天 tomorrow-明天
const deliverySlot = ref('')
const slotOptions = [
  '08:00-10:00', '10:00-12:00', '12:00-14:00', '14:00-16:00',
  '16:00-18:00', '18:00-20:00', '20:00-22:00'
]
function onDeliveryDateTypeChange(val) {
  if (val === 'asap') deliverySlot.value = ''
}
const deliveryDate = computed(() => {
  if (deliveryDateType.value === 'asap') return null
  const d = new Date()
  if (deliveryDateType.value === 'tomorrow') d.setDate(d.getDate() + 1)
  const pad = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
})
const deliveryDateText = computed(() =>
  deliveryDateType.value === 'today' ? '今天' : deliveryDateType.value === 'tomorrow' ? '明天' : '')

// 满额免运费（凑单）配置
const freeFreightEnabled = ref(false)
const freeFreightThreshold = ref(0)
const freeFreightReached = computed(
  () => freeFreightEnabled.value && totalAmount.value >= freeFreightThreshold.value
)

// 配送区域运费（按收货地址城市匹配）
const deliveryZones = ref([])
const selectedAddress = computed(() => addresses.value.find((a) => a.id === selectedAddressId.value) || null)
const matchedZone = computed(() => {
  if (!selectedAddress.value || !selectedAddress.value.city) return null
  const city = selectedAddress.value.city
  return (
    deliveryZones.value.find((z) => z.city && (city.includes(z.city) || z.city.includes(city))) || null
  )
})
const freightAmount = computed(() =>
  matchedZone.value && matchedZone.value.deliveryFee != null ? Number(matchedZone.value.deliveryFee) : 0
)
const minOrderAmount = computed(() =>
  matchedZone.value && matchedZone.value.minOrderAmount != null ? Number(matchedZone.value.minOrderAmount) : 0
)
const belowMinOrder = computed(() => minOrderAmount.value > 0 && totalAmount.value < minOrderAmount.value)

// ===== 促销与会员（会员价 / 优惠券 / 积分抵扣）=====
const memberData = ref(null)
const promotion = ref(null)
const selectedCouponIds = ref([])
const usePoints = ref(false)
const promoLoading = ref(false)
const couponSelectRef = ref(null)

const memberDiscount = computed(() => Number(promotion.value?.memberDiscount || 0))
const couponDiscount = computed(() => Number(promotion.value?.couponDiscount || 0))
const pointsDiscount = computed(() => Number(promotion.value?.pointsDiscount || 0))
const pointsUsed = computed(() => Number(promotion.value?.pointsUsed || 0))
const availableCoupons = computed(() => promotion.value?.availableCoupons || [])
// 试算完成后再提示，避免进入页面瞬间「有券」闪一下
const couponReminderVisible = computed(
  () => !promoLoading.value && availableCoupons.value.length > 0 && selectedCouponIds.value.length === 0
)
const memberPoints = computed(() => Number(memberData.value?.points || 0))
const memberRateLabel = computed(() => {
  const r = Number(memberData.value?.discountRate || 1)
  if (r >= 1) return ''
  return (r * 10).toFixed(1).replace(/\.0$/, '') + '折'
})

const payAmount = computed(() => {
  const base = promotion.value?.payable != null ? Number(promotion.value.payable) : totalAmount.value
  // 跨店合单：运费按店铺分别计算（每店按各自商品总额判定满额免运），不能只收一份
  return base + displayFreight.value
})

/** 多店时每店运费之和；单店沿用原有口径，避免改动既有结算体验 */
const displayFreight = computed(() => {
  if (merchantCount.value <= 1) return freightAmount.value
  return groupedItems.value.reduce((s, g) => s + shopFreightOf(g.subtotal), 0)
})

/** 单个店铺的运费（与后端 calcFreight 同口径：该店商品总额达满额门槛则免运费） */
function shopFreightOf(subtotal) {
  if (!matchedZone.value || matchedZone.value.deliveryFee == null) return 0
  if (freeFreightEnabled.value && freeFreightThreshold.value > 0 && subtotal >= freeFreightThreshold.value) return 0
  return Number(matchedZone.value.deliveryFee)
}

/**
 * 按商品金额比例分摊，尾差全并入「金额最大的店铺」（同额取第一张），与后端 allocateAmount 同口径。
 * 结算页只做预估展示，实际落库金额以后端为准（两者口径一致，正常情况下数值相同）。
 */
function splitByRatio(total, bases) {
  const groupBase = bases.reduce((s, b) => s + b, 0)
  if (!bases.length || groupBase <= 0 || !total) return bases.map(() => 0)
  let maxIdx = 0
  for (let i = 1; i < bases.length; i++) {
    if (bases[i] > bases[maxIdx]) maxIdx = i
  }
  const shares = bases.map((b) => Math.round(((total * b) / groupBase) * 100) / 100)
  const sum = shares.reduce((s, v) => s + v, 0)
  shares[maxIdx] = Math.round((shares[maxIdx] + (total - sum)) * 100) / 100
  return shares
}

/** 积分数量分摊：整数向下取整，尾差并入最大店铺（与后端 allocatePoints 同口径） */
function splitPoints(total, bases) {
  const groupBase = bases.reduce((s, b) => s + b, 0)
  if (!bases.length || groupBase <= 0 || !total) return bases.map(() => 0)
  let maxIdx = 0
  for (let i = 1; i < bases.length; i++) {
    if (bases[i] > bases[maxIdx]) maxIdx = i
  }
  const shares = bases.map((b) => Math.floor((total * b) / groupBase))
  const sum = shares.reduce((s, v) => s + v, 0)
  shares[maxIdx] += total - sum
  return shares
}

/**
 * 各店铺的分摊结果：运费、券分摊、积分分摊与本店实付。
 * 实付 = 本店商品金额（已含会员价/活动价）+ 本店运费 − 券分摊 − 积分分摊，与后端子单落库口径一致。
 */
const groupShares = computed(() => {
  const groups = groupedItems.value
  const bases = groups.map((g) => Number(g.subtotal || 0))
  const couponShares = splitByRatio(couponDiscount.value, bases)
  const pointsShares = splitByRatio(pointsDiscount.value, bases)
  const pointsCounts = splitPoints(pointsUsed.value, bases)
  const map = {}
  groups.forEach((g, idx) => {
    const freight = merchantCount.value > 1 ? shopFreightOf(bases[idx]) : freightAmount.value
    map[g.key] = {
      freight,
      couponShare: couponShares[idx],
      pointsShare: pointsShares[idx],
      pointsUsed: pointsCounts[idx],
      pay: bases[idx] + freight - couponShares[idx] - pointsShares[idx],
      belowMin: merchantCount.value > 1 && minOrderAmount.value > 0 && bases[idx] < minOrderAmount.value
    }
  })
  return map
})

const canSubmit = computed(() => {
  if (!selectedAddressId.value || !items.value.length) return false
  // 跨店合单：每店单独校验起送价（后端逐子单校验，不能只看整单合计）
  if (merchantCount.value > 1 && Object.values(groupShares.value).some((s) => s.belowMin)) return false
  return true
})

// 商家自设营业时间（随优惠试算返回，不同店铺不同；未配置时 08:00-22:00 兜底，与后端一致）
const merchantHours = computed(() => ({
  start: promotion.value?.merchantBusinessStart || '08:00',
  end: promotion.value?.merchantBusinessEnd || '22:00'
}))
function clockNow() {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}
// 半小时达预判：收货地址在门店覆盖区（half_hour_supported）且当前处于商家自设营业时段内
const halfHourPreview = computed(() => {
  if (!matchedZone.value || matchedZone.value.halfHourSupported !== 1) return false
  const clock = clockNow()
  return clock >= merchantHours.value.start && clock <= merchantHours.value.end
})
// R-14：非营业时段提示（与后端标准单 ETA 顺延到营业开始的口径一致，营业时间取商家自设值）
const outOfHours = computed(() => {
  const clock = clockNow()
  return clock < merchantHours.value.start || clock > merchantHours.value.end
})
const arrivalPreviewTime = computed(() => {
  const t = new Date(Date.now() + 30 * 60 * 1000)
  const pad = (n) => String(n).padStart(2, '0')
  return `${pad(t.getHours())}:${pad(t.getMinutes())}`
})

// 新增地址
const addressDialogVisible = ref(false)
const savingAddress = ref(false)
const formRef = ref(null)
const addressForm = reactive({
  receiver: '',
  phone: '',
  province: '',
  city: '',
  district: '',
  detail: '',
  inColdZone: 0,
  isDefault: 0
})
const regionValidator = (rule, value, cb) => {
  if (!addressForm.province) return cb(new Error('请选择省份'))
  if (!addressForm.city) return cb(new Error('请填写城市'))
  if (!addressForm.district) return cb(new Error('请填写区/县'))
  cb()
}

// 冷链覆盖由系统判定（城市 + 区县对照配送区域表），用户不再自己勾
const coldInfo = reactive({ checked: false, covered: false, zoneName: '', reason: '' })
const coldText = computed(() => {
  if (!coldInfo.checked) return '填写城市与区/县后自动判定'
  return coldInfo.covered ? `在冷链配送范围内（${coldInfo.zoneName}）` : `不在冷链配送范围内：${coldInfo.reason}`
})
let coldTimer = null
async function refreshColdChain() {
  clearTimeout(coldTimer)
  coldTimer = setTimeout(async () => {
    const city = (addressForm.city || '').trim()
    const district = (addressForm.district || '').trim()
    if (!city || !district) {
      coldInfo.checked = false
      coldInfo.covered = false
      coldInfo.zoneName = ''
      coldInfo.reason = ''
      addressForm.inColdZone = 0
      return
    }
    try {
      const res = await coldChainCheck(city, district)
      const d = res.data || {}
      coldInfo.checked = true
      coldInfo.covered = !!d.covered
      coldInfo.zoneName = d.zoneName || ''
      coldInfo.reason = d.reason || ''
      addressForm.inColdZone = d.covered ? 1 : 0
    } catch (e) {
      coldInfo.checked = false
      addressForm.inColdZone = 0
    }
  }, 250)
}
watch(() => [addressForm.city, addressForm.district], refreshColdChain)

const addressRules = {
  receiver: [{ required: true, message: '请填写收货人', trigger: 'blur' }],
  phone: [{ required: true, message: '请填写电话', trigger: 'blur' }],
  detail: [{ required: true, message: '请填写详细地址', trigger: 'blur' }],
  // 省/市/区三项必须齐全：以前这三个框没进 rules，红色必填星号是摆设
  province: [{ validator: regionValidator, trigger: 'blur' }]
}

// 支付
const payDialogVisible = ref(false)
const createdOrder = ref(null)

// ===== 冷链温控前置校验 =====
// 结算前拉取每个冷链商品最近 3 条采样：任一条 WARN 或超出温区区间即视为异常，提交前拦截
const coldIssues = ref([])
const coldDialogVisible = ref(false)

function isBreachPoint(r) {
  if (!r) return false
  if (r.status === 'WARN') return true
  if (r.zoneMin == null || r.zoneMax == null) return false
  const t = Number(r.temp)
  return Number.isFinite(t) && (t < Number(r.zoneMin) || t > Number(r.zoneMax))
}

async function checkColdChain() {
  const coldItems = items.value.filter((i) => i.coldChainRequired === 1)
  if (!coldItems.length) {
    coldIssues.value = []
    return []
  }
  const issues = []
  await Promise.all(
    coldItems.map(async (item) => {
      try {
        const res = await productColdChain(item.productId, 3)
        const records = Array.isArray(res.data) ? res.data : []
        const breach = records.find(isBreachPoint)
        if (!breach) return
        const latest = records[0] || breach
        issues.push({
          key: item.key,
          productId: item.productId,
          name: item.name,
          temp: latest.temp,
          min: latest.zoneMin ?? breach.zoneMin,
          max: latest.zoneMax ?? breach.zoneMax,
          breachTemp: breach.temp,
          breachAt: breach.recordedAt
        })
      } catch (e) {
        // 温控接口不可用时不在前端误拦截，下单时服务端仍会兜底校验
      }
    })
  )
  const order = new Map(items.value.map((i, idx) => [i.key, idx]))
  issues.sort((a, b) => order.get(a.key) - order.get(b.key))
  coldIssues.value = issues
  return issues
}

function coldIssueOf(item) {
  return coldIssues.value.find((i) => i.productId === item.productId) || null
}

function onRemoveColdItems() {
  const bad = new Set(coldIssues.value.map((i) => i.key))
  items.value = items.value.filter((i) => !bad.has(i.key))
  coldIssues.value = []
  coldDialogVisible.value = false
  if (!items.value.length) {
    ElMessage.warning('已移除温控异常商品，订单中没有可结算的商品')
    router.replace('/cart')
    return
  }
  recalculate()
  ElMessage.success('已移除温控异常商品，请确认金额后继续提交')
}

async function onArrivalReminder(issue) {
  try {
    await productArrivalReminder(issue.productId)
    coldDialogVisible.value = false
    ElMessage.success('已登记到货提醒，门店复检通过后第一时间通知你')
  } catch (e) {
    // 拦截器已提示
  }
}

async function onSwitchSimilar(issue) {
  coldDialogVisible.value = false
  let categoryId = null
  try {
    const res = await productDetail(issue.productId)
    categoryId = res.data?.categoryId || null
  } catch (e) {
    categoryId = null
  }
  router.push({ path: '/products', query: categoryId ? { categoryId } : { keyword: issue.name } })
}

async function loadAddresses() {
  const res = await addressList()
  addresses.value = res.data || []
  const def = addresses.value.find((a) => a.isDefault === 1) || addresses.value[0]
  selectedAddressId.value = def ? def.id : null
}

async function loadItems() {
  if (directProductId.value) {
    // 直接购买
    const res = await productDetail(directProductId.value)
    const p = res.data
    items.value = [
      {
        key: 'direct',
        productId: p.id,
        name: p.name,
        mainImage: p.mainImage,
        price: p.price,
        discountPrice: p.discountPrice,
        quantity: directQuantity.value,
        subtotal: Number(p.price) * directQuantity.value,
        freshnessLevel: p.freshnessLevel,
        coldChainRequired: p.coldChainRequired,
        merchantId: p.merchantId,
        merchantName: p.merchantName
      }
    ]
  } else {
    // 购物车结算：取勾选条目
    const res = await cartList()
    const all = res.data || []
    items.value = all
      .filter((i) => cartItemIds.value.includes(String(i.id)))
      .map((i) => ({
        key: i.id,
        productId: i.productId,
        name: i.name,
        mainImage: i.mainImage,
        price: i.price,
        discountPrice: i.discountPrice,
        quantity: i.quantity,
        subtotal: i.subtotal,
        freshnessLevel: i.freshnessLevel,
        coldChainRequired: i.coldChainRequired,
        merchantId: i.merchantId,
        merchantName: i.merchantName
      }))
    if (!items.value.length) {
      ElMessage.warning('没有待结算的商品')
      router.replace('/cart')
    }
  }
}

async function loadMember() {
  try {
    const res = await memberInfo()
    memberData.value = res.data
  } catch (e) {
    memberData.value = null
  }
}

/** 调优惠引擎试算（会员价 + 券 + 积分），并用会员价回填清单单价，保证清单与总额一致 */
async function recalculate() {
  if (!items.value.length) return
  promoLoading.value = true
  try {
    const res = await promotionCalculate({
      lines: items.value.map((i) => ({ productId: i.productId, quantity: i.quantity })),
      couponIds: selectedCouponIds.value && selectedCouponIds.value.length ? selectedCouponIds.value : undefined,
      usePoints: usePoints.value
    })
    promotion.value = res.data
    const priceMap = res.data?.perItemPrice || {}
    items.value = items.value.map((i) => {
      const mp = priceMap[i.productId]
      const price = mp != null ? Number(mp) : Number(i.price)
      return { ...i, price, subtotal: price * i.quantity }
    })
  } catch (e) {
    // 券不可用等错误由拦截器提示；清空选择避免展示与实付不一致
  } finally {
    promoLoading.value = false
  }
}

/** 券展示文案 */
function couponLabel(c) {
  if (!c) return ''
  // 规则前置（R-05）：定向券明示仅按适用商品小计计算，避免用户误以为全单打折
  const scopeTip = c.scope === 'PRODUCT' ? '限指定商品' : c.scope === 'CATEGORY' ? '限指定分类' : ''
  const tip = scopeTip ? `【${scopeTip}】` : ''
  if (c.type === 'DISCOUNT') {
    const zhe = (Number(c.discountRate || 1) * 10).toFixed(1).replace(/\.0$/, '')
    const cap = Number(c.discountCap || 0) > 0 ? `（最高减¥${format(c.discountCap)}）` : ''
    return `${tip}${c.name} ${zhe}折${cap}`
  }
  return `${tip}${c.name}（满¥${format(c.threshold)}减¥${format(c.amount)}）`
}

function openCouponMenu() {
  couponSelectRef.value?.toggleMenu?.()
}

async function onSubmit() {
  // 防重入：双击/回车连发时只允许一次下单
  if (submitting.value) return
  if (!canSubmit.value) return
  submitting.value = true
  try {
    // 提交前刷新温控采样，异常给出可执行的出口而不是通用报错
    const issues = await checkColdChain()
    if (issues.length) {
      coldDialogVisible.value = true
      return
    }
  } finally {
    submitting.value = false
  }
  if (couponReminderVisible.value) {
    try {
      await ElMessageBox.confirm(
        `当前有 ${availableCoupons.value.length} 张可用优惠券未使用，确认不使用优惠券提交订单？`,
        '有可用优惠券',
        { type: 'warning', confirmButtonText: '仍要提交', cancelButtonText: '去使用' }
      )
    } catch (e) {
      openCouponMenu()
      return
    }
  }
  if (submitting.value) return
  submitting.value = true
  try {
    const payload = {
      addressId: selectedAddressId.value,
      remark: remark.value || undefined,
      deliveryDate: deliveryDate.value || undefined,
      deliverySlot: deliveryDateType.value === 'asap' ? undefined : deliverySlot.value || undefined,
      couponIds: selectedCouponIds.value && selectedCouponIds.value.length ? selectedCouponIds.value : undefined,
      usePoints: usePoints.value
    }
    if (directProductId.value) {
      payload.productId = directProductId.value
      payload.quantity = directQuantity.value
    } else {
      payload.cartItemIds = items.value.map((i) => i.key)
    }
    // silent：下面的错误都要按类型给出口（待支付订单可跳转、温控异常可移除），不走通用 toast
    const res = await orderCreate(payload, { silent: true })
    createdOrder.value = res.data
    payDialogVisible.value = true
  } catch (e) {
    await handleCreateError(e)
  } finally {
    submitting.value = false
  }
}

/** 下单失败按可恢复性分流：待支付订单 → 去支付；温控异常 → 处理弹窗；其余 → 明确报错 */
async function handleCreateError(e) {
  if (e?.response?.status === 401) {
    userStore.clearLocal()
    ElMessage.warning('登录已过期，请重新登录')
    router.push('/login')
    return
  }
  const msg = e?.response?.data?.message || e?.message || ''
  const pending = /订单\s+(F\d+)\s*待支付/.exec(msg)
  if (pending) {
    coldIssues.value = []
    try {
      await ElMessageBox.confirm(msg, '订单待支付', {
        type: 'info',
        confirmButtonText: '去支付',
        cancelButtonText: '留在本页'
      })
      router.push(`/order/${pending[1]}`)
    } catch (err) {
      // 用户选择留在本页，订单号已在提示里给出
    }
    return
  }
  if (msg.includes('冷链温控异常')) {
    await checkColdChain()
    coldDialogVisible.value = true
    if (!coldIssues.value.length) ElMessage.error(msg)
    return
  }
  ElMessage.error(msg || '提交失败，请稍后重试')
}

function onPaid() {
  payDialogVisible.value = false
  router.push('/orders')
}

async function onSaveAddress() {
  if (!formRef.value) return
  await formRef.value.validate()
  savingAddress.value = true
  try {
    await addressAdd(addressForm)
    ElMessage.success('地址已保存')
    addressDialogVisible.value = false
    await loadAddresses()
  } finally {
    savingAddress.value = false
  }
}

function fullAddress(addr) {
  return [addr.province, addr.city, addr.district, addr.detail].filter(Boolean).join(' ')
}
function imgClass(item) {
  return {
    'img-fresh': item.freshnessLevel === 'FRESH',
    'img-cold': item.freshnessLevel === 'COLD',
    'img-frozen': item.freshnessLevel === 'FROZEN'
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

onMounted(async () => {
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  loading.value = true
  try {
    await loadAddresses()
    await loadItems()
    await checkColdChain()
    await loadMember()
    await recalculate()
    // 拉取配送区域（运费/起送价展示）
    try {
      const zr = await deliveryZoneList()
      deliveryZones.value = zr.data || []
    } catch (e) {
      deliveryZones.value = []
    }
    // 拉取满额免运费门槛（凑单提示）
    try {
      const fr = await configFreight()
      freeFreightEnabled.value = fr.data?.enabled || false
      freeFreightThreshold.value = Number(fr.data?.freeFreightThreshold || 0)
    } catch (e) {
      freeFreightEnabled.value = false
    }
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.cold-hint {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.cold-hint.is-ok {
  color: var(--brand-green);
}
.cold-hint.is-no {
  color: var(--brand-accent-text);
}

.page-title {
  font-size: var(--fs-xl);
  margin-bottom: 16px;
  color: var(--text-1);
}

.section {
  margin-bottom: 16px;
}
.section :deep(.el-card__header) {
  display: flex;
  align-items: center;
  font-weight: 600;
  color: var(--text-1);
}
.section :deep(.el-card__header) span::before {
  content: "";
  display: inline-block;
  width: 4px;
  height: 15px;
  border-radius: 2px;
  margin-right: 8px;
  vertical-align: -2px;
  background: linear-gradient(180deg, var(--green-mid), var(--brand-green-deep));
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-weight: 600;
}

.address-list {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(320px, 100%), 1fr));
  gap: 12px;
}

.address-item {
  border: 1px solid var(--border-1);
  border-radius: 8px;
  padding: 12px 14px;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.address-item:hover {
  border-color: var(--el-color-primary-light-5);
}

.address-item.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.address-main {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-base);
}

.receiver {
  font-weight: 600;
  color: var(--text-1);
}

.phone {
  color: var(--text-2);
}

.address-detail {
  font-size: var(--fs-sm);
  color: var(--text-3);
  margin-top: 6px;
}

.goods-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--border-1);
}

.goods-row:last-child {
  border-bottom: none;
}

.goods-img {
  width: 64px;
  height: 64px;
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  padding: 5px;
  box-shadow: inset 0 0 0 1px var(--border-2);
}

.goods-img .emoji {
  font-size: var(--fs-3xl);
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

.goods-info {
  flex: 1;
  min-width: 0;
}

.goods-name {
  font-size: var(--fs-base);
  color: var(--text-1);
}

/* 窄屏时数量并入商品名一行，避免单价/数量/小计三列把商品名挤成竖排 */
.goods-qty-inline {
  display: none;
  margin-left: 6px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.goods-tags {
  display: flex;
  gap: 4px;
  margin-top: 4px;
}

.goods-head {
  display: flex;
  gap: 12px;
  padding: 0 0 8px;
  border-bottom: 1px solid var(--border-1);
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.gh-name {
  flex: 1;
  min-width: 0;
}
.goods-head .goods-subtotal {
  color: var(--text-4);
  font-weight: 400;
}

/* 跨店合单：店铺分组标题（单店铺时不渲染） */
.shop-group-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 12px;
  padding: 7px 12px;
  border-radius: var(--radius-sm);
  background: var(--brand-green-tint);
  border-left: 3px solid var(--brand-green);
  font-size: var(--fs-sm);
}
.shop-group-head:first-child {
  margin-top: 0;
}
.shop-group-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.shop-group-name {
  font-weight: 600;
  color: var(--text-1);
}
.shop-group-subtotal {
  color: var(--brand-price);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
/* 该店运费 / 券积分分摊 / 本店实付：让用户看清一笔合单里每家店出了多少 */
.shop-group-share {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.shop-group-pay {
  margin-left: auto;
  color: var(--brand-price);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.multi-store-freight-hint {
  text-align: right;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.dt-eta {
  width: fit-content;
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-top: 4px;
  padding: 5px 12px;
  border-radius: var(--radius-full);
  font-size: var(--fs-xs);
  color: var(--brand-green-deep);
  background: var(--brand-green-tint);
  border: 1px solid var(--mint-border);
}

.goods-price {
  width: 90px;
  text-align: right;
  color: var(--text-3);
  font-size: var(--fs-sm);
}

.goods-qty {
  width: 60px;
  text-align: center;
  color: var(--text-3);
  font-size: var(--fs-sm);
}

.goods-subtotal {
  width: 100px;
  text-align: right;
  color: var(--brand-price);
  font-weight: 600;
}

.amount-panel {
  border-bottom: 1px solid var(--border-1);
  padding-bottom: 12px;
}

.amount-row {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 24px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 2.1;
  max-width: 380px;
  margin-left: auto;
}

.min-order-hint {
  text-align: right;
  font-size: var(--fs-xs);
  color: var(--el-color-warning-dark-2);
}

.arrival-hint {
  text-align: right;
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}

.arrival-hint.half-hour {
  color: var(--brand-green);
  font-weight: 600;
}

.amount-row.total {
  font-size: var(--fs-base);
  color: var(--text-1);
}

.total-price {
  color: var(--brand-price);
  font-size: var(--fs-2xl);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* 提交订单：暖橙渐变强引导 */
.submit-btn {
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  border: none;
  color: var(--text-invert);
  font-weight: 700;
  padding: 0 32px;
  box-shadow: var(--shadow-accent);
  transition: all var(--transition-fast);
}
.submit-btn:hover {
  background: linear-gradient(120deg, var(--amber-mid), var(--orange-mid));
  transform: translateY(-1px);
  box-shadow: var(--shadow-accent-hover);
}
.submit-btn.is-disabled {
  background: var(--border-1);
  color: var(--border-3);
  box-shadow: none;
  transform: none;
}

.remark-row {
  margin: 14px 0;
}

.submit-row {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
}

.region-row {
  display: flex;
  gap: 8px;
}

/* 配送时间选择 */
.delivery-time {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.dt-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.dt-label {
  font-size: var(--fs-sm);
  color: var(--text-3);
  width: 64px;
  flex-shrink: 0;
}
.dt-tip {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.dt-tip b {
  color: var(--el-color-primary);
}

/* 满额免运费凑单提示 */
.free-freight-hint {
  text-align: right;
  font-size: var(--fs-xs);
  color: var(--el-color-warning-dark-2);
  margin-top: 2px;
}
.free-freight-hint b {
  color: var(--brand-price);
}
.free-freight-hint.reached {
  color: var(--brand-green);
  font-weight: 600;
}

/* 会员 / 优惠券 / 积分抵扣 */
.member-hint {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-xs);
  color: var(--brand-green-deep);
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: var(--radius-sm);
  background: linear-gradient(120deg, var(--brand-green-tint), var(--brand-green-mint));
  border: 1px solid var(--mint-border);
}
.member-badge {
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  color: var(--text-invert);
  padding: 1px 10px;
  border-radius: 999px;
  font-size: var(--fs-xs);
  font-weight: 600;
}
.member-hint b {
  color: var(--brand-price);
}
.promo-row {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 10px;
  font-size: var(--fs-sm);
}
.promo-label {
  color: var(--text-3);
  flex-shrink: 0;
}
.promo-tip,
.promo-empty {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
.coupon-reminder {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--el-color-warning-dark-2);
}
.coupon-select.is-reminding :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--brand-accent) inset;
}
.amount-row.discount .discount-val {
  color: var(--brand-price);
  font-weight: 600;
}

/* 冷链温控异常 */
.cold-issue-label {
  margin-top: 6px;
  font-size: var(--fs-xs);
  color: var(--el-color-warning-dark-2);
}
.cold-banner {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  color: var(--el-color-warning-dark-2);
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
}
.cold-dialog-tip {
  font-size: var(--fs-sm);
  color: var(--text-2);
  line-height: 1.7;
  margin-bottom: 12px;
}
.cold-issue-card {
  border: 1px solid var(--el-color-warning-light-5);
  background: var(--el-color-warning-light-9);
  border-radius: var(--radius-sm);
  padding: 10px 14px;
  margin-bottom: 10px;
}
.cold-issue-card:last-child {
  margin-bottom: 0;
}
.ci-name {
  font-weight: 600;
  color: var(--text-1);
  margin-bottom: 6px;
}
.ci-row {
  display: flex;
  justify-content: space-between;
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.9;
}
.ci-row b {
  color: var(--el-color-warning-dark-2);
}

/* 窄屏：商品行折成「商品信息 + 小计」两行，避免单价/数量/小计三列把商品名挤成竖排 */
@media (max-width: 680px) {
  .goods-head {
    display: none;
  }
  .goods-row {
    flex-wrap: wrap;
    align-items: flex-start;
    row-gap: 6px;
  }
  .goods-info {
    flex-basis: calc(100% - 76px);
  }
  .goods-price,
  .goods-qty {
    display: none;
  }
  .goods-qty-inline {
    display: inline;
  }
  .goods-subtotal {
    width: auto;
    margin-left: auto;
  }
  .amount-row {
    max-width: none;
  }
  .region-row {
    flex-wrap: wrap;
  }
  .submit-row {
    flex-wrap: wrap;
  }
  .submit-row .el-button {
    flex: 1;
    margin-left: 0;
  }
  .dt-row {
    align-items: flex-start;
  }
  .dt-label {
    width: 56px;
  }
}
</style>
