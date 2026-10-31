<template>
  <div class="merchant-promo">
    <!-- 页面说明 + 预览入口 -->
    <el-card shadow="never" class="head-card">
      <div class="head-row">
        <div>
          <h3 class="page-title">店铺宣传页</h3>
          <p class="page-desc">
            一页品牌宣传（-18℃ 冷链主线 + 品质承诺 + 品类导购），发到微信群 / 朋友圈为店铺引流。
            页尾的<b>进店按钮</b>和<b>二维码</b>由本页配置，保存后立即生效。
          </p>
        </div>
        <el-button type="primary" plain @click="openPreview">
          <el-icon style="margin-right: 4px"><View /></el-icon>预览宣传页
        </el-button>
      </div>
    </el-card>

    <el-alert
      v-if="unavailable"
      class="unavailable-tip"
      type="info"
      :closable="false"
      show-icon
      title="宣传页配置服务暂不可用"
      description="预览仍可打开默认宣传页；请稍后刷新重试。"
    />

    <!-- 进店链接 + 页尾二维码：两块短配置并排，避免各占一整行 -->
    <div class="promo-grid">
      <el-card shadow="never" class="block-card">
        <template #header><span class="block-title">进店链接</span></template>
        <el-form label-width="90px" @submit.prevent>
          <el-form-item label="链接地址">
            <el-input
              v-model="linkInput"
              placeholder="https://你的店铺地址 或 weixin:// 商城小程序链接"
              maxlength="500"
              clearable
            />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="savingLink" :disabled="unavailable" @click="saveLink">保存链接</el-button>
          </el-form-item>
        </el-form>
        <p class="meta link-hint">须以 http://、https:// 或 weixin:// 开头</p>
        <p class="meta" v-if="updatedAt">最近更新：{{ formatTime(updatedAt) }}</p>
      </el-card>

      <el-card shadow="never" class="block-card">
        <template #header><span class="block-title">页尾二维码</span></template>
        <div class="qr-row">
          <div class="qr-preview">
            <img v-if="qrUrl" :src="qrUrl" alt="宣传页页尾二维码" />
            <div v-else class="qr-empty">
              <p>暂未上传</p>
              <p class="meta">页尾显示"二维码待替换"占位</p>
            </div>
          </div>
          <div class="qr-ops">
            <el-upload
              :show-file-list="false"
              :http-request="uploadQr"
              :disabled="unavailable"
              accept="image/png,image/jpeg,image/webp"
            >
              <el-button type="primary" :loading="uploading" :disabled="unavailable">上传二维码</el-button>
            </el-upload>
            <el-button v-if="qrUrl" link type="danger" :disabled="unavailable" @click="onClearQr">清除二维码</el-button>
            <p class="meta">PNG / JPG / WebP，≤2MB；建议白底方形码、边长 ≥ 300px。</p>
          </div>
        </div>
      </el-card>
    </div>

    <!-- 页面图片：每店一版图文，替换默认素材 -->
    <el-card shadow="never" class="block-card">
      <template #header>
        <div class="img-head">
          <span class="block-title">页面图片</span>
          <span class="meta">不上传则使用平台默认素材；建议 ≥600×600 白底商品图，避免文字和水印</span>
        </div>
      </template>
      <!-- 首屏主视觉 -->
      <div class="slot-hero">
        <div class="slot-img is-hero">
          <img v-if="imgs.hero" :src="imgs.hero" alt="首屏主视觉" />
          <span v-else class="slot-default">默认：冷库冻品特写</span>
        </div>
        <div class="slot-ops">
          <b>{{ slotMeta.hero.label }}</b>
          <p class="meta">{{ slotMeta.hero.tip }}</p>
          <el-upload :show-file-list="false" :http-request="(o) => uploadImg('hero', o)" :disabled="unavailable" accept="image/png,image/jpeg,image/webp">
            <el-button size="small" type="primary" plain :loading="busySlot === 'hero'" :disabled="unavailable">
              {{ imgs.hero ? '更换主视觉' : '上传主视觉' }}
            </el-button>
          </el-upload>
          <el-button v-if="imgs.hero" size="small" link type="danger" :disabled="unavailable" @click="clearImg('hero')">恢复默认</el-button>
          <p class="meta up-req"><span class="req-badge">上传要求</span>JPG / PNG / WebP，单张 ≤2MB，建议 ≥600×600 白底商品图</p>
        </div>
      </div>
      <p class="meta up-req slot-grid-req"><span class="req-badge">上传要求</span>JPG / PNG / WebP，单张 ≤2MB，建议 ≥600×600 白底商品图（品类六格同此要求）</p>
      <!-- 品类六格 -->
      <div class="slot-grid">
        <div class="slot-cell" v-for="s in catSlots" :key="s.key">
          <div class="slot-img">
            <img v-if="imgs[s.key]" :src="imgs[s.key]" :alt="s.label" />
            <span v-else class="slot-default">默认</span>
          </div>
          <p class="slot-label">{{ s.label }}</p>
          <el-upload :show-file-list="false" :http-request="(o) => uploadImg(s.key, o)" :disabled="unavailable" accept="image/png,image/jpeg,image/webp">
            <el-button size="small" link type="primary" :loading="busySlot === s.key" :disabled="unavailable">
              {{ imgs[s.key] ? '更换' : '上传' }}
            </el-button>
          </el-upload>
          <el-button v-if="imgs[s.key]" size="small" link type="danger" :disabled="unavailable" @click="clearImg(s.key)">清除</el-button>
        </div>
      </div>
      <p class="meta">图片保存后立即生效：公开宣传页的首屏与品类层架将替换为您的商品图。</p>
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { View } from '@element-plus/icons-vue'
import { merchantPromoSettings, merchantPromoSaveLink, merchantPromoUploadQr, merchantPromoClearQr, merchantPromoUploadImg, merchantPromoClearImg } from '@/api/merchant'
import { formatTime } from '@/utils/formatTime'

