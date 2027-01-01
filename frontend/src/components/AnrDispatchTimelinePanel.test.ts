import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { AnrDispatchTimeline } from '../types/anr'
import AnrDispatchTimelinePanel from './AnrDispatchTimelinePanel.vue'

/** 构造同时包含 300 ms 短消息组、200 ms 边界短消息、间隔、长消息和执行中消息的现场。 */
function timeline(): AnrDispatchTimeline {
  return { status: 'ok', reasons: [], truncated: false, capturedAt: 1234, history: [
    { type: 'short_group', startOffsetUs: -1_200_000, endOffsetUs: -850_000, wallTimeUs: 300_000, cpuTimeMs: 0, count: 2 },
    { type: 'short_group', startOffsetUs: -850_000, endOffsetUs: -650_000, wallTimeUs: 200_000, cpuTimeMs: 5, count: 1 },
    { type: 'dispatch_gap', startOffsetUs: -650_000, endOffsetUs: -500_000, wallTimeUs: 150_000, count: 0 },
    { type: 'long_message', startOffsetUs: -500_000, endOffsetUs: -200_000, wallTimeUs: 300_000, cpuTimeMs: 20,
      count: 1, handler: '<script>unsafe</script>', callback: 'example.Callback' },
  ], running: { type: 'running', startOffsetUs: -200_000, wallTimeUs: 200_000, count: 1 } }
}

enableAutoUnmount(afterEach)

