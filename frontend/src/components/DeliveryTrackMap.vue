<template>
  <div class="track-map" :class="{ 'is-done': progress >= 1 }">
    <!-- 顶部悬浮 ETA 卡片（对应参考图「正在发往xx / 预计明天送达」） -->
    <div class="track-card">
      <div class="tc-head">{{ headText }}</div>
      <div class="tc-body">
        <span class="tc-cap">{{ etaCaption }}</span>
        <b class="tc-eta">{{ etaText }}</b>
      </div>
    </div>

    <!-- 右上角实时状态徽标 -->
    <div class="track-live">
      <i class="live-dot"></i>
      {{ liveText }}
    </div>

    <!-- 轨迹画布：纯矢量，无任何地图瓦片 / 边界数据 -->
    <svg class="track-svg" viewBox="0 0 800 380" preserveAspectRatio="xMidYMid slice" aria-hidden="true">
      <defs>
        <linearGradient id="truckBody" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0%" stop-color="var(--track-truck-1)" />
          <stop offset="100%" stop-color="var(--track-truck-2)" />
        </linearGradient>
        <linearGradient id="trackGlow" x1="0" y1="0" x2="1" y2="0">
          <stop offset="0%" stop-color="var(--track-done)" stop-opacity="0.9" />
          <stop offset="100%" stop-color="var(--track-done)" stop-opacity="0.35" />
        </linearGradient>
      </defs>

      <!-- 底纹：极淡的网格点阵，营造地图质感但不含任何行政区划 -->
      <g class="track-grid">
        <pattern id="dotGrid" width="34" height="34" patternUnits="userSpaceOnUse">
          <circle cx="2" cy="2" r="1.2" />
        </pattern>
        <rect x="0" y="0" width="800" height="380" fill="url(#dotGrid)" />
      </g>

      <!-- 完整路线（待送达，虚线） -->
      <path
        ref="routePath"
        class="route-base"
        d="M110,300 C 250,300 258,182 400,168 C 522,156 600,118 680,90"
      />
      <!-- 已行驶部分（实线，按进度裁剪） -->
      <path
        class="route-done"
        :style="{ strokeDasharray: doneDash }"
        d="M110,300 C 250,300 258,182 400,168 C 522,156 600,118 680,90"
      />

      <!-- 起点：发货门店 -->
      <g class="node node-origin">
        <circle class="node-halo" cx="110" cy="300" r="14" />
        <circle class="node-core" cx="110" cy="300" r="6" />
        <g class="node-chip" transform="translate(110,300)">
          <rect x="-42" y="14" width="84" height="30" rx="15" />
          <text x="0" y="34" text-anchor="middle">🏪 {{ originLabel }}</text>
        </g>
      </g>

      <!-- 终点：收货城市 -->
      <g class="node node-dest">
        <circle class="node-halo" cx="680" cy="90" r="16" />
        <path class="pin" d="M680,66 c-9,0 -16,7 -16,16 c0,12 16,26 16,26 c0,0 16,-14 16,-26 c0,-9 -7,-16 -16,-16 z" />
        <circle class="pin-dot" cx="680" cy="82" r="5.5" />
        <g class="node-chip dest-chip" transform="translate(680,90)">
          <rect x="-52" y="30" width="104" height="30" rx="15" />
          <text x="0" y="50" text-anchor="middle">收 {{ destCity }}</text>
        </g>
      </g>

      <!-- 货车：沿路线按进度定位 -->
      <g class="truck-wrap" :transform="`translate(${truck.x},${truck.y})`">
        <circle class="truck-pulse" r="22" />
        <g :transform="`rotate(${truck.angle})`">
          <ellipse class="truck-shadow" cx="0" cy="15" rx="27" ry="5" />
          <!-- 车厢 -->
          <rect class="truck-box" x="-30" y="-15" width="36" height="27" rx="5" />
          <line class="truck-stripe" x1="-26" y1="-3" x2="4" y2="-3" />
          <!-- 车头 -->
          <path class="truck-cab" d="M7,-11 h12 q4,0 6,4 l4,9 v4 h-22 z" />
          <path class="truck-wind" d="M10,-7 h8 l3,7 h-11 z" />
          <!-- 车轮 -->
          <circle class="truck-wheel" cx="-20" cy="13" r="5.2" />
          <circle class="truck-wheel" cx="14" cy="13" r="5.2" />
        </g>
      </g>
    </svg>

    <!-- 底部图例 -->
    <div class="track-legend">
      <span class="lg"><i class="lg-dot done"></i>已行驶</span>
      <span class="lg"><i class="lg-dot base"></i>待送达</span>
      <span class="lg lg-right">{{ progressText }}</span>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'

