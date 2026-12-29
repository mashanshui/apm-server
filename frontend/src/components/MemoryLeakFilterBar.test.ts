import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import MemoryLeakFilterBar from './MemoryLeakFilterBar.vue'
import type { MemoryLeakFilterForm } from '../types/memoryLeak'

/** 构造默认内存泄漏筛选参数。 */
function createFilters(overrides: Partial<MemoryLeakFilterForm> = {}): MemoryLeakFilterForm {
  const now = new Date()
  const from = new Date(now.getTime() - 24 * 3_600_000)
  return {
    from: from.toISOString(),
    to: now.toISOString(),
    appVersion: '4.12.0',
    deviceModel: '',
    processName: '',
    scene: '',
    manufacturer: '',
    sdkInt: '',
    dumpReason: '',
    anonymousDeviceId: '',
    signature: '',
    keyword: '',
    interval: 'hour',
    sort: 'lastOccurredAt',
    order: 'desc',
    page: 3,
    pageSize: 20,
    trendMetric: 'occurrences',
    ...overrides,
  }
}

describe('MemoryLeakFilterBar', () => {
  it('展示最近 24 小时 / 7 天 / 30 天快捷时间条并在点击后重置页码提交', async () => {
    const wrapper = mount(MemoryLeakFilterBar, {
      props: {
        modelValue: createFilters(),
      },
    })

    const buttons = wrapper.findAll('.time-range-bar button')
    expect(buttons.map((b) => b.text())).toEqual(['最近 24 小时', '最近 7 天', '最近 30 天'])
    expect(buttons[0].attributes('aria-pressed')).toBe('true')

    await buttons[1].trigger('click')
    const submitted = wrapper.emitted('submit')
    expect(submitted).toHaveLength(1)
    const next = submitted![0][0] as MemoryLeakFilterForm
    expect(next.page).toBe(1)
    expect(next.appVersion).toBe('4.12.0')
    const spanHours = (Date.parse(next.to) - Date.parse(next.from)) / 3_600_000
    expect(Math.round(spanHours)).toBe(24 * 7)
  })
})
