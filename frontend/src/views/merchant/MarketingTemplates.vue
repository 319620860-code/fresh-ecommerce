<template>
  <div class="mt-page">
    <header class="mt-head">
      <div>
        <p>选择版式 → 绑定商品 → 一键出图。图片符合平台视觉规范，可直接用于社群分享与活动投放。</p>
      </div>
    </header>

    <!-- 模板选择（扁平网格 + 分页：11 套模板不再纵向堆三个分组，避免长页面下拉） -->
    <section class="mt-group">
      <h3 class="mt-group-title">
        模板库
        <span class="muted">{{ templates.length }} 套 · 当前第 {{ tplPage }} / {{ tplTotalPages }} 页</span>
      </h3>
      <div class="mt-templates">
        <div
          v-for="t in pagedTemplates"
          :key="t.key"
          class="mt-tpl-card"
          :class="{ active: activeTemplate === t.key, seasonal: seasonalKey === t.key }"
          @click="selectTemplate(t)"
        >
          <span v-if="seasonalKey === t.key" class="mt-seasonal-badge">当季推荐</span>
          <span class="mt-tpl-group">{{ t.group }}</span>
          <canvas :ref="(el) => setMiniRef(el, t.key)" class="mt-tpl-canvas" width="150" height="200" />
          <div class="mt-tpl-info">
            <span class="mt-tpl-name">{{ t.name }}</span>
            <span class="mt-tpl-desc">{{ t.desc }}</span>
          </div>
        </div>
      </div>
      <el-pagination
        v-model:current-page="tplPage"
        :page-size="TPL_PAGE_SIZE"
        :total="templates.length"
        layout="prev, pager, next"
        class="mt-tpl-pager"
        @current-change="onTplPageChange"
      />
    </section>

    <div class="mt-body">
      <!-- 预览 -->
      <section class="mt-preview">
        <canvas ref="previewEl" class="mt-canvas" :width="POSTER_W" :height="POSTER_H" />
        <div class="mt-preview-ops">
          <el-button type="primary" :loading="downloading" @click="download">下载海报 PNG</el-button>
          <span class="muted">尺寸 {{ POSTER_W }}×{{ POSTER_H }}（3:4）</span>
        </div>
      </section>

      <!-- 绑定表单（多列紧凑，缩短整页高度） -->
      <section class="mt-form">
        <el-form label-position="top" @submit.prevent>
          <el-form-item label="选择商品">
            <el-select
              v-model="selectedProductId"
              filterable
              placeholder="选择要生成海报的商品"
              style="width: 100%"
              @change="onProductChange"
            >
              <el-option
                v-for="p in products"
                :key="p.id"
                :label="`${p.name}（¥${p.price}）`"
                :value="p.id"
              />
            </el-select>
          </el-form-item>
          <el-divider content-position="left">文案槽位</el-divider>
          <el-row :gutter="12">
            <el-col :span="8">
              <el-form-item label="角标文字">
                <el-input v-model="options.badge" maxlength="10" show-word-limit @input="scheduleDraw" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="副标语">
                <el-input v-model="options.slogan" maxlength="20" show-word-limit @input="scheduleDraw" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="行动按钮">
                <el-input v-model="options.cta" maxlength="8" show-word-limit @input="scheduleDraw" />
              </el-form-item>
            </el-col>
          </el-row>
          <el-divider content-position="left">商品信息（可临时修改，仅影响海报）</el-divider>
          <el-row :gutter="12">
            <el-col :span="12">
              <el-form-item label="商品名称">
                <el-input v-model="product.name" maxlength="30" @input="scheduleDraw" />
              </el-form-item>
            </el-col>
            <el-col :span="6">
              <el-form-item label="售价">
                <el-input-number v-model="product.price" :min="0" :precision="2" :step="1" style="width: 100%" @change="scheduleDraw" />
              </el-form-item>
            </el-col>
            <el-col :span="6">
              <el-form-item label="原价（划线价）">
                <el-input-number v-model="product.originalPrice" :min="0" :precision="2" :step="1" style="width: 100%" @change="scheduleDraw" />
              </el-form-item>
            </el-col>
          </el-row>
          <el-row :gutter="12">
            <el-col :span="8">
              <el-form-item label="计价单位">
                <el-input v-model="product.unit" maxlength="4" @input="scheduleDraw" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="店铺名称">
                <el-input v-model="product.shopName" maxlength="12" @input="scheduleDraw" />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="二维码跳转链接">
                <el-input
                  v-model="qrUrl"
                  placeholder="留空则不显示"
                  clearable
                  @input="onQrUrlChange"
                  @clear="clearQr"
                />
              </el-form-item>
            </el-col>
          </el-row>
          <p class="mt-tip">海报将叠加二维码，扫码直达链接；可在链接后追加渠道参数（如 ?ch=seckill）区分投放来源。未选择商品时，海报自动绑定示例数据。</p>
        </el-form>
      </section>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, nextTick } from 'vue'
