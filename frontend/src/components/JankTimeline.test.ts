import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import JankTimeline from './JankTimeline.vue'

describe('JankTimeline', () => {
  it('分开绘制覆盖和空洞，并从堆栈字典展示实际帧', async () => {
    const wrapper = mount(JankTimeline, {
      props: {
        exactMessageDurationNs: 12_000_000,
        slices: [
          { startOffsetNs: 0, endOffsetNs: 4_000_000, durationNs: 4_000_000, stackId: 'stack-1', covered: true },
          {
            startOffsetNs: 4_000_000,
            endOffsetNs: 8_000_000,
            durationNs: 4_000_000,
            stackId: null,
            covered: false,
          },
        ],
        stackDictionary: {
          'stack-1': [
            {
              className: 'com.example.Feed',
              methodName: 'bind',
              fileName: 'Feed.kt',
              lineNumber: 42,
              applicationFrame: true,
            },
          ],
        },
      },
    })

    expect(wrapper.findAll('.timeline-covered')).toHaveLength(1)
    expect(wrapper.findAll('.timeline-gap')).toHaveLength(1)
    await wrapper.get('.timeline-covered').trigger('click')
    expect(wrapper.text()).toContain('com.example.Feed.bind')
    expect(wrapper.text()).toContain('Feed.kt:42')
    expect(wrapper.get('.frame-app').text()).toBe('APP')
    expect(wrapper.find('.stack-viewer .segmented-control').exists()).toBe(false)
    expect(wrapper.get('.stack-wrap-toggle').attributes('aria-pressed')).toBe('true')
    await wrapper.get('.timeline-gap').trigger('click')
    expect(wrapper.text()).toContain('此区间没有成功采样，不分配给任何方法')
  })

  it('没有时间片时展示明确空状态', () => {
    const wrapper = mount(JankTimeline, { props: { slices: [], stackDictionary: {}, exactMessageDurationNs: 0 } })
    expect(wrapper.text()).toContain('没有可展示的采样时间片')
  })
})

it('相邻同栈合并保留原始点，空洞断开，允许缩放和拖动', async () => {
  // 原始索引不能重排。
  const wrapper = mount(JankTimeline, {
    props: {
      matches: ['s'],
      exactMessageDurationNs: 4,
      stackDictionary: {},
      slices: [0, 1, 2, 3].map((i) => ({
        startOffsetNs: i,
        endOffsetNs: i + 1,
        durationNs: 1,
        covered: i !== 2,
        stackId: i === 2 ? null : 's',
      })),
    },
  })
  await wrapper.get('[type=checkbox]').setValue(true)
  expect(wrapper.findAll('.timeline-covered')).toHaveLength(2)
  expect(wrapper.findAll('option')).toHaveLength(3)
  await wrapper.get('select').setValue('3')
  await wrapper.get('[type=range]').setValue('4')
  expect(wrapper.get('.timeline-track').attributes('style')).toContain('400%')
  // 拖动滚动区域。
  const scroller = wrapper.get('.timeline-scroll')
  await scroller.trigger('pointerdown', { clientX: 100 })
  await scroller.trigger('pointermove', { clientX: 30, buttons: 1 })
  expect(scroller.element.scrollLeft).toBe(70)
})
