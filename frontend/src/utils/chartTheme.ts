import { color } from 'echarts/core'

/** 每次绘制只读取一份根样式。测试可注入固定的计算值。 */
export function readChartTheme(style: Pick<CSSStyleDeclaration, 'getPropertyValue'> = getComputedStyle(document.documentElement)) {
  /** 变量缺失时给出精确名称，避免 Canvas 静默使用黑色。 */
  function read(name: string): string {
    /** 去掉自定义属性在声明中保留的空格。 */
    const value = style.getPropertyValue('--' + name).trim()
    if (!value || value.includes('var(')) throw new Error('未解析图表变量 --' + name)
    return value
  }

  /** 按 ECharts 的颜色解析规则校验。 */
  function paint(name: string): string {
    /** Canvas 所需的具体色值。 */
    const value = read(name)
    if (!color.parse(value)) throw new Error('图表颜色无效 --' + name)
    return value
  }

  /** 仅将明确的像素值转换为图表数值。 */
  function pixels(name: string): number {
    /** 带单位的尺寸。 */
    const value = read(name)
    if (!/^\d+(?:\.\d+)?px$/.test(value)) throw new Error('图表尺寸无效 --' + name)
    return Number.parseFloat(value)
  }

  /** 曲线、节点和渐变取同一主色。 */
  const primary = paint('primary')
  return {
    primary,
    palette: [primary, ...['secondary', 'orange', 'red', 'violet', 'cyan'].map(key => paint('chart-' + key))],
    jankPalette: ['first', 'second', 'third'].map(key => paint('chart-jank-' + key)),
    health: paint('chart-health'),
    healthGrid: paint('chart-health-grid'),
    device: paint('chart-device'),
    axisLine: paint('chart-axis'),
    axisLabel: paint('muted'),
    axisSize: pixels('font-size-11'),
    legend: paint('text-slate'),
    legendSize: pixels('font-size-11-5'),
    splitLine: paint('chart-grid'),
    surface: paint('surface'),
    tooltipText: paint('text-strong'),
    tooltipSize: pixels('font-size-12'),
    tooltipFont: read('chart-font'),
    tooltipRadius: pixels('radius-md'),
    tooltipShadow: read('chart-tooltip-shadow'),
    pointerLine: paint('chart-pointer'),
    observation: {
      color: paint('trend-text'),
      backgroundColor: paint('trend-bg'),
      borderRadius: pixels('radius-5'),
    },
  }
}

/** 单轮构建中传递给坐标轴和提示框的样式快照。 */
type ChartTheme = ReturnType<typeof readChartTheme>

/** 构造统一浅色风格坐标轴提示框配置。 */
export function buildAxisTooltip(theme: ChartTheme, extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    trigger: 'axis',
    backgroundColor: theme.surface,
    borderColor: theme.axisLine,
    borderWidth: 1,
    padding: [10, 12],
    textStyle: {
      color: theme.tooltipText,
      fontSize: theme.tooltipSize,
      fontFamily: theme.tooltipFont,
    },
    axisPointer: {
      type: 'line',
      lineStyle: {
        color: theme.pointerLine,
        width: 1,
        type: 'dashed',
      },
    },
    extraCssText: `border-radius: ${theme.tooltipRadius}px; box-shadow: ${theme.tooltipShadow};`,
    ...extra,
  }
}

/** 构造统一浅色类目横轴配置。 */
export function buildCategoryXAxis(theme: ChartTheme, data: string[], extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    type: 'category',
    boundaryGap: false,
    data,
    axisLine: { lineStyle: { color: theme.axisLine } },
    axisTick: { show: false },
    axisLabel: {
      color: theme.axisLabel,
      fontSize: theme.axisSize,
      margin: 10,
      hideOverlap: true,
    },
    ...extra,
  }
}

/** 构造统一浅色数值纵轴配置。 */
export function buildValueYAxis(theme: ChartTheme, extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    type: 'value',
    axisLine: { show: false },
    axisTick: { show: false },
    nameTextStyle: {
      color: theme.axisLabel,
      fontSize: theme.axisSize,
      padding: [0, 0, 4, 0],
    },
    splitLine: {
      lineStyle: {
        color: theme.splitLine,
        type: 'dashed',
      },
    },
    axisLabel: {
      color: theme.axisLabel,
      fontSize: theme.axisSize,
    },
    ...extra,
  }
}

/** 多序列折线图辅助区分样式（非色相冗余编码：线型 + 节点形状）。 */
export const CHART_SERIES_STYLES = [
  { lineType: 'solid' as const, symbol: 'circle' as const },
  { lineType: 'solid' as const, symbol: 'diamond' as const },
  { lineType: 'dashed' as const, symbol: 'rect' as const },
  { lineType: 'dotted' as const, symbol: 'triangle' as const },
  { lineType: 'dashed' as const, symbol: 'circle' as const },
  { lineType: 'dotted' as const, symbol: 'diamond' as const },
] as const

/** 图表默认网格边距，预留顶部空间避免 Y 轴名称与图例重叠。 */
export const CHART_GRID_DEFAULTS = {
  top: 44,
  left: 48,
  right: 20,
  bottom: 30,
  containLabel: true,
} as const

/**
 * 检测系统是否启用减少动态效果偏好（prefers-reduced-motion）。
 *
 * @returns 若用户偏好减少动画则返回 true
 */
export function shouldReduceMotion(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return false
  }
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

/**
 * 构造包含动效无障碍设置的 ECharts 基础配置。
 *
 * @param extra 业务图表覆盖配置
 * @returns 合并后的图表配置对象
 */
export function buildBaseChartOption(extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    animation: !shouldReduceMotion(),
    ...extra,
  }
}

/**
 * 按序列索引获取线型与节点形状，辅助色觉障碍用户区分多条折线。
 *
 * @param index 序列序号
 * @returns 线型与节点形状配置
 */
export function getSeriesVisualStyle(index: number) {
  return CHART_SERIES_STYLES[Math.abs(index) % CHART_SERIES_STYLES.length]
}

/** 构造由上至下自然衰减的面积渐变对象，兼容 ECharts Canvas 渲染器。 */
export function buildAreaGradient(theme: ChartTheme, opacity: number): Record<string, unknown> {
  return {
    type: 'linear',
    x: 0,
    y: 0,
    x2: 0,
    y2: 1,
    colorStops: [
      { offset: 0, color: color.modifyAlpha(theme.primary, opacity) },
      { offset: 1, color: color.modifyAlpha(theme.primary, 0.01) },
    ],
  }
}
