<template>
  <el-dialog
    :model-value="modelValue"
    title="订单支付"
    width="420px"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    @update:model-value="(val) => !val && onBeforeClose()"
  >
    <div class="pay-dialog" v-loading="creating">
      <!-- 待支付 -->
      <template v-if="payment && payment.status === 'PENDING'">
        <div class="pay-amount">
          <span>支付金额</span>
          <span class="amount">¥{{ format(payment.amount) }}</span>
        </div>
        <div class="qr-box">
          <div class="qr-frame">
            <img v-if="qrDataUrl" :src="qrDataUrl" class="qr-img" alt="支付二维码" />
            <div v-else class="mock-qr-inner">
              <el-icon :size="44"><Wallet /></el-icon>
              <span>模拟收银台</span>
            </div>
          </div>
          <p class="qr-tip">请使用微信 / 支付宝扫码支付</p>
        </div>
        <div class="pay-countdown" v-if="remainSeconds > 0">
          支付剩余时间：<span class="countdown">{{ formatCountdown(remainSeconds) }}</span>
          ，超时订单将自动取消
        </div>
        <el-button
          type="success"
          size="large"
          class="pay-btn"
          :loading="confirming"
          @click="onConfirmPay"
        >模拟支付成功</el-button>
      </template>

      <!-- 支付成功 -->
      <div class="pay-success" v-else-if="payment && payment.status === 'SUCCESS'">
        <el-result icon="success" title="支付成功" :sub-title="`实付 ¥${format(payment.amount)}`">
          <template #extra>
            <p class="txn">交易号：{{ payment.transactionId }}</p>
            <div class="success-actions">
              <el-button type="primary" @click="goOrders">查看订单</el-button>
              <el-button @click="goHome">继续购物</el-button>
            </div>
          </template>
        </el-result>
      </div>

      <el-empty v-else-if="!creating && !payment" description="支付单创建失败，请稍后重试" />
    </div>
  </el-dialog>
</template>

<script setup>
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import QRCode from 'qrcode'
import { paymentCreate, paymentConfirm } from '@/api/payments'
import { QR_DARK, QR_LIGHT } from '@/utils/brandPalette'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  /** 订单对象（需含 id / orderNo / payAmount） */
  order: { type: Object, default: null }
})

const emit = defineEmits(['update:modelValue', 'paid'])

const router = useRouter()
const payment = ref(null)
const creating = ref(false)
const confirming = ref(false)
const remainSeconds = ref(0)
const qrDataUrl = ref('')
let timer = null

const format = (v) => (v == null ? '0.00' : Number(v).toFixed(2))

function formatCountdown(sec) {
  const m = Math.floor(sec / 60)
  const s = sec % 60
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

/** 把支付链接渲染成二维码图片（data URL，无外部请求） */
async function renderQr(text) {
  if (!text) {
    qrDataUrl.value = ''
    return
  }
  try {
    qrDataUrl.value = await QRCode.toDataURL(text, {
      width: 340,
      margin: 1,
      errorCorrectionLevel: 'M',
      color: { dark: QR_DARK, light: QR_LIGHT }
    })
  } catch (e) {
    qrDataUrl.value = ''
  }
}

async function createPayment() {
  if (!props.order?.id) return
  creating.value = true
  try {
    const res = await paymentCreate(props.order.id)
    payment.value = res.data
    remainSeconds.value = props.order.remainSeconds || 0
    // 二维码内容：优先用后端返回的支付链接（codeUrl），缺失时用订单号构造模拟收银台链接
    await renderQr(payment.value.codeUrl || `mockpay://cashier?payNo=${payment.value.payNo || ''}&amount=${payment.value.amount ?? ''}`)
    startCountdown()
  } catch (e) {
    payment.value = null
  } finally {
    creating.value = false
  }
}

function startCountdown() {
  clearInterval(timer)
  timer = setInterval(() => {
    if (remainSeconds.value > 0) {
      remainSeconds.value -= 1
    } else {
      clearInterval(timer)
    }
  }, 1000)
}

async function onConfirmPay() {
  // 防重复提交：确认中的连点直接忽略（后端幂等保证数据正确，
  // 但重复请求会让用户看到「已成功却还弹失败提示」的困惑）
  if (!payment.value || confirming.value) return
  confirming.value = true
  try {
    const res = await paymentConfirm(payment.value.payNo)
    payment.value = res.data
    clearInterval(timer)
    ElMessage.success('支付成功')
    emit('paid', res.data)
  } catch (e) {
    // 错误由拦截器统一提示；失败时允许重试（confirming 复位）
  } finally {
    confirming.value = false
  }
}

async function onBeforeClose() {
  if (payment.value && payment.value.status === 'PENDING') {
    try {
      await ElMessageBox.confirm('订单尚未支付，关闭后可在「我的订单」继续支付。确认关闭？', '提示', {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消'
      })
    } catch (e) {
      return // 取消关闭
    }
  }
  clearInterval(timer)
  emit('update:modelValue', false)
}

function goOrders() {
  clearInterval(timer)
  emit('update:modelValue', false)
  router.push('/orders')
}

function goHome() {
  clearInterval(timer)
  emit('update:modelValue', false)
  router.push('/home')
}

watch(
  () => props.modelValue,
  (val) => {
    if (val) {
      payment.value = null
      createPayment()
    } else {
      clearInterval(timer)
    }
  }
)

onMounted(() => {
  if (props.modelValue) createPayment()
})
</script>

<style scoped>
.pay-dialog {
  min-height: 320px;
}

.pay-amount {
  display: flex;
  align-items: baseline;
  justify-content: center;
  gap: 8px;
  font-size: var(--fs-base);
  color: var(--text-2);
  margin-bottom: 16px;
}

.pay-amount .amount {
  font-size: var(--fs-3xl);
  font-weight: 700;
  color: var(--brand-price);
  font-variant-numeric: tabular-nums;
}

.qr-box {
  text-align: center;
}

.qr-frame {
  width: 180px;
  height: 180px;
  margin: 0 auto;
  border-radius: 12px;
  overflow: hidden;
  background: var(--bg-card);
  border: 1px solid var(--border-1);
  display: flex;
  align-items: center;
  justify-content: center;
}

.qr-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}

.mock-qr-inner {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: var(--el-color-primary);
  font-size: var(--fs-base);
}

.qr-tip {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin: 12px 0 4px;
}

.pay-countdown {
  text-align: center;
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 12px 0;
}

.countdown {
  color: var(--brand-price);
  font-weight: 600;
}

.pay-btn {
  width: 100%;
  margin-top: 8px;
}

.pay-success {
  padding: 12px 0;
}

.txn {
  font-size: var(--fs-xs);
  color: var(--text-4);
  text-align: center;
}

.success-actions {
  display: flex;
  justify-content: center;
  gap: 12px;
  margin-top: 12px;
}
</style>
