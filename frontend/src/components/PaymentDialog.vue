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
        <div class="pay-channel" v-if="enabledChannels.length > 1">
          <span>支付方式</span>
          <el-radio-group v-model="selectedChannel" size="small" @change="changeChannel">
            <el-radio-button v-for="c in enabledChannels" :key="c.code" :label="c.code">
              {{ c.name }}
            </el-radio-button>
          </el-radio-group>
        </div>
        <div class="pay-amount">
          <span>支付金额</span>
          <span class="amount">¥{{ format(payment.amount) }}</span>
        </div>
        <template v-if="payment.channel === 'ALIPAY'">
          <div class="qr-box" v-if="qrDataUrl">
            <div class="qr-frame alipay-qr">
              <img :src="qrDataUrl" class="qr-img" alt="支付宝付款二维码" />
              <span class="alipay-badge">支</span>
            </div>
            <p class="qr-tip">请用支付宝 App「扫一扫」识别付款，支付后本页自动确认</p>
          </div>
          <div class="alipay-box" v-else>
            <p class="alipay-title">支付宝网页支付</p>
            <p class="alipay-hint">
              点击下方按钮前往支付宝收银台扫码支付；支付完成后返回订单页查看结果。
            </p>
          </div>
          <div class="pay-countdown" v-if="remainSeconds > 0">
            支付剩余时间：<span class="countdown">{{ formatCountdown(remainSeconds) }}</span>
            ，超时订单将自动取消
          </div>
          <el-button text type="primary" class="alipay-open" @click="reopenAlipay">
            在浏览器打开支付宝付款页
          </el-button>
        </template>
        <template v-else>
          <div class="qr-box">
            <div class="qr-frame">
              <img v-if="qrDataUrl" :src="qrDataUrl" class="qr-img" alt="支付二维码" />
              <div v-else class="mock-qr-inner">
                <el-icon :size="44"><Wallet /></el-icon>
                <span>模拟收银台</span>
              </div>
            </div>
            <p class="qr-tip">演示通道：不会真实扣款，点击下方按钮模拟支付成功</p>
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

      <div v-else-if="!creating && !payment" class="pay-failed">
        <el-empty :image-size="80" :description="payError || '支付单创建失败，请稍后重试'" />
        <div class="pay-failed-action">
          <el-button type="primary" @click="openDialog">重新获取支付单</el-button>
        </div>
      </div>
    </div>
  </el-dialog>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import QRCode from 'qrcode'
import { paymentCreate, paymentCreateGroup, paymentConfirm, paymentChannels, paymentGet } from '@/api/payments'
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
/** 建支付单失败的原因：限流与业务错误分开显示，不再一律「支付单创建失败」 */
const payError = ref('')
const remainSeconds = ref(0)
const qrDataUrl = ref('')
const channels = ref([])
const selectedChannel = ref('')
const alipayHtml = ref('')
let timer = null
let alipayPoll = null

const enabledChannels = computed(() => channels.value.filter((c) => c.enabled))

function submitAlipayForm(html) {
  if (!html) return false
  // 只接受支付宝官方网关的表单；用 DOM 导入后手动 submit，避免 innerHTML 执行脚本
  const doc = new DOMParser().parseFromString(html, 'text/html')
  const form = doc.querySelector('form')
  const action = form?.getAttribute('action') || ''
  // 沙箱网关是 openapi-sandbox.dl.alipaydev.com，允许网关前的可选子域
  if (!/^https:\/\/openapi(?:-sandbox)?(?:\.[a-z0-9-]+)*\.(?:alipay|alipaydev)\.com\//i.test(action)) {
    console.warn('[alipay] 表单 action 不在网关白名单，改为按链接跳转:', action)
    return false
  }
  const clone = document.importNode(form, true)
  clone.style.display = 'none'
  document.body.appendChild(clone)
  clone.submit()
  return true
}

