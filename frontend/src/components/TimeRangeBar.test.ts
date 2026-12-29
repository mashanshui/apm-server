import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import TimeRangeBar from './TimeRangeBar.vue'

describe('TimeRangeBar', () => {
  it('渲染默认 24 小时、7 天、30 天分段胶囊并按当前时间窗高亮激活态', () => {
    const now = Date.now()
    const wrapper = mount(TimeRangeBar, {
      props: {
        from: new Date(now - 7 * 24 * 3_600_000).toISOString(),
        to: new Date(now).toISOString(),
      },
    })
    const buttons = wrapper.findAll('button.time-range-pill')
    expect(buttons.map((btn) => btn.text())).toEqual(['最近 24 小时', '最近 7 天', '最近 30 天'])
    expect(buttons[0].attributes('aria-pressed')).toBe('false')
    expect(buttons[1].attributes('aria-pressed')).toBe('true')
    expect(buttons[1].classes()).toContain('is-active')
    expect(buttons[2].attributes('aria-pressed')).toBe('false')
  })

  it('当用户选择自定义历史时间段时不误高亮任何预设', () => {
    const wrapper = mount(TimeRangeBar, {
      props: {
        from: '2025-01-01T00:00:00.000Z',
        to: '2025-01-03T00:00:00.000Z',
      },
    })
    const pressed = wrapper.findAll('button[aria-pressed="true"]')
    expect(pressed).toHaveLength(0)
  })

  it('点击预设按钮后发出精确起止时间与预设键', async () => {
    const wrapper = mount(TimeRangeBar)
    await wrapper.findAll('button')[0].trigger('click')
    const emitted = wrapper.emitted('select')
    expect(emitted).toHaveLength(1)
    const payload = emitted![0][0] as { key: string; hours: number; from: string; to: string }
    expect(payload.key).toBe('24h')
    expect(payload.hours).toBe(24)
    expect(new Date(payload.to).getTime() - new Date(payload.from).getTime()).toBe(24 * 3_600_000)
  })
})
