<template>
  <div class="orders-page page-container">
    <div class="page-head"><span class="page-title">我的订单</span></div>

    <el-card class="custom-card">
      <el-tabs v-model="activeStatus" @tab-change="onTabChange">
        <el-tab-pane label="全部" name="" />
        <el-tab-pane label="待支付" name="CREATED" />
        <el-tab-pane label="已支付" name="PAID" />
        <el-tab-pane label="已发货" name="SHIPPED" />
        <el-tab-pane label="已收货" name="DELIVERED" />
        <el-tab-pane label="已完成" name="COMPLETED" />
        <el-tab-pane label="已取消" name="CANCELLED" />
      </el-tabs>

      <!-- 通知定位提示条：从通知点进来时展示，可一键清除 -->
      <el-alert
        v-if="locateNo"
        type="success"
        show-icon
        :closable="true"
        style="margin-bottom: 12px"
        :title="`已定位订单 ${locateNo}（高亮卡片）`"
        @close="clearLocate"
      />

      <div v-loading="loading">
        <el-empty v-if="!loading && !list.length" description="暂无相关订单">
          <el-button type="primary" @click="$router.push('/products')">去逛逛</el-button>
        </el-empty>

        <div
          v-for="order in list"
          :key="order.id"
          class="order-card"
          :class="{ 'order-locate': order.orderNo === locateNo }"
        >
          <div class="order-head">
            <span class="order-no">订单号：{{ order.orderNo }}</span>
            <span class="order-time">{{ formatTime(order.createdAt) }}</span>
            <el-tag :type="statusTagType(order.status)" size="small" round>{{ order.statusText }}</el-tag>
            <el-tag v-if="order.orderType === 'SECKILL'" type="danger" size="small" effect="plain" round
              >秒杀</el-tag
            >
            <el-tag v-if="order.orderType === 'PRESALE'" type="warning" size="small" effect="plain" round
              >预售</el-tag
            >
            <el-tag
              v-if="order.refundStatus === 'APPLIED'"
              type="warning"
              size="small"
              effect="plain"
              round
              >{{ order.refundStatusText }}</el-tag
            >
            <el-tag v-else-if="order.refundStatus === 'REJECTED'" type="info" size="small" effect="plain" round
              >{{ order.refundStatusText }}</el-tag
            >
            <el-tag
              v-else-if="order.refundStatus === 'REFUNDED'"
              type="info"
              size="small"
              effect="plain"
              round
              >{{ order.refundStatusText }}</el-tag
            >
            <el-tag v-if="order.slaStatus === 'LATE'" type="danger" size="small" effect="plain" round
              >迟到 {{ order.delayMinutes }} 分钟</el-tag
            >
            <el-tag
              v-else-if="order.slaStatus === 'AT_RISK'"
              type="warning"
              size="small"
              effect="plain"
              round
              >在途超时 {{ order.delayMinutes }} 分钟</el-tag
            >
            <el-tag
              v-if="order.deliveryType === 'COLD_CHAIN'"
              type="primary"
              size="small"
              effect="plain"
              round
              >冷链配送</el-tag
            >
            <el-tag
              v-if="order.deliveryMode === 'HALF_HOUR'"
              type="success"
              size="small"
              effect="dark"
              round
              ><el-icon><Zap /></el-icon> 半小时达</el-tag
            >
          </div>
          <div class="order-body" @click="$router.push(`/order/${order.orderNo}`)">
            <div v-for="item in order.items" :key="item.id" class="order-goods">
              <div class="goods-img" :class="imgClass(item)">
                <LazyImg :src="item.productImage" class="prod-img" alt="" />
              </div>
              <div class="goods-name">{{ item.productName }}</div>
              <div class="goods-qty">x{{ item.quantity }}</div>
            </div>
          </div>
          <div class="order-foot">
            <span class="order-total"
              >实付：<b>¥{{ format(order.payAmount) }}</b></span
            >
            <div class="order-actions">
              <el-button
                v-if="order.status === 'CREATED' || (order.status === 'PAID' && !order.shipTime && !order.pickingStarted && !['APPLIED', 'APPROVED'].includes(order.refundStatus))"
                size="small"
                @click="onCancel(order)"
                >{{ order.status === 'PAID' ? '取消并退款' : '取消订单' }}</el-button
              >
              <el-button v-if="order.status === 'CREATED'" size="small" class="pay-btn" @click="onPay(order)"
                >去支付</el-button
              >
              <el-button
                v-if="order.status === 'DELIVERED'"
                type="primary"
                size="small"
                @click="onReceive(order)"
                >确认收货</el-button
              >
              <el-button
                v-if="canRefund(order)"
                size="small"
                @click="onRefundApply(order)"
                >{{ order.refundStatus === 'REJECTED' ? '再次申请退款' : '申请退款' }}</el-button
              >
              <el-button size="small" @click="$router.push(`/order/${order.orderNo}`)">订单详情</el-button>
            </div>
          </div>
        </div>

        <div class="pagination" v-if="total > size">
          <el-pagination
            background
            layout="prev, pager, next"
            :current-page="page"
            :page-size="size"
            :total="total"
            @current-change="onPageChange"
          />
        </div>
      </div>
    </el-card>

    <!-- 支付弹窗（列表页去支付复用） -->
    <PaymentDialog v-model="payDialogVisible" :order="payingOrder" @paid="onPaid" />
  </div>
