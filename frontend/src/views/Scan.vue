<template>
  <div class="scan-page page-container">
    <el-breadcrumb separator="/" class="breadcrumb">
      <el-breadcrumb-item :to="{ path: '/' }">首页</el-breadcrumb-item>
      <el-breadcrumb-item>扫码购</el-breadcrumb-item>
    </el-breadcrumb>

    <!-- SEO：页面唯一 h1，视觉上隐藏 -->
    <h1 class="sr-only">扫码购</h1>

    <el-card class="custom-card scan-card">
      <template #header><span>扫码购</span></template>
      <div class="scan-row">
        <el-input
          v-model="code"
          placeholder="输入商品条码（11 位，69 开头）"
          maxlength="13"
          clearable
          @keyup.enter="doScan"
        />
        <el-button type="primary" :loading="scanning" @click="doScan">查询</el-button>
        <el-button v-if="canCamera" :loading="cameraOn" @click="toggleCamera">
          {{ cameraOn ? '关闭摄像头' : '开启摄像头扫码' }}
        </el-button>
      </div>
      <div class="scan-hint">
        演示：点「示例条码」自动填入商品条码；支持 BarcodeDetector 的浏览器可直接用摄像头扫包装条码。
      </div>
      <div class="scan-actions">
        <el-button size="small" text @click="fillDemo">示例条码</el-button>
      </div>
      <video v-show="cameraOn" ref="videoRef" class="scan-video" muted playsinline />
    </el-card>

    <el-card v-if="result" class="custom-card result-card">
      <div class="result-main">
        <LazyImg :src="result.mainImage" class="result-img" alt="" />
        <div class="result-info">
          <div class="result-name">{{ result.name }}</div>
          <div class="result-meta">
            <span class="result-price">¥{{ format(result.price) }}</span>
            <el-tag size="small" effect="plain" round>库存 {{ result.stock }} {{ result.unit }}</el-tag>
            <el-tag v-if="result.originPlace" size="small" effect="plain" round>{{ result.originPlace }}</el-tag>
            <el-tag v-if="result.shelfLifeDays" size="small" effect="plain" round>保质期 {{ result.shelfLifeDays }} 天</el-tag>
          </div>
          <div class="result-barcode">条码 {{ result.barcode }}</div>
          <div class="result-actions">
            <el-button type="primary" :disabled="!userStore.isLoggedIn" @click="addToCart">加入购物车</el-button>
            <el-button @click="$router.push(`/product/${result.id}`)">查看详情</el-button>
          </div>
          <div v-if="!userStore.isLoggedIn" class="login-tip">登录后可一键加购</div>
        </div>
      </div>
    </el-card>
    <el-empty v-else-if="searched && !scanning" :description="emptyText" />
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute } from 'vue-router'
import { productScan } from '@/api/product'
import { cartAdd } from '@/api/cart'
import { useUserStore } from '@/stores/user'
import { makeBarcode } from '@/utils/barcode'
import LazyImg from '@/components/LazyImg.vue'

const route = useRoute()
const userStore = useUserStore()
const code = ref('')
const scanning = ref(false)
const searched = ref(false)
const emptyText = ref('输入条码查询商品')
const result = ref(null)

const canCamera = typeof window !== 'undefined' && 'BarcodeDetector' in window
const cameraOn = ref(false)
const videoRef = ref(null)
let stream = null
let detectTimer = null

// /scan 参数化：?barcode= 让扫码链接可分享/可印在包装上，落地即查
onMounted(() => {
  const b = String(route.query.barcode || '').replace(/\D/g, '').slice(0, 13)
  if (b) {
    code.value = b
    doScan()
  }
})

function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

async function doScan() {
  const c = code.value.trim()
  if (!c) {
    ElMessage.warning('请输入商品条码')
    return
  }
  scanning.value = true
  searched.value = true
  try {
    const res = await productScan(c)
    result.value = res.data || null
    emptyText.value = '未找到该商品'
  } catch (e) {
    result.value = null
    emptyText.value = e?.message || '未找到该商品'
  } finally {
    scanning.value = false
  }
}

function fillDemo() {
  code.value = makeBarcode(3)
}

async function addToCart() {
  try {
    await cartAdd({ productId: result.value.id, quantity: 1 })
    ElMessage.success(`已加入购物车：${result.value.name}`)
  } catch (e) {
    // 请求层已提示
  }
}

async function toggleCamera() {
  if (cameraOn.value) {
    stopCamera()
    return
  }
  try {
    stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } })
    videoRef.value.srcObject = stream
    await videoRef.value.play()
    cameraOn.value = true
    const detector = new window.BarcodeDetector()
    detectTimer = setInterval(async () => {
      try {
        const codes = await detector.detect(videoRef.value)
        if (codes && codes.length) {
          code.value = String(codes[0].rawValue || '').replace(/\D/g, '').slice(0, 13)
          stopCamera()
          doScan()
        }
      } catch (e) {
        // 单帧识别失败忽略
      }
    }, 400)
  } catch (e) {
    ElMessage.warning('摄像头不可用，请手动输入条码')
    stopCamera()
  }
}

function stopCamera() {
  cameraOn.value = false
  if (detectTimer) {
    clearInterval(detectTimer)
    detectTimer = null
  }
  if (stream) {
    stream.getTracks().forEach((t) => t.stop())
    stream = null
  }
}

onBeforeUnmount(stopCamera)
</script>

<style scoped>
.breadcrumb {
  margin-bottom: 16px;
}
.scan-card {
  margin-bottom: 16px;
}
.scan-row {
  display: flex;
  gap: 10px;
  align-items: center;
}
.scan-hint {
  font-size: 12px;
  color: var(--text-3);
  margin-top: 10px;
  line-height: 1.6;
}
.scan-actions {
  margin-top: 6px;
}
.scan-video {
  width: 100%;
  max-width: 420px;
  margin-top: 12px;
  border-radius: 10px;
  background: #000;
}
.result-main {
  display: flex;
  gap: 18px;
}
.result-img {
  width: 140px;
  height: 140px;
  border-radius: 10px;
  object-fit: cover;
  background: var(--bg-subtle);
}
.result-info {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.result-name {
  font-size: 17px;
  font-weight: 600;
}
.result-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.result-price {
  font-size: 20px;
  font-weight: 700;
  color: var(--brand-price);
}
.result-barcode {
  font-size: 12px;
  color: var(--text-3);
}
.result-actions {
  margin-top: 6px;
  display: flex;
  gap: 10px;
}
.login-tip {
  font-size: 12px;
  color: var(--text-3);
}
</style>