import { ElMessage } from 'element-plus'
import QRCode from 'qrcode'
import { merchantProducts } from '@/api/merchant'
import { isImageRef } from '@/utils/productImage'
import { loadImage } from '@/utils/imageProcess'
import { QR_DARK, QR_LIGHT } from '@/utils/brandPalette'
import { humanError } from '@/utils/error'
import {
  TEMPLATES,
  TEMPLATE_GROUPS,
  POSTER_W,
  POSTER_H,
  renderPoster,
  posterToBlob
} from '@/utils/marketingTemplates'

const templates = TEMPLATES
const POSTER_W_REF = POSTER_W
const POSTER_H_REF = POSTER_H

/** 月份 → 节气模板（按当前自然月自动命中，跨月自动更新） */
const SEASON_MAP = {
  3: 'spring',
  4: 'spring',
  5: 'spring',
  6: 'summer',
  7: 'summer',
  8: 'summer',
  9: 'autumn',
  10: 'autumn',
  11: 'autumn',
  12: 'winter',
  1: 'winter',
  2: 'winter'
}

/** 当前当季推荐的节气模板 key */
const seasonalKey = computed(() => SEASON_MAP[new Date().getMonth() + 1] || 'spring')

/** 扁平模板列表：营销 → 节气（当季置顶）→ 品类；分组名以卡片角标展示，不再纵向堆三个分区 */
const flatTemplates = computed(() => {
  const list = []
  TEMPLATE_GROUPS.forEach((g) => {
    const group = templates.filter((t) => t.group === g)
    if (g === '节气系列') {
      group.sort((a, b) => {
        const as = a.key === seasonalKey.value ? 0 : 1
        const bs = b.key === seasonalKey.value ? 0 : 1
        return as - bs
      })
    }
    list.push(...group)
  })
  return list
})

const TPL_PAGE_SIZE = 4
const tplPage = ref(1)
const tplTotalPages = computed(() => Math.max(1, Math.ceil(flatTemplates.value.length / TPL_PAGE_SIZE)))
const pagedTemplates = computed(() => {
  const start = (tplPage.value - 1) * TPL_PAGE_SIZE
  return flatTemplates.value.slice(start, start + TPL_PAGE_SIZE)
})
/** 翻页后重绘缩略图（canvas ref 随页面切换重新挂载） */
function onTplPageChange() {
  nextTick(drawMiniPreviews)
}

const previewEl = ref(null)
const miniRefs = {}
const products = ref([])
const selectedProductId = ref(null)
const activeTemplate = ref('seckill')
const downloading = ref(false)

const product = reactive({
  name: '',
  price: 0,
  originalPrice: null,
  unit: '份',
  shopName: '本店好物'
})
const options = reactive({
  badge: '',
  slogan: '',
  cta: ''
})

/** 当前绑定的商品图（无图时为 null，渲染器绘制占位图形） */
let productImg = null

/* ---------- 带参二维码 ---------- */
const qrUrl = ref('')
let qrImg = null
let qrTimer = 0

/** 二维码输入防抖：停止输入 500ms 后重新生成 */
function onQrUrlChange() {
  clearTimeout(qrTimer)
  qrTimer = setTimeout(renderQr, 500)
}

async function renderQr() {
  const url = qrUrl.value.trim()
  if (!url) {
    qrImg = null
    scheduleDraw()
    return
  }
  try {
    const dataUrl = await QRCode.toDataURL(url, {
      width: 200,
      margin: 0,
      errorCorrectionLevel: 'M',
      color: { dark: QR_DARK, light: QR_LIGHT }
    })
    qrImg = await loadImage(dataUrl)
  } catch {
    qrImg = null
    ElMessage.warning('二维码生成失败，请检查跳转链接格式')
  }
  scheduleDraw()
}

function clearQr() {
  clearTimeout(qrTimer)
  qrUrl.value = ''
  qrImg = null
  scheduleDraw()
}

function setMiniRef(el, key) {
  if (el) miniRefs[key] = el
}

/* ---------- 渲染 ---------- */
let rafId = 0
function scheduleDraw() {
  if (rafId) return
  rafId = requestAnimationFrame(() => {
    rafId = 0
    drawPreview()
  })
}

function drawPreview() {
  const canvas = previewEl.value
  if (!canvas) return
  const ctx = canvas.getContext('2d')
  renderPoster(ctx, activeTemplate.value, product, productImg, { ...options, qr: qrImg ? { img: qrImg } : null })
}

/** 模板卡片缩略图：用示例数据渲染小图 */
function drawMiniPreviews() {
  const sample = {
    name: '山东烟台红富士苹果 5斤装',
    price: 29.9,
    originalPrice: 49.9,
    unit: '份',
    shopName: '本店好物'
  }
  templates.forEach((t) => {
    const canvas = miniRefs[t.key]
    if (!canvas) return
    const ctx = canvas.getContext('2d')
    // 先渲染到全尺寸离屏，再缩放绘制，保证缩略图与成品一致
    const off = document.createElement('canvas')
    off.width = POSTER_W_REF
    off.height = POSTER_H_REF
    renderPoster(off.getContext('2d'), t.key, sample, null, t.defaults)
    ctx.clearRect(0, 0, canvas.width, canvas.height)
    ctx.drawImage(off, 0, 0, canvas.width, canvas.height)
  })
}

