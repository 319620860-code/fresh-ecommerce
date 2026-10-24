<template>
  <el-dialog
    :model-value="modelValue"
    title="商品图片编辑器"
    :width="dialogWidth"
    :close-on-click-modal="false"
    @closed="onClosed"
  >
    <div v-if="!imgReady && !loadError" class="ie-loading">图片加载中…</div>
    <div v-else-if="loadError" class="ie-error">{{ loadError }}</div>
    <div v-else class="ie-wrap">
      <!-- 左：画布（裁剪 + 实时预览） -->
      <div class="ie-canvas-col">
        <div
          ref="stageEl"
          class="ie-stage"
          @pointerdown="onDragStart"
          @pointermove="onDragMove"
          @pointerup="onDragEnd"
          @pointerleave="onDragEnd"
          @wheel.prevent="onWheel"
        >
          <canvas ref="canvasEl" class="ie-canvas" />
          <div class="ie-grid" />
          <span v-if="showOriginal" class="ie-badge">原图</span>
          <span v-if="activePresetLabel" class="ie-preset-badge">{{ activePresetLabel }}</span>
        </div>
        <div class="ie-zoom">
          <span class="muted">缩放</span>
          <el-slider v-model="cropScale" :min="1" :max="3" :step="0.01" @input="scheduleDraw" />
          <span class="muted tabular-nums">{{ Math.round(cropScale * 100) }}%</span>
        </div>
        <p class="ie-hint">拖动调整位置 · 滚轮 / 滑块缩放 · 导出 800×800 方图</p>
      </div>

      <!-- 右：调整面板 -->
      <div class="ie-panel">
        <div class="ie-block">
          <div class="ie-label">生鲜预设</div>
          <div class="ie-presets">
            <button
              v-for="p in presets"
              :key="p.key"
              type="button"
              class="ie-preset"
              :class="{ active: activePreset === p.key }"
              @click="applyPreset(p)"
            >
              <span class="dot" :style="{ background: p.color }" />{{ p.label }}
            </button>
          </div>
        </div>
        <div class="ie-block">
          <div class="ie-label">精细调整</div>
          <div v-for="s in sliders" :key="s.key" class="ie-row">
            <span class="ie-row-label">{{ s.label }}</span>
            <el-slider v-model="adj[s.key]" :min="s.min" :max="s.max" :step="1" @input="onAdjInput" />
            <span class="ie-val tabular-nums">{{ adj[s.key] > 0 ? '+' : '' }}{{ adj[s.key] }}</span>
          </div>
          <p class="ie-tip">白底净化：清理灰白 / 泛白背景，推向纯白，契合平台白底主图规范</p>
        </div>
        <div class="ie-block">
          <div class="ie-label">画布底色</div>
          <div class="ie-seg">
            <button
              v-for="m in bgModes"
              :key="m.key"
              type="button"
              class="ie-seg-btn"
              :class="{ active: adj.bg === m.key }"
              @click="adj.bg = m.key; scheduleDraw()"
            >
              {{ m.label }}
            </button>
          </div>
        </div>
        <div class="ie-block">
          <div class="ie-label">AI 抠图</div>
          <div class="ie-removebg">
            <el-switch v-model="adj.removeBg" @change="onRemoveBgChange" />
            <span class="ie-removebg-text">{{ adj.removeBg ? '已开启·去背景' : '关闭' }}</span>
          </div>
          <div v-if="adj.removeBg" class="ie-row">
            <span class="ie-row-label">容差</span>
            <el-slider v-model="adj.removeBgTolerance" :min="8" :max="80" :step="1" @input="scheduleDraw" />
            <span class="ie-val tabular-nums">{{ adj.removeBgTolerance }}</span>
          </div>
          <p class="ie-tip">
            本地智能抠图：自动去除纯色 / 浅色背景，保留商品主体（需画布底色设为「透明」导出 PNG）。
            复杂背景请使用服务端分割模型。
          </p>
        </div>
        <div class="ie-block">
          <div class="ie-label">导出格式</div>
          <div class="ie-seg">
            <button
              v-for="f in exportFormats"
              :key="f.key"
              type="button"
              class="ie-seg-btn"
              :class="{ active: exportFormat === f.key }"
              @click="exportFormat = f.key"
            >
              {{ f.label }}
            </button>
          </div>
          <p class="ie-tip">PNG 保留透明通道（透明底时）；WebP 体积更小，适合商品图</p>
        </div>
        <div class="ie-block ie-actions">
          <el-button
            size="small"
            :type="showOriginal ? 'warning' : 'default'"
            @mousedown="showOriginal = true"
            @mouseup="showOriginal = false"
            @mouseleave="showOriginal = false"
            @touchstart.prevent="showOriginal = true"
            @touchend="showOriginal = false"
          >
            按住对比原图
          </el-button>
          <el-button size="small" @click="resetAll">重置</el-button>
        </div>
        <p v-if="natural.w" class="ie-meta">
          原图 {{ natural.w }}×{{ natural.h }} · {{ formatBytes(fileSize) }}
        </p>
      </div>
    </div>

    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="saving" @click="confirm">确认使用</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { ref, reactive, watch, computed, onBeforeUnmount, nextTick } from 'vue'
