import autoprefixer from 'autoprefixer'

// 兼容层：构建期为高危 CSS 特性自动补厂商前缀。
// 主要覆盖：backdrop-filter → -webkit-backdrop-filter、position:sticky → -webkit-sticky。
// 注：flex gap / aspect-ratio / inset 属「无前缀可加」的新特性，autoprefixer 无法降级，
// 其兜底方案见 audit/兼容性审查报告.md（postcss-gap-properties / @supports 手写）。
export default {
  plugins: [autoprefixer()],
}
