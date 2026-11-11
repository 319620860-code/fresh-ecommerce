<template>
  <!--
    真实图片：原生懒加载 + 异步解码 + 多规格自适应 + 加载失败回退占位图。
    内置商品图（/products/xxx.jpg）优先使用 <picture> + WebP/AVIF srcset，
    浏览器按 sizes 与 DPR 自动选 300/600 规格；不支持时回退 JPEG srcset，
    仍失败（或非图片引用）则回退占位图，杜绝裂图。

    尺寸约定：外层 <picture> 撑满父容器（父级负责给宽高），内部 <img> 100% 填充，
    object-fit 由 fit 属性控制（商品抠图默认 contain，横幅类可传 cover）。
  -->
  <picture v-if="showReal" class="lazy-pic" :style="aspectStyle">
    <source v-if="avifSrcset" type="image/avif" :srcset="avifSrcset" :sizes="sizes" />
    <source v-if="webpSrcset" type="image/webp" :srcset="webpSrcset" :sizes="sizes" />
    <img
      :src="realSrc"
      :srcset="jpgSrcset || undefined"
      :sizes="jpgSrcset ? sizes : undefined"
      :alt="alt"
      :width="width"
      :height="height"
      class="lazy-real"
      :style="{ objectFit: fit }"
      loading="lazy"
      decoding="async"
      @error="failed = true"
    />
  </picture>
  <!-- PDF 文档：无法作为位图渲染，统一显示可点击预览的 PDF 徽标 -->
  <div v-else-if="showPdf" class="lazy-pdf">
    <a :href="src" target="_blank" rel="noopener" class="lazy-pdf-link" :title="alt">
      <span class="pdf-ico">PDF</span>
      <span class="pdf-txt">点击查看文档</span>
    </a>
  </div>
  <!-- 非图片引用 / 加载失败：统一回退占位图 -->
  <img v-else :src="fallbackSrc" :alt="alt" class="ph-img" />
</template>

<script setup>
import { computed, ref } from 'vue'
import { isImageRef, isPdf, withImageVersion } from '@/utils/productImage'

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
  fit: { type: String, default: 'contain' },
  // 固有宽高：写入 <img width/height> 并生成 aspect-ratio，图片未加载时先占位，消除 CLS
  width: { type: [Number, String], default: 600 },
  height: { type: [Number, String], default: 600 }
})

const aspectStyle = computed(() => ({
  aspectRatio: `${props.width} / ${props.height}`
}))

const failed = ref(false)
// 仅在「确为图片引用且未加载失败」时展示真实图；否则回退占位图
const showReal = computed(() => isImageRef(props.src) && !failed.value && !isPdf(props.src))
// PDF 文档：显示可点击预览的徽标（不进 <picture> 位图渲染）
const showPdf = computed(() => isPdf(props.src))
// 商品图统一带构建版本号（见 utils/productImage），src / srcset / 占位图全部走这里
const realSrc = computed(() => withImageVersion(props.src))
const fallbackSrc = computed(() => withImageVersion(props.fallback))

// 仅内置商品图（/products/xxx.jpg 且非 p_ 上传图）有预生成多规格；
// 外部 URL / data: / 上传图 保持单图，避免规格不存在导致裂图。
const productBase = computed(() => {
  const m = /^\/products\/([^/]+)\.(?:jpe?g|png)$/i.exec(props.src || '')
  if (!m || m[1].startsWith('p_')) return null
  return m[1]
})
// 生成 300/600 两档 srcset；每档同样追加版本号，避免派生图吃到边缘旧缓存
const srcsetOf = (ext) =>
  productBase.value
    ? [300, 600]
        .map((w) => `${withImageVersion(`/products/${productBase.value}-${w}.${ext}`)} ${w}w`)
        .join(', ')
    : ''
const avifSrcset = computed(() => srcsetOf('avif'))
const webpSrcset = computed(() => srcsetOf('webp'))
const jpgSrcset = computed(() => srcsetOf('jpg'))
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
/* PDF 文档徽标：占满父容器，居中显示，点击新窗口预览 */
.lazy-pdf {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  background: #f3f4f6;
}
.lazy-pdf-link {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  text-decoration: none;
  color: #c2410c;
}
.pdf-ico {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 44px;
  height: 44px;
  padding: 0 8px;
  border-radius: 6px;
  background: #c2410c;
  color: #fff;
  font-weight: 700;
  font-size: 14px;
  letter-spacing: 1px;
}
.pdf-txt {
  font-size: 12px;
}
</style>