async function loadChannels() {
  try {
    const res = await paymentChannels()
    const data = res.data || {}
    channels.value = data.channels || []
    const pref = data.preference?.channel
    const usable = enabledChannels.value.some((c) => c.code === pref)
    if (usable) selectedChannel.value = pref
    if (!enabledChannels.value.some((c) => c.code === selectedChannel.value)) {
      selectedChannel.value = enabledChannels.value[0]?.code || ''
    }
  } catch (e) {
    channels.value = []
  }
}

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

/** 命中写频控（429）的自动重试间隔：1s / 2s，最多两次 */
const RETRY_DELAYS = [1000, 2000]

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

function isRateLimited(e) {
  return e?.response?.status === 429 || e?.code === 429
}

/**
 * 把建支付单失败翻译成可执行文案：
 * - 限流：明确是「请求过于频繁」，用户知道等会儿重试即可（订单已建成，不会丢）；
 * - 业务错误（订单状态不支持支付、渠道不支持等）：原样透出后端原因；
 * - 兜底：通用文案。
 */
function payErrorText(e) {
  if (isRateLimited(e)) return '请求过于频繁，请稍后重试'
  const msg = e?.response?.data?.message || e?.message || ''
  if (msg && !/status code \d+|Network Error|timeout of \d+ms|ECONN|ERR_/i.test(msg)) return msg
  return '支付单创建失败，请稍后重试'
}

async function createPayment() {
  // 跨店合单：一笔支付覆盖整组（out_trade_no = 组号）；单店铺仍走原单订单支付
  const isGroup = Number(props.order?.merchantCount || 1) > 1 && !!props.order?.groupNo
  if (!isGroup && !props.order?.id) return
  creating.value = true
  payError.value = ''
  try {
    let res = null
    // 429 是瞬时可恢复错误（订单已建成），指数退避自动重试；业务错误立即失败
    for (let attempt = 0; ; attempt++) {
      try {
        res = isGroup
          ? await paymentCreateGroup(props.order.groupNo, selectedChannel.value, { silent: true })
          : await paymentCreate(props.order.id, selectedChannel.value, { silent: true })
        break
      } catch (e) {
        if (isRateLimited(e) && attempt < RETRY_DELAYS.length) {
          await sleep(RETRY_DELAYS[attempt])
          continue
        }
        throw e
      }
    }
    const data = res.data || {}
    payment.value = data
    selectedChannel.value = data.channel || selectedChannel.value
    remainSeconds.value = props.order.remainSeconds || 0
    alipayHtml.value = data.paymentHtml || ''
    if (data.channel === 'ALIPAY') {
      // 支付宝：优先把收款二维码直接展示在弹窗里（当面付短链/page.pay 网关链接），
      // 用户在页面内扫码即可；保留「浏览器打开付款页」作为兜底。
      await renderQr(data.codeUrl || '')
      startCountdown()
      startAlipayPoll()
    } else {
      // 二维码内容：优先用后端返回的支付链接（codeUrl），缺失时用订单号构造模拟收银台链接
      await renderQr(data.codeUrl || `mockpay://cashier?payNo=${data.payNo || ''}&amount=${data.amount ?? ''}`)
      startCountdown()
    }
  } catch (e) {
    payment.value = null
    payError.value = payErrorText(e)
    // 自动重试期间拦截器已静默，这里只弹一次最终原因，避免连续三条相同提示
    ElMessage.error(payError.value)
    // 向上抛出：changeChannel 依赖它回滚状态；openDialog 自行接住走「创建失败」空态
    throw e
  } finally {
    creating.value = false
  }
}

async function changeChannel(code) {
  if (!code || creating.value) return
  // 快照当前状态：切换失败（如支付宝关单未成功）时回滚，避免弹窗变成「创建失败」空态
  const prev = {
    channel: selectedChannel.value,
    payment: payment.value,
    html: alipayHtml.value,
    qr: qrDataUrl.value
  }
  selectedChannel.value = code
  payment.value = null
  payError.value = ''
  alipayHtml.value = ''
  qrDataUrl.value = ''
  stopAlipayPoll()
  try {
    await createPayment()
  } catch (e) {
    selectedChannel.value = prev.channel
    payment.value = prev.payment
    alipayHtml.value = prev.html
    qrDataUrl.value = prev.qr
    payError.value = ''
    if (prev.channel === 'ALIPAY' && prev.payment?.status === 'PENDING') startAlipayPoll()
  }
}