describe('ANR 消息调度时序图', () => {
  /** 文字和图标共用一个可聚焦的悬停区域。 */
  it('时序图说明关联耗时提示并支持键盘聚焦', () => {
    /** 包含调度记录的面板。 */
    const wrapper = mount(AnrDispatchTimelinePanel, { props: { timeline: timeline(), active: true } })
    /** 说明文字与图标的公共容器。 */
    const help = wrapper.get('.dispatch-explanation')
    /** 说明区域对应的提示。 */
    const tooltip = help.get('[role="tooltip"]')
    expect(help.attributes('tabindex')).toBe('0')
    expect(help.attributes('aria-describedby')).toBe(tooltip.attributes('id'))
    expect(tooltip.text()).toContain('Wall')
  })

  /** 卡片与默认展开的真实时间刻度均定位到采样点，筛选保留原坐标且排除 200 ms 短消息。 */
  it('按顺序展示消息卡片并保留筛选前的时间坐标', async () => {
    const wrapper = mount(AnrDispatchTimelinePanel, { attachTo: document.body, props: { timeline: timeline(), active: false } })
    const scroller = wrapper.get('.dispatch-scroll').element as HTMLDivElement
    const axisScroller = wrapper.get('.axis-scroll').element as HTMLDivElement
    const details = wrapper.get('.dispatch-scale').element as HTMLDetailsElement
    Object.defineProperty(scroller, 'scrollWidth', { configurable: true, value: 1400 })
    Object.defineProperty(scroller, 'clientWidth', { configurable: true, value: 400 })
    Object.defineProperty(axisScroller, 'scrollWidth', { configurable: true, value: 960 })
    await wrapper.setProps({ active: true })
    await flushPromises()
    expect(details.open).toBe(true)
    expect(scroller.scrollLeft).toBe(1400)
    expect(axisScroller.scrollLeft).toBe(960)
    expect(wrapper.findAll('.dispatch-card').map(card => card.get('.card-number').text())).toEqual(['1', '2', '3', '4', 'ANR'])
    await wrapper.get('[aria-label="向前回看"]').trigger('click')
    expect(scroller.scrollLeft).toBe(1100)
    const marker = wrapper.get('.dispatch-marker.type-long_message')
    const style = marker.attributes('style')
    const sample = wrapper.get('.sample-line').element
    await wrapper.get('input[type="checkbox"]').setValue(true)
    expect(marker.attributes('style')).toBe(style)
    expect(wrapper.get('.sample-line').element).toBe(sample)
    const shortMarkers = wrapper.findAll('.dispatch-marker.type-short_group')
    expect(shortMarkers).toHaveLength(2)
    expect(shortMarkers.every(item => (item.element as HTMLElement).style.display === 'none')).toBe(true)
    expect(wrapper.findAll('.dispatch-card').map(card => card.get('.card-number').text())).toEqual(['4', 'ANR'])
    expect(wrapper.get('.dispatch-card.type-long_message').attributes('data-start')).toBe('-500000')
    await marker.trigger('focus')
    expect(marker.attributes('aria-describedby')).toBe(wrapper.get('.dispatch-popover[role="tooltip"]').attributes('id'))
  })

  /** 卡片在指针和键盘操作时展示安全的详细信息。 */
  it('显示详情浮层并区分 CPU 真零和缺失', async () => {
    const wrapper = mount(AnrDispatchTimelinePanel, { attachTo: document.body, props: { timeline: timeline(), active: true,
      message: 'queue head', messageWhenMillis: -42 } })
    expect(wrapper.text()).toContain('已逾期 42 ms')
    const short = wrapper.get('.dispatch-card.type-short_group')
    await short.trigger('mouseenter')
    expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('消息 CPU 时间 (ms)0')
    expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('消息个数2')
    expect(short.attributes('aria-describedby')).toBe(wrapper.get('.dispatch-popover[role="tooltip"]').attributes('id'))
    const long = wrapper.get('.dispatch-card.type-long_message')
    await long.trigger('focus')
    expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('<script>unsafe</script>')
    expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('example.Callback')
    expect(wrapper.find('script').exists()).toBe(false)
    await wrapper.get('.dispatch-card.type-running').trigger('focus')
    expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('消息 CPU 时间 (ms)未采集')
    await wrapper.get('.dispatch-card.type-running').trigger('keydown.esc')
    expect(wrapper.find('.dispatch-popover[role="tooltip"]').exists()).toBe(false)
    await wrapper.setProps({ messageWhenMillis: 42 })
    expect(wrapper.text()).toContain('距离计划时间 42 ms')
    await wrapper.setProps({ messageWhenMillis: null })
    expect(wrapper.text()).toContain('时间差未采集')
  })

  /** 非法 CPU 值在卡片和详情中均不能冒充有效采样。 */
  it.each([-1, 0.5, Number.NaN, Number.POSITIVE_INFINITY, Number.MAX_SAFE_INTEGER + 1])(
    '将非法 CPU 值 %s 显示为未采集', async value => {
      /** 将非法值放入已完成消息，保留其余有效现场。 */
      const sample = timeline()
      sample.history[0].cpuTimeMs = value
      /** 检查卡片和键盘可访问的详情使用同一口径。 */
      const wrapper = mount(AnrDispatchTimelinePanel, { attachTo: document.body, props: { timeline: sample, active: true } })
      /** 含有待验证 CPU 值的第一条卡片。 */
      const card = wrapper.get('.dispatch-card.type-short_group')
      expect(card.text()).toContain('CPU未采集')
      await card.trigger('focus')
      expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('消息 CPU 时间 (ms)未采集')
    },
  )

  /** 指针可以从卡片移动到浮层查看和复制较长标识。 */
  it('允许指针进入详情浮层并在离开后关闭', async () => {
    vi.useFakeTimers()
    try {
      const wrapper = mount(AnrDispatchTimelinePanel, { attachTo: document.body, props: { timeline: timeline(), active: false } })
      await wrapper.get('.dispatch-card.type-long_message').trigger('mouseenter')
      await wrapper.get('.dispatch-card.type-long_message').trigger('mouseleave')
      await wrapper.get('.dispatch-popover[role="tooltip"]').trigger('mouseenter')
      vi.advanceTimersByTime(200)
      expect(wrapper.find('.dispatch-popover[role="tooltip"]').exists()).toBe(true)
      await wrapper.get('.popover-content').trigger('scroll')
      expect(wrapper.find('.dispatch-popover[role="tooltip"]').exists()).toBe(true)
      await wrapper.get('.dispatch-popover[role="tooltip"]').trigger('mouseleave')
      expect(wrapper.find('.dispatch-popover[role="tooltip"]').exists()).toBe(false)
    } finally {
      vi.useRealTimers()
    }
  })

  /** 旧事件、不可用、部分采集和成功空记录分别给出状态。 */
  it('区分缺省、不可用和部分采集', async () => {
    const wrapper = mount(AnrDispatchTimelinePanel, { props: { timeline: null, active: true } })
    expect(wrapper.text()).toContain('该事件没有消息调度数据')
    await wrapper.setProps({ timeline: { status: 'unavailable', reasons: ['snapshot_busy'], truncated: false, history: [] } })
    expect(wrapper.text()).toContain('采样时记录器正忙')
    expect(wrapper.text()).toContain('未取得可展示的调度快照')
    await wrapper.setProps({ timeline: { status: 'partial', reasons: ['coverage_gap', 'size_limit'], truncated: true,
      history: [], running: null } })
    expect(wrapper.text()).toContain('存在已知采集缺口')
    expect(wrapper.text()).toContain('已截断')
    expect(wrapper.text()).toContain('采样范围内没有观察到消息')
    await wrapper.setProps({ timeline: { status: 'ok', reasons: [], truncated: false, history: [] } })
    expect(wrapper.text()).toContain('采集成功')
  })

  /** 微小记录可通过完整卡片和时间轴热区访问。 */
  it('让过短记录可通过键盘选择', async () => {
    const short = timeline()
    short.history = [{ type: 'short_group', startOffsetUs: -2, endOffsetUs: -1, wallTimeUs: 1, count: 1 }]
    short.running = null
    const wrapper = mount(AnrDispatchTimelinePanel, { attachTo: document.body, props: { timeline: short, active: true } })
    expect(wrapper.get('.dispatch-marker').attributes('style')).toContain('width: 14px')
    const card = wrapper.get('.dispatch-card')
    await card.trigger('focus')
    expect(wrapper.get('.dispatch-popover[role="tooltip"]').text()).toContain('0.001')
    expect(card.element.tagName).toBe('BUTTON')
    await wrapper.get('input[type="checkbox"]').setValue(true)
    expect(wrapper.text()).toContain('当前没有长耗时消息')
    expect(wrapper.find('.dispatch-popover[role="tooltip"]').exists()).toBe(false)
  })
})