const linkInput = ref('')
const savedLink = ref(null)
const qrUrl = ref(null)
const updatedAt = ref(null)
const merchantId = ref(null)
const imgs = ref({})
const busySlot = ref(null)
const savingLink = ref(false)
const uploading = ref(false)
const unavailable = ref(false)

/** 宣传页可自定义的图片位：hero 主视觉 + 品类层架六格 */
const slotMeta = {
  hero: { label: '首屏主视觉', tip: '全页第一眼，建议冷色调商品特写（如带霜冻品），≥600×600' }
}
const catSlots = [
  { key: 'cat-fruit', label: '时令水果' },
  { key: 'cat-egg', label: '肉禽蛋品' },
  { key: 'cat-veg', label: '蔬菜豆制品' },
  { key: 'cat-seafood', label: '海鲜水产' },
  { key: 'cat-dumpling', label: '冷冻面点' },
  { key: 'cat-milk', label: '乳品烘焙' }
]

async function load() {
  try {
    const res = await merchantPromoSettings()
    const s = res.data || {}
    savedLink.value = s.link || null
    linkInput.value = s.link || ''
    qrUrl.value = s.qr || null
    updatedAt.value = s.updatedAt || null
    merchantId.value = s.merchantId || null
    imgs.value = s.imgs || {}
    unavailable.value = false
  } catch (e) {
    unavailable.value = true
  }
}

async function uploadImg(slot, { file }) {
  if (file.size > 2 * 1024 * 1024) {
    ElMessage.warning('图片不能超过 2MB')
    return
  }
  busySlot.value = slot
  try {
    const res = await merchantPromoUploadImg(file, slot)
    imgs.value = (res.data || {}).imgs || {}
    ElMessage.success('图片已更新，宣传页立即生效')
  } catch (e) {
    unavailable.value = true
    ElMessage.warning('图片上传失败，请稍后重试')
  } finally {
    busySlot.value = null
  }
}

function clearImg(slot) {
  busySlot.value = slot
  merchantPromoClearImg(slot)
    .then((res) => {
      imgs.value = (res.data || {}).imgs || {}
      ElMessage.success('已恢复默认图')
    })
    .catch(() => {
      ElMessage.warning('恢复默认图失败，请稍后重试')
    })
    .finally(() => {
      busySlot.value = null
    })
}

async function saveLink() {
  const link = linkInput.value.trim()
  if (link && !/^(https?:\/\/|weixin:\/\/)/i.test(link)) {
    ElMessage.warning('进店链接须以 http://、https:// 或 weixin:// 开头')
    return
  }
  savingLink.value = true
  try {
    const res = await merchantPromoSaveLink(link)
    const s = res.data || {}
    savedLink.value = s.link || null
    qrUrl.value = s.qr || null
    updatedAt.value = s.updatedAt || null
    ElMessage.success('已保存，宣传页页尾立即生效')
  } catch (e) {
    unavailable.value = true
    ElMessage.warning('保存失败，请稍后重试')
  } finally {
    savingLink.value = false
  }
}

