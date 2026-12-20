/**
 * 鲜达生鲜 · ECharts 品牌主题（按需引入，控制包体）
 * 所有经营 / 预测 / 监控图表统一使用「freshBrand」主题，
 * 与前端 CSS 设计系统（styles/index.css）共用同一套品牌色。
 *
 * 颜色不再本地定义，统一取自 utils/brandPalette.js（JS 侧色板单一来源），
 * 保证图表与页面组件、CSS 令牌三处一致。
 *
 * <p>包体优化（第六轮）：改用 echarts/core + 按需注册，仅引入项目实际用到的
 * bar / line / pie 三种系列及其通用依赖（Grid/Tooltip/Legend/Dataset/Title/Transform），
 * 相比 `import * as echarts from 'echarts'`（全量约 1MB gzip 344KB）显著缩小主包。</p>
 */
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  LegendComponent,
  DatasetComponent,
  TitleComponent,
  TransformComponent,
  // markLine/markPoint/markArea 在按需注册模式下必须显式引入，
  // 否则系列里的 markLine 配置会被静默忽略（冷链温区合规线曾因此不渲染）
  MarkLineComponent,
  MarkPointComponent,
  MarkAreaComponent,
  VisualMapComponent
} from 'echarts/components'
import { LabelLayout, UniversalTransition } from 'echarts/features'
import { CanvasRenderer } from 'echarts/renderers'
import {
  CHART_PALETTE,
  CHART_INACTIVE,
  BORDER_1,
  BORDER_2,
  TEXT_1,
  TEXT_2,
  TEXT_3,
  TEXT_4,
  WHITE
} from './brandPalette'

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  DatasetComponent,
  TitleComponent,
  TransformComponent,
  MarkLineComponent,
  MarkPointComponent,
  MarkAreaComponent,
  VisualMapComponent,
  LabelLayout,
  UniversalTransition,
  CanvasRenderer
])

/**
 * 品牌分类色板：与「产地直采」的自然色谱对齐——
 * 绿（主）→ 蓝（冰鲜）→ 琥珀（丰收/预警）→ 价格红 → 青（冷链）→ 紫 → 暗琥珀 → 中性灰
 * 不再使用通用亮色，保证图表与品牌视觉一致。全序列经色觉与对比度校验。
 */
export const BRAND_COLORS = CHART_PALETTE

echarts.registerTheme('freshBrand', {
  color: BRAND_COLORS,
  backgroundColor: 'transparent',
  textStyle: {
    fontFamily:
      '-apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", "Helvetica Neue", sans-serif',
    color: TEXT_2
  },
  title: {
    textStyle: { color: TEXT_1, fontWeight: 700, fontSize: 14 },
    subtextStyle: { color: TEXT_4, fontSize: 12 }
  },
  legend: {
    textStyle: { color: TEXT_2 },
    inactiveColor: CHART_INACTIVE,
    icon: 'roundRect',
    itemWidth: 12,
    itemHeight: 8
  },
  tooltip: {
    backgroundColor: WHITE,
    borderColor: BORDER_1,
    borderWidth: 1,
    textStyle: { color: TEXT_2, fontSize: 12 },
    extraCssText: 'box-shadow: var(--shadow-lg); border-radius: 10px; padding: 10px 14px;'
  },
  categoryAxis: {
    axisLine: { lineStyle: { color: BORDER_1 } },
    axisTick: { lineStyle: { color: BORDER_1 } },
    axisLabel: { color: TEXT_3 },
    splitLine: { show: false }
  },
  valueAxis: {
    axisLine: { show: false },
    axisTick: { show: false },
    axisLabel: { color: TEXT_4 },
    splitLine: { lineStyle: { color: BORDER_2, type: 'dashed' } }
  },
  bar: {
    itemStyle: { borderRadius: [4, 4, 0, 0] }
  },
  line: {
    smooth: true,
    symbol: 'circle',
    symbolSize: 6,
    lineStyle: { width: 3 }
  },
  pie: {
    itemStyle: { borderColor: WHITE, borderWidth: 2, borderRadius: 6 }
  },
  gauge: {
    axisLine: { lineStyle: { color: [[1, BORDER_2]] } }
  }
})

/** 用品牌主题初始化图表实例 */
export function initBrandChart(el) {
  return echarts.init(el, 'freshBrand')
}

/**
 * 导出 echarts 命名空间本身。
 * 供数据大屏这类「深色全屏」场景使用：品牌主题是浅色口径（白色 tooltip / 深色文字），
 * 直接套在深色底上会出现文字与背景同色。这类页面需要自己声明深色 option，
 * 但仍要复用本文件按需注册的系列与组件，避免再打一份全量 echarts 进包体。
 */
export { echarts }
