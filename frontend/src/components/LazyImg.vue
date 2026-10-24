<template>
  <!--
    真实图片：原生懒加载 + 异步解码 + 多规格自适应 + 加载失败回退占位图。
    内置商品图（/products/xxx.jpg）优先使用 <picture> + WebP/AVIF srcset，
    浏览器按 sizes 与 DPR 自动选 300/600 规格；不支持时回退 JPEG srcset，
    仍失败（或非图片引用）则回退占位图，杜绝裂图。

    尺寸约定：外层 <picture> 撑满父容器（父级负责给宽高），内部 <img> 100% 填充，
    object-fit 由 fit 属性控制（商品抠图默认 contain，横幅类可传 cover）。
  -->
  <picture v-if="showReal" class="lazy-pic">
    <source v-if="avifSrcset" type="image/avif" :srcset="avifSrcset" :sizes="sizes" />
    <source v-if="webpSrcset" type="image/webp" :srcset="webpSrcset" :sizes="sizes" />
    <img
      :src="src"
      :srcset="jpgSrcset || undefined"
      :sizes="jpgSrcset ? sizes : undefined"
      :alt="alt"
      class="lazy-real"
      :style="{ objectFit: fit }"
      loading="lazy"
      decoding="async"
      @error="failed = true"
    />
  </picture>
  <!-- 非图片引用 / 加载失败：统一回退占位图 -->
  <img v-else :src="fallback" :alt="alt" class="ph-img" />
</template>

<script setup>
import { computed, ref } from 'vue'
import { isImageRef } from '@/utils/productImage'

const props = defineProps({
  // 图片引用（路径 / http(s) / data:），非图片引用（如 emoji）会直接回退占位图
  src: { type: String, default: '' },
  // 替代文本：默认「商品图片」，调用方有商品名时应传入具体名称（无障碍与图片加载失败时的语义）
  alt: { type: String, default: '商品图片' },
  // 占位图路径（默认沿用项目既有资源）
  fallback: { type: String, default: '/products/placeholder.svg' },
  // 显示尺寸提示：浏览器据此选择 300/600 规格
  sizes: { type: String, default: '(max-width: 768px) 45vw, 300px' },
  // 填充方式：商品抠图用 contain（不裁切），场景图用 cover
  fit: { type: String, default: 'contain' }
})

const failed = ref(false)
// 仅在「确为图片引用且未加载失败」时展示真实图；否则回退占位图
const showReal = computed(() => isImageRef(props.src) && !failed.value)

// 仅内置商品图（/products/xxx.jpg 且非 p_ 上传图）有预生成多规格；
// 外部 URL / data: / 上传图 保持单图，避免规格不存在导致裂图。
const productBase = computed(() => {
  const m = /^\/products\/([^/]+)\.(?:jpe?g|png)$/i.exec(props.src || '')
  if (!m || m[1].startsWith('p_')) return null
  return m[1]
})
const avifSrcset = computed(() =>
  productBase.value
    ? `/products/${productBase.value}-300.avif 300w, /products/${productBase.value}-600.avif 600w`
    : ''
)
const webpSrcset = computed(() =>
  productBase.value
    ? `/products/${productBase.value}-300.webp 300w, /products/${productBase.value}-600.webp 600w`
    : ''
)
const jpgSrcset = computed(() =>
  productBase.value
    ? `/products/${productBase.value}-300.jpg 300w, /products/${productBase.value}-600.jpg 600w`
    : ''
)
</script>

<style>
/* 组件级基础样式（非 scoped）：保证在任何父容器里都能正确撑满，避免原图尺寸溢出。
   父组件只需给外层容器宽高，无需再关心 picture/img 的盒模型。 */
.lazy-pic {
  display: block;
  width: 100%;
  height: 100%;
  overflow: hidden;
  line-height: 0;
}
.lazy-pic > img.lazy-real {
  display: block;
  width: 100%;
  height: 100%;
}
</style>