</template>

<script setup>
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { orderList, orderCancel, orderReceive, orderRefundApply } from '@/api/order'
import PaymentDialog from '@/components/PaymentDialog.vue'
import LazyImg from '@/components/LazyImg.vue'
import { formatTime } from '@/utils/formatTime'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const activeStatus = ref('')
const list = ref([])
const loading = ref(false)
const page = ref(1)
// 每页 4 张订单卡：一屏放得下（约 4×190px + 页头），无需下拉即可看全并翻页
const size = ref(4)
const total = ref(0)

const payDialogVisible = ref(false)
const payingOrder = ref(null)

async function load() {
  if (!userStore.isLoggedIn) return
  loading.value = true
  try {
    const res = await orderList({
      status: activeStatus.value || undefined,
      page: page.value,
      size: size.value
    })
    list.value = res.data?.records || []
    total.value = Number(res.data?.total || 0)
  } catch (e) {
    console.warn('[OrderList] 订单加载失败', e)
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function onTabChange() {
  // 切状态页签视为放弃定位（该状态下可能看不到目标订单）
  if (locateNo.value) clearLocate()
  page.value = 1
  load()
}

// ---------- 通知定位：/orders?orderNo=X → 自动翻到所在页并高亮订单卡 ----------
const locateNo = ref('')

/** 通知跳转进入时：先按订单号确认存在，再在「全部」视图分页扫描到所在页 */
async function locateFromQuery() {
  const target = String(route.query.orderNo || '')
  if (!target) return
  locateNo.value = '' // 先清掉，确保同页重复点击（_locate 变化）时高亮脉冲重新播放
  await nextTick()
  try {
    const hit = await orderList({ orderNo: target, page: 1, size: 1 })
    if (!hit.data?.records?.length) {
      ElMessage.warning(`未找到订单 ${target}，可能已被删除`)
      return
    }
    activeStatus.value = ''
    page.value = 1
    await load()
    const maxPage = Math.min(Math.ceil(total.value / size.value) || 1, 50)
    let found = list.value.some((o) => o.orderNo === target)
    for (let p = 2; !found && p <= maxPage; p++) {
      page.value = p
      await load()
      found = list.value.some((o) => o.orderNo === target)
    }
    if (!found) {
      ElMessage.warning(`未找到订单 ${target}`)
      return
    }
    locateNo.value = target
    await nextTick()
    document.querySelector('.order-locate')?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  } catch (e) {
    // 接口错误已有统一提示
  }
}

function clearLocate() {
  locateNo.value = ''
  if (route.query.orderNo) router.replace({ query: {} })
}

function onPageChange(p) {
  page.value = p
  load()
  // 翻页后回到页首，避免停在上一页尾部的滚动位置
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

function onPay(order) {
  payingOrder.value = order
  payDialogVisible.value = true
}

async function onPaid() {
  payDialogVisible.value = false
  ElMessage.success('支付成功')
  await load()
}

async function onCancel(order) {
  const refunding = order.status === 'PAID'
  await ElMessageBox.confirm(
    refunding
      ? `订单 ${order.orderNo} 已支付但尚未发货，确认取消？款项将原路退回。`
      : `确认取消订单 ${order.orderNo}？`,
    refunding ? '取消并退款' : '取消订单',
    { type: 'warning' }
  )
  await orderCancel(order.orderNo, '用户取消')
  ElMessage.success(refunding ? '订单已取消，款项原路退回中' : '订单已取消')
  await load()
}

async function onReceive(order) {
  await ElMessageBox.confirm('确认已收到商品？', '确认收货', { type: 'warning' })
  await orderReceive(order.orderNo)
  ElMessage.success('已确认收货')
  await load()
}

/**
 * 可申请退款：已支付未完结，或已完成但在售后窗口内（默认 7 天，自收货时间起，与后端
 * refund.after-sale-days 对齐；后端为权威校验，此处仅控制按钮显隐），
 * 且无进行中的退款申请（被驳回后可再次申请）。
 */
const AFTER_SALE_DAYS = 7
function canRefund(order) {
  const rs = order.refundStatus || 'NONE'
  if (rs !== 'NONE' && rs !== 'REJECTED') return false
  if (['PAID', 'SHIPPED', 'DELIVERED'].includes(order.status)) return true
  // 已完成订单：仅售后窗口内可申请（兜底 receiveTime 缺失时不允许，交后端裁决）
  if (order.status === 'COMPLETED' && order.receiveTime) {
    const received = new Date(order.receiveTime.replace(' ', 'T'))
    return received.getTime() >= Date.now() - AFTER_SALE_DAYS * 24 * 3600 * 1000
  }
  return false
}

async function onRefundApply(order) {
  const { value } = await ElMessageBox.prompt('请填写退款原因，商家将尽快审核', '申请退款', {
    confirmButtonText: '提交申请',
    cancelButtonText: '取消',
    inputPattern: /.+/,
    inputErrorMessage: '退款原因不能为空',
    inputPlaceholder: '如：商品不新鲜 / 送错了 / 不想要了'
  }).catch(() => ({ value: null }))
  if (!value) return
  await orderRefundApply(order.orderNo, value)
  ElMessage.success('退款申请已提交，等待商家审核')
  await load()
}

function statusTagType(status) {
  return (
    {
      CREATED: 'warning',
      PAID: 'success',
      SHIPPED: 'primary',
      DELIVERED: 'primary',
      COMPLETED: 'info',
      CANCELLED: 'info'
    }[status] || 'info'
  )
}
function imgClass(item) {
  return {
    'img-fresh': item.freshnessLevel === 'FRESH',
    'img-cold': item.freshnessLevel === 'COLD',
    'img-frozen': item.freshnessLevel === 'FROZEN'
  }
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
  await load()
  await locateFromQuery()
})

/** 已停留在本页时再点通知：同订单会追加一次性参数，需要按完整地址重新定位 */
watch(
  () => route.fullPath,
  () => {
    if (route.query.orderNo && userStore.isLoggedIn) locateFromQuery()
  }
)
</script>

<style scoped>
.page-title {
  font-size: var(--fs-xl);
  margin-bottom: 16px;
  color: var(--text-1);
}

.order-card {
  border: 1px solid var(--border-1);
  border-radius: 10px;
  margin-bottom: 16px;
  overflow: hidden;
  transition: box-shadow var(--transition-fast);
}

.order-card:hover {
  box-shadow: var(--shadow-sm);
}

/* 通知定位高亮：脉冲 3 次后稳定为浅绿底，配合提示条与滚动定位 */
.order-card.order-locate {
  background: var(--brand-green-tint);
  border-color: var(--brand-green, #23a156);
  box-shadow: 0 0 0 2px var(--brand-green-tint);
  animation: locate-pulse 1s ease-in-out 3;
}
@keyframes locate-pulse {
  0%,
  100% {
    background-color: var(--brand-green-tint);
  }
  50% {
    background-color: var(--amber-pulse);
  }
}
@media (prefers-reduced-motion: reduce) {
  .order-card.order-locate {
    animation: none;
  }
}

.order-head {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 16px;
  background: var(--brand-green-tint);
  font-size: var(--fs-sm);
  color: var(--text-3);
  flex-wrap: wrap;
}

.order-no {
  font-weight: 600;
  color: var(--text-1);
}

.order-time {
  color: var(--text-4);
}

.order-body {
  padding: 12px 16px;
  cursor: pointer;
}

.order-body:hover {
  background: var(--bg-hover);
}

.order-goods {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 0;
}

.goods-img {
  width: 48px;
  height: 48px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.goods-img .emoji {
  font-size: var(--fs-2xl);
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
  flex: 1;
  font-size: var(--fs-base);
  color: var(--text-1);
}

.goods-qty {
  color: var(--text-4);
  font-size: var(--fs-sm);
}

.order-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 16px;
  border-top: 1px solid var(--border-1);
}

/* 订单卡操作按钮是移动端主操作：size=small 实测仅 24px 高，补足到 32px 热区 */
.order-actions .el-button {
  min-height: 32px;
  padding: 8px 12px;
}

.order-total {
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.order-total b {
  color: var(--brand-price);
  font-size: 17px;
}

/* 去支付：暖橙渐变强引导 */
.pay-btn {
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  border: none;
  color: var(--text-invert);
  font-weight: 600;
  transition: all var(--transition-fast);
}
.pay-btn:hover {
  background: linear-gradient(120deg, var(--amber-mid), var(--orange-mid));
}

.order-actions {
  display: flex;
  gap: 8px;
}

.pagination {
  display: flex;
  justify-content: center;
  margin-top: 8px;
}

/* 移动端：订单卡操作按钮换行，避免横向被裁 */
@media (max-width: 640px) {
  .order-foot {
    flex-wrap: wrap;
    gap: 8px;
  }
  .order-foot .el-button {
    margin-left: 0;
  }
}
</style>