/* ---------- 交互 ---------- */
function selectTemplate(t) {
  activeTemplate.value = t.key
  Object.assign(options, t.defaults)
  scheduleDraw()
}

async function onProductChange(id) {
  const p = products.value.find((x) => x.id === id)
  if (!p) return
  product.name = p.name || ''
  product.price = p.price ?? 0
  product.originalPrice = p.originalPrice ?? null
  product.unit = p.unit || '份'
  productImg = null
  if (isImageRef(p.mainImage)) {
    try {
      productImg = await loadImage(p.mainImage)
    } catch {
      ElMessage.warning('商品图加载失败，海报将使用占位图')
    }
  }
  scheduleDraw()
}

async function download() {
  const canvas = previewEl.value
  if (!canvas) return
  downloading.value = true
  try {
    const blob = await posterToBlob(canvas)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `海报-${activeTemplate.value}-${product.name || '商品'}.png`
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
    ElMessage.success('海报已下载')
  } catch (e) {
    ElMessage.error(humanError(e, '下载失败，请稍后重试'))
  } finally {
    downloading.value = false
  }
}

onMounted(async () => {
  try {
    const res = await merchantProducts({ page: 1, size: 100 })
    products.value = res.data.records || []
  } catch {
    ElMessage.error('商品列表加载失败')
  }
  // 默认填充第一个模板的文案槽位
  const tpl = templates.find((t) => t.key === activeTemplate.value)
  if (tpl) Object.assign(options, tpl.defaults)
  await nextTick()
  drawMiniPreviews()
  drawPreview()
})
</script>

<style scoped>
.mt-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.mt-head h2 {
  font-size: var(--fs-xl);
  margin: 0 0 4px;
}
.mt-head p {
  margin: 0;
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.mt-templates {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(132px, 1fr));
  gap: 12px;
}
.mt-group {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.mt-group-title {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 4px 0 0;
  font-size: var(--fs-md);
  color: var(--text-1);
}
.mt-group-title .muted {
  font-size: var(--fs-xs);
  font-weight: 400;
}
.mt-tpl-card {
  position: relative;
  background: var(--bg-card);
  border: 2px solid var(--border-2);
  border-radius: var(--radius-md, 10px);
  overflow: hidden;
  cursor: pointer;
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast);
}
.mt-tpl-card.seasonal {
  border-color: var(--brand-accent);
}
.mt-seasonal-badge {
  position: absolute;
  top: 8px;
  left: 8px;
  z-index: 1;
  background: var(--brand-accent);
  color: var(--brand-accent-text);
  font-size: var(--fs-xs);
  font-weight: 700;
  border-radius: 4px;
  padding: 2px 8px;
}
.mt-tpl-card:hover {
  border-color: var(--el-color-primary-light-3);
}
.mt-tpl-card.active {
  border-color: var(--brand-green);
  box-shadow: var(--shadow-sm);
}
.mt-tpl-canvas {
  display: block;
  width: 100%;
  height: auto;
  aspect-ratio: 3 / 4;
  background: var(--bg-hover);
}
.mt-tpl-group {
  position: absolute;
  top: 8px;
  right: 8px;
  z-index: 1;
  background: rgba(22, 101, 60, 0.82);
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  border-radius: 4px;
  padding: 2px 7px;
}
.mt-tpl-pager {
  justify-content: flex-end;
  margin-top: 2px;
}
.mt-tpl-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 12px;
}
.mt-tpl-name {
  font-weight: 600;
  font-size: var(--fs-sm);
}
.mt-tpl-desc {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.mt-body {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: 16px;
  align-items: start;
}
.mt-preview {
  background: var(--bg-card);
  border: 1px solid var(--border-2);
  border-radius: var(--radius-md, 10px);
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.mt-canvas {
  display: block;
  width: auto;
  max-width: 100%;
  /* 限高：3:4 海报在 380px 栏宽下自然高约 507px，压到 340px 左右避免整页被撑长 */
  max-height: 340px;
  margin: 0 auto;
  border-radius: var(--radius-sm);
  box-shadow: var(--shadow-sm);
}
.mt-preview-ops {
  display: flex;
  align-items: center;
  gap: 12px;
}
.mt-preview-ops .muted {
  font-size: var(--fs-xs);
}
.mt-form {
  background: var(--bg-card);
  border: 1px solid var(--border-2);
  border-radius: var(--radius-md, 10px);
  padding: 14px 18px;
}
/* 紧凑表单：收敛表单项间距，缩短整页高度 */
.mt-form :deep(.el-form-item) {
  margin-bottom: 10px;
}
.mt-form :deep(.el-form-item__label) {
  padding-bottom: 4px !important;
  line-height: 1.3;
}
.mt-form :deep(.el-divider) {
  margin: 10px 0;
}
.mt-tip {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 8px 0 0;
}

@media (max-width: 900px) {
  .mt-templates {
    grid-template-columns: repeat(auto-fill, minmax(120px, 1fr));
  }
  .mt-body {
    grid-template-columns: 1fr;
  }
}
</style>
