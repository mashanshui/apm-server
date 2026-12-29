import { readdirSync, readFileSync } from 'node:fs'
import { expect, it, vi } from 'vitest'
import { buildAreaGradient, buildAxisTooltip, buildBaseChartOption, buildCategoryXAxis, buildValueYAxis, readChartTheme } from './chartTheme'
import { observationStyle } from './trendDisplay'

/** 按生产 CSS 生成测试计算值，补足 jsdom 不解析自定义属性引用的限制。 */
function snapshot(overrides: Record<string, string> = {}) {
  /** 仅读取变量定义，测试覆盖独立于 vite 样式注入。 */
  const declarations: Record<string, string> = {}
  for (const file of readdirSync('src/styles/tokens').filter(name => name.endsWith('.css'))) {
    /** 样式原文。 */
    const css = readFileSync('src/styles/tokens/' + file, 'utf8')
    for (const [, name, value] of css.matchAll(/(--[\w-]+):\s*([^;]+);/g)) declarations[name] = value
  }
  Object.assign(declarations, overrides)
  return readChartTheme({
    /** 测试注入时解析直接引用。 */
    getPropertyValue(name) {
      return declarations[name]?.replace(/var\((--[\w-]+)\)/g, (_, key) => declarations[key]) ?? ''
    },
  })
}

/** 验证品牌色联动时保留独立配色和透明度。 */
it('主题只影响对应系列，保持两个面积透明度及辅助色', () => {
  /** 原配色作为回归基线。 */
  const original = snapshot()
  /** 模拟只替换品牌通道。 */
  const changed = snapshot({ '--primary-rgb': '100, 50, 150' })
  expect(original.palette).toEqual(['rgb(14, 98, 208)', '#0f9668', '#d97706', '#c93756', '#635bff', '#0891b2'])
  expect(changed.palette).toEqual([changed.primary, ...original.palette.slice(1)])
  expect(changed.health).toBe('#1163ce')
  expect(changed.device).toBe('#008575')
  expect(changed.jankPalette).toEqual(['#5470c6', '#91cc75', '#fac858'])
  for (const opacity of [0.14, 0.16]) {
    expect(buildAreaGradient(changed, opacity)).toMatchObject({ colorStops: [
      { offset: 0, color: `rgba(100,50,150,${opacity})` },
      { offset: 1, color: 'rgba(100,50,150,0.01)' },
    ] })
  }
})

/** 图表选项不得残留 Canvas 无法解析的 CSS 表达式。 */
it('坐标、孤立点和提示框采用计算值', () => {
  /** 覆盖表面色以验证提示框联动。 */
  const theme = snapshot({ '--surface': '#fafafa' })
  expect(buildAxisTooltip(theme)).toMatchObject({ backgroundColor: '#fafafa', extraCssText: expect.stringContaining('8px') })
  expect(buildCategoryXAxis(theme, ['日期'])).toMatchObject({ axisLabel: { color: '#526277' } })
  expect(buildValueYAxis(theme)).toMatchObject({ splitLine: { lineStyle: { color: '#e8eef5' } } })
  expect(observationStyle([0], '零', theme.observation).label).toMatchObject({ color: '#154b91', backgroundColor: '#eff6ff', borderRadius: 5 })
  expect(JSON.stringify(theme)).not.toContain('var(')
})

/** 失败时必须指明出错的变量。 */
it('拒绝缺失、无效或未解析的主题值', () => {
  expect(() => snapshot({ '--chart-axis': '' })).toThrow('--chart-axis')
  expect(() => snapshot({ '--muted': 'invalid' })).toThrow('--muted')
  expect(() => snapshot({ '--radius-md': '8em' })).toThrow('--radius-md')
  expect(() => readChartTheme({ getPropertyValue: () => 'var(--unresolved)' })).toThrow('--primary')
})

/** 默认配置保持动画，系统请求减少动态效果时才禁用。 */
it('绘制选项读取当前系统动效偏好', () => {
  try {
    for (const reduce of [false, true]) {
      vi.stubGlobal('matchMedia', (query: string) => ({ matches: reduce && query === '(prefers-reduced-motion: reduce)' }))
      expect(buildBaseChartOption({ animationDuration: 360 })).toEqual({ animation: !reduce, animationDuration: 360 })
    }
  } finally {
    vi.unstubAllGlobals()
  }
})