import {
  STAGE,
  ADJ_PRESETS,
  ADJ_SLIDERS,
  BG_MODES,
  DEFAULT_ADJUSTMENTS,
  loadImage,
  computeCropRect,
  drawScene,
  renderToBlob,
  formatBytes
} from '@/utils/imageProcess'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  /** 待编辑的 File 对象 */
  file: { type: File, default: null },
  /** 复用参数：{ adjustments, crop }，二次编辑时回显 */
  initial: { type: Object, default: null }
})
const emit = defineEmits(['update:modelValue', 'confirm', 'closed'])

const presets = ADJ_PRESETS
const sliders = ADJ_SLIDERS
const bgModes = BG_MODES

/** 导出格式：webp 体积小（默认）| png 无损且保留透明通道 */
const exportFormat = ref('webp')
const exportFormats = [
  { key: 'webp', label: 'WebP（小体积）' },
  { key: 'png', label: 'PNG（无损/透明）' }
]

/** 对话框宽度：窄屏自适应，保证编辑器在小屏可用 */
const isNarrow = ref(false)
const dialogWidth = computed(() => (isNarrow.value ? '94vw' : '780px'))
function syncNarrow() {
  isNarrow.value = window.innerWidth < 760
}

const stageEl = ref(null)
const canvasEl = ref(null)
const imgReady = ref(false)
const loadError = ref('')
const saving = ref(false)
const showOriginal = ref(false)
const activePreset = ref('origin')
const fileSize = ref(0)

const adj = reactive({ ...DEFAULT_ADJUSTMENTS })
const cropScale = ref(1)
const cropPos = reactive({ x: 0, y: 0 })
const natural = reactive({ w: 0, h: 0 })

/** 非响应式：已加载图片与对象 URL */
let img = null
let objectUrl = ''

/* ---------- 文件加载 ---------- */
watch(
  () => [props.modelValue, props.file],
  async ([visible]) => {
    if (!visible || !props.file) return
    imgReady.value = false
    loadError.value = ''
    try {
      img = await loadImage(props.file)
      natural.w = img.naturalWidth
      natural.h = img.naturalHeight
      fileSize.value = props.file.size
      // 回显复用参数或重置
      if (props.initial) {
        Object.assign(adj, { ...DEFAULT_ADJUSTMENTS, ...props.initial.adjustments })
        cropScale.value = props.initial.crop?.scale ?? 1
        cropPos.x = props.initial.crop?.x ?? 0
        cropPos.y = props.initial.crop?.y ?? 0
      } else {
        resetAll()
      }
      syncPresetBadge()
      imgReady.value = true
      await nextTick()
      drawPreview()
    } catch (e) {
      loadError.value = e.message || '图片加载失败'
    }
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  if (objectUrl) URL.revokeObjectURL(objectUrl)
  window.removeEventListener('resize', syncNarrow)
})
syncNarrow()

/* ---------- 预览绘制（rAF 合并，滑杆连续输入不卡顿） ---------- */
let rafId = 0
function scheduleDraw() {
  if (rafId) return
  rafId = requestAnimationFrame(() => {
    rafId = 0
    drawPreview()
  })
}