async function uploadQr({ file }) {
  if (file.size > 2 * 1024 * 1024) {
    ElMessage.warning('二维码图片不能超过 2MB')
    return
  }
  uploading.value = true
  try {
    const res = await merchantPromoUploadQr(file)
    const s = res.data || {}
    qrUrl.value = s.qr || null
    updatedAt.value = s.updatedAt || null
    ElMessage.success('二维码已更新，宣传页页尾立即生效')
  } catch (e) {
    unavailable.value = true
    ElMessage.warning('二维码上传失败，请稍后重试')
  } finally {
    uploading.value = false
  }
}

function onClearQr() {
  ElMessageBox.confirm('清除后宣传页页尾将恢复"二维码待替换"占位，确定清除？', '清除二维码', {
    type: 'warning', confirmButtonText: '清除', cancelButtonText: '取消'
  }).then(async () => {
    await merchantPromoClearQr()
    qrUrl.value = null
    ElMessage.success('已清除')
  }).catch((e) => {
    if (e !== 'cancel') ElMessage.warning('清除失败，请稍后重试')
  })
}

function openPreview() {
  // 带本店 shop 参数：多商家下每家店看自己的宣传页实例
  window.open(merchantId.value ? `/promo/?shop=${merchantId.value}` : '/promo/', '_blank')
}

onMounted(load)
</script>

<style scoped>
.head-card :deep(.el-card__body) { padding: 18px 20px; }
.unavailable-tip { margin-top: 14px; }
.head-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.page-title { margin: 0 0 6px; font-size: 17px; }
.page-desc { margin: 0; color: var(--el-text-color-secondary); font-size: 13px; line-height: 1.7; max-width: 640px; }
.block-card { margin-top: 14px; }
.promo-grid {
  margin-top: 14px;
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}
.promo-grid .block-card { margin-top: 0; }
.link-hint { margin-top: 0; }
.block-title { font-weight: 600; }
.meta { color: var(--el-text-color-secondary); font-size: 12px; margin: 6px 0 0; }
.qr-row { display: flex; gap: 24px; align-items: flex-start; }
.qr-preview {
  width: 160px; height: 160px; flex-shrink: 0;
  border: 1px dashed var(--el-border-color); border-radius: 6px;
  display: flex; align-items: center; justify-content: center; background: #fff;
  overflow: hidden;
}
.qr-preview img { width: 100%; height: 100%; object-fit: contain; }
.qr-empty { text-align: center; color: var(--el-text-color-secondary); font-size: 13px; }
.qr-ops { display: flex; flex-direction: column; align-items: flex-start; gap: 10px; padding-top: 4px; }

/* ===== 页面图片 ===== */
.img-head { display: flex; flex-direction: column; gap: 2px; }
.slot-hero { display: flex; gap: 16px; align-items: flex-start; }
.slot-img {
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  overflow: hidden;
  display: flex; align-items: center; justify-content: center;
  flex-shrink: 0;
}
.slot-img.is-hero { width: 180px; height: 180px; }
.slot-img.is-hero img { width: 100%; height: 100%; object-fit: cover; }
.slot-default { color: var(--el-text-color-secondary); font-size: 12px; padding: 8px; text-align: center; }
.slot-ops { display: flex; flex-direction: column; align-items: flex-start; gap: 8px; }
.slot-ops b { font-size: 14px; }
.slot-grid {
  margin-top: 16px;
  display: grid; grid-template-columns: repeat(6, 1fr); gap: 12px;
}
.slot-cell { display: flex; flex-direction: column; align-items: center; gap: 6px; }
.slot-cell .slot-img { width: 100%; aspect-ratio: 1; }
.slot-cell .slot-img img { width: 100%; height: 100%; object-fit: cover; }
.slot-label { margin: 0; font-size: 12px; color: var(--el-text-color-primary); }
.req-badge {
  display: inline-block;
  padding: 1px 7px;
  border-radius: 4px;
  background: #fff7ed;
  color: #c2410c;
  border: 1px solid #fed7aa;
  font-size: 11px;
  font-weight: 700;
  vertical-align: middle;
  margin-right: 6px;
}
.up-req { margin-top: 8px; line-height: 1.6; color: var(--el-text-color-secondary); }
.slot-grid-req { margin: 0 0 4px; }
@media (max-width: 900px) {
  .promo-grid { grid-template-columns: 1fr; }
  .slot-grid { grid-template-columns: repeat(3, 1fr); }
}
</style>