function reopenAlipay() {
  // 优先用支付链接直接导航：线上 CSP 为 form-action 'self'，跨域表单提交会被静默拦截，
  // 且 form.submit() 被拦截时不抛异常，无法感知失败，因此表单不能作为首选路径。
  const url = payment.value?.codeUrl
  if (url && /^https:\/\//i.test(url)) {
    window.location.href = url
    return
  }
  if (alipayHtml.value && submitAlipayForm(alipayHtml.value)) return
  ElMessageBox.alert(
    '支付宝付款链接未就绪。请关闭弹窗后重新点击「去支付」；若仍打不开，请在电脑浏览器访问本页完成支付。',
    '无法打开收银台',
    { type: 'warning' }
  )
}

/** 支付宝扫码支付轮询：每 3 秒查一次支付单状态（后端会顺带向支付宝主动查询补偿） */
function startAlipayPoll() {
  stopAlipayPoll()
  alipayPoll = setInterval(async () => {
    if (!payment.value || payment.value.status !== 'PENDING') {
      stopAlipayPoll()
      return
    }
    try {
      const res = await paymentGet(payment.value.payNo)
      const next = res.data || {}
      if (next.status && next.status !== 'PENDING') {
        payment.value = next
        stopAlipayPoll()
        if (next.status === 'SUCCESS') {
          clearInterval(timer)
          ElMessage.success('支付成功')
          emit('paid', next)
        }
      }
    } catch (e) {
      // 单次查询失败静默重试，不打断扫码流程
    }
  }, 3000)
}

function stopAlipayPoll() {
  if (alipayPoll) {
    clearInterval(alipayPoll)
    alipayPoll = null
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
  stopAlipayPoll()
  emit('update:modelValue', false)
}

function goOrders() {
  clearInterval(timer)
  stopAlipayPoll()
  emit('update:modelValue', false)
  router.push('/orders')
}

function goHome() {
  clearInterval(timer)
  stopAlipayPoll()
  emit('update:modelValue', false)
  router.push('/home')
}

async function openDialog() {
  payment.value = null
  payError.value = ''
  alipayHtml.value = ''
  qrDataUrl.value = ''
  stopAlipayPoll()
  await loadChannels()
  try {
    await createPayment()
  } catch (e) {
    // 最终失败原因已写入 payError 并弹一次提示，这里保留空态与「重新获取支付单」入口
  }
}

watch(
  () => props.modelValue,
  (val) => {
    if (val) {
      openDialog()
    } else {
      clearInterval(timer)
    }
  }
)

onMounted(() => {
  if (props.modelValue) openDialog()
})
</script>

<style scoped>
.pay-dialog {
  min-height: 320px;
}

/* 建支付单失败：空态 + 可点的重新获取入口（限流属于瞬时可恢复错误） */
.pay-failed {
  text-align: center;
}

.pay-failed-action {
  margin-top: -10px;
  padding-bottom: 12px;
}

.pay-channel {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  margin-bottom: 14px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.alipay-box {
  text-align: center;
  padding: 18px 8px 8px;
}

.alipay-title {
  margin: 0 0 6px;
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text-1);
}

.alipay-hint {
  margin: 0 0 18px;
  font-size: var(--fs-sm);
  line-height: 1.7;
  color: var(--text-2);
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

.alipay-qr {
  position: relative;
}

.alipay-badge {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  width: 34px;
  height: 34px;
  line-height: 34px;
  border-radius: 8px;
  background: var(--alipay-blue);
  color: #fff;
  font-size: 20px;
  font-weight: 700;
  text-align: center;
  box-shadow: 0 0 0 3px var(--bg-card);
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
