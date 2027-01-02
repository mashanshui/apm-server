import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { JankTrendPoint } from '../types/jank'
import JankTrendChart from './JankTrendChart.vue'

/** 模拟 ECharts 实例，便于在 jsdom 中验证渲染与交互。 */
const chartMock = vi.hoisted(() => ({
  setOption: vi.fn(),
  resize: vi.fn(),
  dispose: vi.fn(),
  on: vi.fn(),
}))

vi.mock('echarts/core', () => ({
  use: vi.fn(),
  init: vi.fn(() => chartMock),
}))

vi.mock('../utils/chartTheme', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../utils/chartTheme')>()
  return {
    ...actual,
    /** 提供解析后的主题快照，避免 jsdom 缺少全局 CSS 变量导致渲染失败。 */
    readChartTheme: vi.fn(() => ({
      primary: 'rgb(14, 98, 208)',
      primaryRgb: '14, 98, 208',
      surface: '#ffffff',
      textStrong: '#0f172a',
      axisLine: '#d8e0eb',
      splitLine: '#edf2f7',
      axisLabel: '#526277',
      legend: '#475569',
      pointer: '#94a3b8',
      tooltipBg: '#ffffff',
      tooltipBorder: '#dde4ec',
      tooltipShadow: 'rgba(15, 23, 42, 0.12)',
      observation: '#0e62d0',
      health: '#1163ce',
      device: '#008575',
      palette: ['rgb(14, 98, 208)', '#0f9668', '#d97706'],
      jankPalette: ['#5470c6', '#91cc75', '#fac858'],
      fontSans: 'Inter, sans-serif',
      axisSize: 11,
      legendSize: 12,
      tooltipSize: 12,
    })),
  }
})

/** 构造用于测试的卡顿趋势时间桶。 */
function createPoint(overrides: Partial<JankTrendPoint> = {}): JankTrendPoint {
  return {
    bucketStart: '2027-01-01T11:00:00Z',
    bucketEnd: '2027-01-01T12:00:00Z',
    stats: {
      jankEvents: 3,
      groupableEvents: 3,
      affectedSessions: 2,
      affectedDevices: 1,
      issueCount: 1,
      exactMessageDuration: { p50Ms: 650, p90Ms: 820, p99Ms: 980 },
      status: 'ok',
    },
    ...overrides,
  }
}

describe('JankTrendChart', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('在工具栏中分组展示指标分段开关与时间桶下钻下拉框', async () => {
    /** 仅包含单个时间桶的趋势数据。 */
    const point = createPoint()
    const wrapper = mount(JankTrendChart, {
      props: { points: [point], interval: 'hour' },
      attachTo: document.body,
    })
    await wrapper.vm.$nextTick()

    expect(wrapper.find('.trend-toolbar').exists()).toBe(true)
    const buttons = wrapper.findAll('.trend-toolbar .segmented-control button')
    expect(buttons.map((button) => button.text())).toEqual(['次数', '影响设备', '耗时'])
    expect(buttons[0].classes()).toContain('active')
    expect(buttons[0].attributes('aria-pressed')).toBe('true')

    await buttons[1].trigger('click')
    expect(buttons[1].classes()).toContain('active')
    expect(buttons[1].attributes('aria-pressed')).toBe('true')
    expect(buttons[0].attributes('aria-pressed')).toBe('false')
    expect(wrapper.text()).toContain('1 台设备')

    await wrapper.get('.jank-drill-select button.app-select-trigger').trigger('click')
    const options = document.body.querySelectorAll('.app-select-option')
    expect(options.length).toBe(2)
    ;(options[1] as HTMLButtonElement).click()
    await wrapper.vm.$nextTick()

    expect(wrapper.emitted('drill')).toEqual([[point]])
    wrapper.unmount()
  })

  it('切换至耗时且无有效分位观测时保留工具栏并展示空态提示', async () => {
    /** 不包含精确消息耗时分位的时间桶。 */
    const point = createPoint({
      stats: {
        jankEvents: 1,
        groupableEvents: 1,
        affectedSessions: 1,
        affectedDevices: 1,
        issueCount: 1,
        exactMessageDuration: { p50Ms: null, p90Ms: null, p99Ms: null },
        status: 'ok',
      },
    })
    const wrapper = mount(JankTrendChart, {
      props: { points: [point], interval: 'hour' },
    })
    await wrapper.vm.$nextTick()

    const buttons = wrapper.findAll('.trend-toolbar .segmented-control button')
    await buttons[2].trigger('click')

    expect(wrapper.find('.trend-toolbar .segmented-control').exists()).toBe(true)
    expect(wrapper.find('.jank-drill-select').exists()).toBe(false)
    expect(wrapper.find('.empty-state').text()).toBe('当前范围没有有效观测')
  })
})
