/**
 * ECharts 浅色精密遥测图表公共主题工具。
 * 统一坐标轴、网格线、浮层提示与面积渐变样式，避免各图表视觉割裂或残留暗色配色。
 */

/** 多序列遥测图表调色板，兼顾色相区分度与浅色背景可读性。 */
export const CHART_PALETTE = [
  '#0e62d0',
  '#0f9668',
  '#d97706',
  '#c93756',
  '#635bff',
  '#0891b2',
] as const

/** 图表基础视觉令牌。 */
export const CHART_COLORS = {
  /** 主序列技术蓝。 */
  primary: '#0e62d0',
  /** 辅助序列翠绿。 */
  secondary: '#0f9668',
  /** 坐标轴基线颜色。 */
  axisLine: '#d6e0eb',
  /** 坐标轴刻度标签颜色。 */
  axisLabel: '#64748b',
  /** 水平辅助网格线颜色。 */
  splitLine: '#e8eef5',
  /** 提示框背景色。 */
  tooltipBg: '#ffffff',
  /** 提示框描边色。 */
  tooltipBorder: '#d6e0eb',
  /** 提示框文字主色。 */
  tooltipText: '#0f172a',
  /** 十字准星指示线颜色。 */
  pointerLine: '#94a3b8',
} as const

/** 构造统一浅色风格坐标轴提示框配置。 */
export function buildAxisTooltip(extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    trigger: 'axis',
    backgroundColor: CHART_COLORS.tooltipBg,
    borderColor: CHART_COLORS.tooltipBorder,
    borderWidth: 1,
    padding: [10, 12],
    textStyle: {
      color: CHART_COLORS.tooltipText,
      fontSize: 12,
      fontFamily: '"Inter", "PingFang SC", system-ui, sans-serif',
    },
    axisPointer: {
      type: 'line',
      lineStyle: {
        color: CHART_COLORS.pointerLine,
        width: 1,
        type: 'dashed',
      },
    },
    extraCssText: 'border-radius: 8px; box-shadow: 0 8px 24px rgba(15, 23, 42, 0.1);',
    ...extra,
  }
}

/** 构造统一浅色类目横轴配置。 */
export function buildCategoryXAxis(data: string[], extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    type: 'category',
    boundaryGap: false,
    data,
    axisLine: { lineStyle: { color: CHART_COLORS.axisLine } },
    axisTick: { show: false },
    axisLabel: {
      color: CHART_COLORS.axisLabel,
      fontSize: 11,
      margin: 10,
      hideOverlap: true,
    },
    ...extra,
  }
}

/** 构造统一浅色数值纵轴配置。 */
export function buildValueYAxis(extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    type: 'value',
    axisLine: { show: false },
    axisTick: { show: false },
    nameTextStyle: {
      color: CHART_COLORS.axisLabel,
      fontSize: 11,
      padding: [0, 0, 4, 0],
    },
    splitLine: {
      lineStyle: {
        color: CHART_COLORS.splitLine,
        type: 'dashed',
      },
    },
    axisLabel: {
      color: CHART_COLORS.axisLabel,
      fontSize: 11,
    },
    ...extra,
  }
}

/** 构造由上至下自然衰减的面积渐变对象，兼容 ECharts Canvas 渲染器。 */
export function buildAreaGradient(topRgba: string, bottomRgba: string): Record<string, unknown> {
  return {
    type: 'linear',
    x: 0,
    y: 0,
    x2: 0,
    y2: 1,
    colorStops: [
      { offset: 0, color: topRgba },
      { offset: 1, color: bottomRgba },
    ],
  }
}