const props = defineProps({
  /** 订单状态：CREATED/PAID/SHIPPED/DELIVERED/COMPLETED/CANCELLED */
  status: { type: String, default: 'PAID' },
  /** 收货城市，如「成都市」 */
  destCity: { type: String, default: '收货地' },
  /** 发货方名称 */
  originLabel: { type: String, default: '发货门店' },
  /** 顶部卡片标题，如「正在发往成都市」 */
  headText: { type: String, default: '配送中' },
  /** 预计送达说明文字（前缀） */
  etaCaption: { type: String, default: '预计送达' },
  /** 预计送达时间 */
  etaText: { type: String, default: '--' },
  /** 进度 0~1 */
  progress: { type: Number, default: 0 }
})

const routePath = ref(null)
const pathLen = ref(0)
const truck = ref({ x: 110, y: 300, angle: 0 })

const doneDash = computed(() => {
  if (!pathLen.value) return '0 9999'
  const done = pathLen.value * Math.min(1, Math.max(0, props.progress))
  return `${done} ${pathLen.value}`
})

const progressText = computed(() => `${Math.round(Math.min(1, Math.max(0, props.progress)) * 100)}%`)

const liveText = computed(() => {
  if (props.progress >= 1) return '已送达'
  if (['CREATED', 'CANCELLED'].includes(props.status)) return '待发货'
  if (props.status === 'PAID') return '备货中'
  return '实时追踪'
})

function placeTruck() {
  const p = routePath.value
  if (!p) return
  const len = p.getTotalLength()
  pathLen.value = len
  const target = len * Math.min(1, Math.max(0, props.progress))
  const pt = p.getPointAtLength(target)
  const ahead = p.getPointAtLength(Math.min(len, target + 2))
  const angle = (Math.atan2(ahead.y - pt.y, ahead.x - pt.x) * 180) / Math.PI
  truck.value = { x: pt.x, y: pt.y, angle }
}

onMounted(async () => {
  await nextTick()
  placeTruck()
})

watch(
  () => [props.progress, props.status],
  async () => {
    await nextTick()
    placeTruck()
  }
)
</script>

