<!--
  品牌标识主资产：内联 SVG 的 stop-color / fill / stroke 为品牌识别色字面量
  （identity 绿 #0f8a3c 等），此处是颜色的「源头定义」，与 styles/index.css 的
  --brand-green-identity 令牌一一对应，故豁免 no-restricted-syntax 硬编码检查。
-->
<!-- eslint-disable no-restricted-syntax -->
<template>
  <!--
    鲜达生鲜 · 品牌标识组件
    - mark：绿叶（露珠）渐变方形标记，寓意"新鲜直达"
    - variant: color（浅色底，默认）| light（深色底）| deep（品牌深绿底）
    - slogan：是否展示品牌口号
  -->
  <div class="brand-logo" :class="['brand-logo--' + variant, { 'brand-logo--stacked': stacked }]">
    <svg
      class="brand-logo__mark"
      :width="size"
      :height="size"
      viewBox="0 0 48 48"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-hidden="true"
    >
      <defs>
        <linearGradient id="brandLogoGradient" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#22b455" />
          <stop offset="1" stop-color="#065f38" />
        </linearGradient>
      </defs>
      <rect width="48" height="48" rx="12" fill="url(#brandLogoGradient)" />
      <path
        d="M24 11C32.5 16.5 36.5 26 33.5 33C30.5 40 17.5 40 14.5 33C11.5 26 15.5 16.5 24 11Z"
        fill="#FFFFFF"
      />
      <path d="M24 13.5V36.5" stroke="#0F8A3C" stroke-width="1.6" stroke-linecap="round" />
      <path
        d="M24 20.5L18.5 24M24 20.5L29.5 24M24 27.5L17.5 31M24 27.5L30.5 31"
        stroke="#0F8A3C"
        stroke-width="1.3"
        stroke-linecap="round"
        opacity="0.55"
      />
      <circle cx="32.5" cy="14.5" r="2.6" fill="#FFFFFF" />
      <circle cx="31.7" cy="13.7" r="0.9" fill="#0F8A3C" opacity="0.5" />
    </svg>
    <div v-if="showText" class="brand-logo__text">
      <div class="brand-logo__name">
        <span class="brand-logo__name-main">鲜达</span><span class="brand-logo__name-sub">生鲜</span>
      </div>
      <div v-if="slogan" class="brand-logo__slogan">产地直采 · 冷链直达</div>
    </div>
  </div>
</template>

<script setup>
defineProps({
  // 标记边长（px）
  size: { type: [Number, String], default: 34 },
  // 配色变体：color 浅色底 / light 深色底 / deep 品牌深绿底
  variant: { type: String, default: 'color' },
  // 是否展示字标
  showText: { type: Boolean, default: true },
  // 是否展示口号（仅 stacked 布局下效果最佳）
  slogan: { type: Boolean, default: false },
  // 纵向堆叠（标记在上、文字在下）
  stacked: { type: Boolean, default: false }
})
</script>

<style scoped>
.brand-logo {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  user-select: none;
}

.brand-logo--stacked {
  flex-direction: column;
  gap: 8px;
  text-align: center;
}

.brand-logo__mark {
  flex: none;
  filter: drop-shadow(0 2px 6px rgba(15, 138, 60, 0.25));
}

.brand-logo__name {
  font-size: 20px;
  font-weight: 800;
  letter-spacing: 1px;
  line-height: 1.2;
  white-space: nowrap;
}

.brand-logo__name-main {
  color: var(--text-1, var(--text-1));
}

.brand-logo__name-sub {
  color: var(--brand-green, var(--brand-green));
  margin-left: 2px;
}

.brand-logo__slogan {
  margin-top: 3px;
  font-size: 11px;
  letter-spacing: 2.5px;
  color: var(--text-4, var(--text-4));
  white-space: nowrap;
}

/* 深色底（页脚 / 侧边栏） */
.brand-logo--light .brand-logo__name-main {
  color: var(--text-invert);
}
.brand-logo--light .brand-logo__name-sub {
  color: rgba(255, 255, 255, 0.72);
}
.brand-logo--light .brand-logo__slogan {
  color: var(--overlay-strong);
}

/* 品牌深绿底 */
.brand-logo--deep .brand-logo__name-main {
  color: var(--text-invert);
}
.brand-logo--deep .brand-logo__name-sub {
  color: var(--mint-border);
}
.brand-logo--deep .brand-logo__slogan {
  color: rgba(255, 255, 255, 0.6);
}
</style>