function drawPreview() {
  const canvas = canvasEl.value
  if (!canvas || !img) return
  const dpr = Math.min(2, window.devicePixelRatio || 1)
  const size = STAGE
  if (canvas.width !== size * dpr) {
    canvas.width = size * dpr
    canvas.height = size * dpr
  }
  const ctx = canvas.getContext('2d')
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  const rect = computeCropRect(natural.w, natural.h, {
    scale: cropScale.value,
    x: cropPos.x,
    y: cropPos.y
  })
  drawScene(ctx, img, rect, size, showOriginal.value ? null : adj)
}

watch(showOriginal, scheduleDraw)

/* ---------- 裁剪交互 ---------- */
let dragging = false
let dragStart = { x: 0, y: 0, px: 0, py: 0 }

function onDragStart(e) {
  dragging = true
  dragStart = { x: e.clientX, y: e.clientY, px: cropPos.x, py: cropPos.y }
}
function onDragMove(e) {
  if (!dragging) return
  // 画布在小屏上可能被缩小显示，换算回舞台逻辑像素，保证拖拽手感一致
  const canvas = canvasEl.value
  const ds = canvas && canvas.clientWidth ? canvas.clientWidth / STAGE : 1
  cropPos.x = dragStart.px + (e.clientX - dragStart.x) / ds
  cropPos.y = dragStart.py + (e.clientY - dragStart.y) / ds
  clampAndDraw()
}
function onDragEnd() {
  dragging = false
}
function onWheel(e) {
  const next = cropScale.value * (e.deltaY < 0 ? 1.06 : 0.94)
  cropScale.value = Math.min(3, Math.max(1, Number(next.toFixed(2))))
  clampAndDraw()
}

/** 限制平移范围：图片始终覆盖视口，不露白边 */
function clampAndDraw() {
  const base = Math.max(STAGE / natural.w, STAGE / natural.h)
  const s = base * cropScale.value
  const maxX = Math.max(0, (natural.w * s - STAGE) / 2)
  const maxY = Math.max(0, (natural.h * s - STAGE) / 2)
  cropPos.x = Math.min(maxX, Math.max(-maxX, cropPos.x))
  cropPos.y = Math.min(maxY, Math.max(-maxY, cropPos.y))
  scheduleDraw()
}

/* ---------- 调整 ---------- */
function onAdjInput() {
  syncPresetBadge()
  scheduleDraw()
}

function applyPreset(p) {
  Object.assign(adj, p.adj)
  activePreset.value = p.key
  scheduleDraw()
}

/** 当前参数与某预设完全一致时高亮该预设 */
function syncPresetBadge() {
  const hit = presets.find((p) =>
    ADJ_SLIDERS.every((s) => p.adj[s.key] === adj[s.key])
  )
  activePreset.value = hit ? hit.key : 'custom'
}

const activePresetLabel = computed(() => {
  if (activePreset.value === 'custom') return '自定义'
  return presets.find((p) => p.key === activePreset.value)?.label || ''
})

function resetAll() {
  Object.assign(adj, DEFAULT_ADJUSTMENTS)
  cropScale.value = 1
  cropPos.x = 0
  cropPos.y = 0
  activePreset.value = 'origin'
  exportFormat.value = 'webp'
  scheduleDraw()
}

/** 开启抠图时自动切透明底（否则看不到去底效果） */
function onRemoveBgChange(v) {
  if (v && adj.bg !== 'transparent') {
    adj.bg = 'transparent'
    exportFormat.value = 'png'
  }
  scheduleDraw()
}

/* ---------- 确认 / 关闭 ---------- */
async function confirm() {
  if (!img) return
  saving.value = true
  try {
    const blob = await renderToBlob(
      img,
      { scale: cropScale.value, x: cropPos.x, y: cropPos.y },
      adj,
      undefined,
      undefined,
      exportFormat.value
    )
    emit('confirm', {
      blob,
      adjustments: { ...adj },
      crop: { scale: cropScale.value, x: cropPos.x, y: cropPos.y }
    })
  } finally {
    saving.value = false
  }
}

function close() {
  emit('update:modelValue', false)
}

function onClosed() {
  if (rafId) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
  emit('closed')
}
</script>