<style scoped>
.track-map {
  --track-base: #d7ded9;
  --track-done: var(--brand-green, #0d8036);
  --track-truck-1: #e5484d;
  --track-truck-2: #b91c1c;
  position: relative;
  width: 100%;
  border-radius: 14px;
  overflow: hidden;
  background:
    radial-gradient(120% 90% at 78% 8%, rgba(13, 128, 54, 0.06), transparent 60%),
    radial-gradient(100% 80% at 12% 92%, rgba(15, 118, 110, 0.05), transparent 60%),
    linear-gradient(160deg, #f6faf7 0%, #eef4f0 100%);
  border: 1px solid var(--border-1, #e6ece8);
}

.track-svg {
  display: block;
  width: 100%;
  height: 300px;
}

/* 底纹点阵 */
.track-grid {
  opacity: 0.5;
}
.track-grid rect {
  fill: none;
}
.track-grid pattern circle {
  fill: #c3cec7;
}

/* 路线 */
.route-base {
  fill: none;
  stroke: var(--track-base);
  stroke-width: 3;
  stroke-linecap: round;
  stroke-dasharray: 2 8;
}
.route-done {
  fill: none;
  stroke: url(#trackGlow);
  stroke-width: 4;
  stroke-linecap: round;
}
.is-done .route-done {
  stroke-dasharray: none !important;
}

/* 节点通用 */
.node-halo {
  fill: var(--track-done);
  opacity: 0.14;
}
.node-core {
  fill: var(--track-done);
  stroke: #fff;
  stroke-width: 2;
}
.node-chip rect {
  fill: #fff;
  stroke: var(--border-1, #e6ece8);
}
.node-chip text {
  font-size: 13px;
  font-weight: 600;
  fill: var(--text-2, #2f3a33);
}
.dest-chip rect {
  fill: #fff7ed;
  stroke: #fed7aa;
}
.dest-chip text {
  fill: #b45309;
}

/* 终点 pin */
.pin {
  fill: var(--brand-price, #c62f2f);
  stroke: #fff;
  stroke-width: 2.5;
}
.pin-dot {
  fill: #fff;
}

/* 货车 */
.truck-shadow {
  fill: rgba(0, 0, 0, 0.16);
}
.truck-box {
  fill: url(#truckBody);
  stroke: #fff;
  stroke-width: 1.5;
}
.truck-stripe {
  stroke: var(--overlay-strong);
  stroke-width: 2;
  stroke-linecap: round;
}
.truck-cab {
  fill: #2b2f36;
}
.truck-wind {
  fill: #cfe8ff;
  opacity: 0.9;
}
.truck-wheel {
  fill: #1f2329;
  stroke: #fff;
  stroke-width: 1.2;
}
.truck-pulse {
  fill: var(--track-truck-2);
  opacity: 0.1;
  transform-box: fill-box;
  transform-origin: center;
  animation: truckPulse 1.8s ease-out infinite;
}
@keyframes truckPulse {
  0% { transform: scale(0.6); opacity: 0.28; }
  100% { transform: scale(1.5); opacity: 0; }
}
.truck-wrap {
  transition: transform 0.9s cubic-bezier(0.22, 0.61, 0.36, 1);
}

/* 悬浮 ETA 卡片 */
.track-card {
  position: absolute;
  top: 16px;
  left: 50%;
  transform: translateX(-50%);
  min-width: 168px;
  border-radius: 14px;
  overflow: hidden;
  box-shadow: 0 8px 22px rgba(16, 24, 20, 0.14);
  background: #fff;
  z-index: 2;
}
.tc-head {
  padding: 8px 16px;
  font-size: var(--fs-sm, 13px);
  font-weight: 700;
  color: #fff;
  text-align: center;
  letter-spacing: 0.5px;
  background: linear-gradient(120deg, var(--brand-price, #c62f2f), var(--brand-accent, #f59e0b));
}
.tc-body {
  display: flex;
  align-items: baseline;
  justify-content: center;
  gap: 4px;
  padding: 9px 16px 10px;
}
.tc-cap {
  font-size: var(--fs-xs, 12px);
  color: var(--text-3, #5f6b64);
}
.tc-eta {
  font-size: var(--fs-base, 14px);
  font-weight: 700;
  color: var(--text-1, #1f2a24);
}

/* 实时徽标 */
.track-live {
  position: absolute;
  top: 16px;
  right: 16px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: var(--fs-xs, 12px);
  color: var(--text-2, #2f3a33);
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid var(--border-1, #e6ece8);
  z-index: 2;
}
.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--brand-green, #0d8036);
  box-shadow: 0 0 0 0 rgba(13, 128, 54, 0.45);
  animation: liveBlink 1.6s infinite;
}
@keyframes liveBlink {
  0% { box-shadow: 0 0 0 0 rgba(13, 128, 54, 0.45); }
  70% { box-shadow: 0 0 0 7px rgba(13, 128, 54, 0); }
  100% { box-shadow: 0 0 0 0 rgba(13, 128, 54, 0); }
}

/* 图例 */
.track-legend {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 10px 16px 12px;
  font-size: var(--fs-xs, 12px);
  color: var(--text-3, #5f6b64);
}
.lg {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.lg-dot {
  width: 16px;
  height: 0;
  border-top: 2px solid;
  border-radius: 2px;
}
.lg-dot.done {
  border-color: var(--track-done);
}
.lg-dot.base {
  border-color: var(--track-base);
  border-top-style: dashed;
}
.lg-right {
  margin-left: auto;
  font-weight: 700;
  color: var(--brand-green, #0d8036);
  font-variant-numeric: tabular-nums;
}

@media (max-width: 640px) {
  .track-svg {
    height: 240px;
  }
  .track-card {
    top: 10px;
    transform: translateX(-50%) scale(0.92);
    transform-origin: top center;
  }
  .track-live {
    top: auto;
    bottom: 44px;
    right: 10px;
  }
}
</style>