<style scoped>
.ie-loading,
.ie-error {
  padding: 60px 0;
  text-align: center;
  color: var(--text-3);
}
.ie-error {
  color: var(--brand-price);
}
.ie-wrap {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: 20px;
}
.ie-canvas-col {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.ie-stage {
  position: relative;
  width: min(340px, 100%);
  aspect-ratio: 1 / 1;
  border-radius: 10px;
  overflow: hidden;
  /* 棋盘格：透明底色模式下可见透明区域（纯白/浅灰填充时被遮盖） */
  background-color: var(--bg-card);
  background-image:
    linear-gradient(45deg, var(--border-2) 25%, transparent 25%, transparent 75%, var(--border-2) 75%),
    linear-gradient(45deg, var(--border-2) 25%, transparent 25%, transparent 75%, var(--border-2) 75%);
  background-size: 16px 16px;
  background-position: 0 0, 8px 8px;
  border: 1px solid var(--border-1);
  cursor: grab;
  touch-action: none;
}
.ie-stage:active {
  cursor: grabbing;
}
.ie-canvas {
  display: block;
  width: 100%;
  height: 100%;
}
.ie-grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background:
    linear-gradient(to right, transparent 33.3%, var(--overlay-strong) 33.3%, var(--overlay-strong) calc(33.3% + 1px), transparent calc(33.3% + 1px)),
    linear-gradient(to right, transparent 66.6%, var(--overlay-strong) 66.6%, var(--overlay-strong) calc(66.6% + 1px), transparent calc(66.6% + 1px)),
    linear-gradient(to bottom, transparent 33.3%, var(--overlay-strong) 33.3%, var(--overlay-strong) calc(33.3% + 1px), transparent calc(33.3% + 1px)),
    linear-gradient(to bottom, transparent 66.6%, var(--overlay-strong) 66.6%, var(--overlay-strong) calc(66.6% + 1px), transparent calc(66.6% + 1px));
}
.ie-badge,
.ie-preset-badge {
  position: absolute;
  top: 8px;
  font-size: var(--fs-xs);
  font-weight: 600;
  border-radius: 4px;
  padding: 2px 8px;
  pointer-events: none;
}
.ie-badge {
  left: 8px;
  background: rgba(31, 42, 36, 0.75);
  color: #fff;
}
.ie-preset-badge {
  right: 8px;
  background: rgba(13, 128, 54, 0.85);
  color: #fff;
}
.ie-zoom {
  display: flex;
  align-items: center;
  gap: 10px;
}
.ie-zoom .el-slider {
  flex: 1;
}
.ie-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 0;
}
.ie-panel {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.ie-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ie-label {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-2);
}
.ie-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.ie-preset {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border: 1px solid var(--border-1);
  background: var(--bg-card);
  border-radius: 999px;
  padding: 5px 12px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  cursor: pointer;
  transition: all var(--transition-base, 0.2s);
}
.ie-preset .dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.ie-preset:hover {
  border-color: var(--brand-green);
  color: var(--brand-green);
}
.ie-preset.active {
  border-color: var(--brand-green);
  background: var(--bg-hover);
  color: var(--brand-green);
  font-weight: 600;
}
.ie-row {
  display: grid;
  grid-template-columns: 44px 1fr 36px;
  align-items: center;
  gap: 8px;
}
.ie-row-label {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.ie-val {
  font-size: var(--fs-xs);
  color: var(--text-3);
  text-align: right;
}
.ie-actions {
  flex-direction: row;
  gap: 8px;
}
.ie-tip {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 0;
  line-height: 1.5;
}
.ie-seg {
  display: flex;
  border: 1px solid var(--border-1);
  border-radius: var(--radius-sm, 6px);
  overflow: hidden;
}
.ie-seg-btn {
  flex: 1;
  border: none;
  background: var(--bg-card);
  padding: 6px 4px;
  font-size: var(--fs-xs);
  color: var(--text-2);
  cursor: pointer;
  transition: background var(--transition-fast), color var(--transition-fast);
}
.ie-seg-btn + .ie-seg-btn {
  border-left: 1px solid var(--border-1);
}
.ie-seg-btn:hover {
  background: var(--bg-hover);
}
.ie-seg-btn.active {
  background: var(--brand-green);
  color: #fff;
  font-weight: 600;
}
.ie-removebg {
  display: flex;
  align-items: center;
  gap: 10px;
}
.ie-removebg-text {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.ie-meta {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 0;
}

@media (max-width: 720px) {
  .ie-wrap {
    grid-template-columns: 1fr;
  }
  .ie-canvas-col {
    align-items: center;
  }
}
</style>
