import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import HelpPopover from './HelpPopover.vue'

describe('HelpPopover', () => {
  it('renders description, recommended range, allowed range, and default value when open', async () => {
    const wrapper = mount(HelpPopover, {
      props: {
        fieldId: 'memoryLeak-heapThreshold',
        label: 'Java 堆占比阈值',
        description: '达到该比例时触发 KOOM 堆分析',
        recommendedRange: '建议 0.80 ~ 0.90',
        allowedRangeText: '0.5 ~ 0.98',
        defaultValueText: '0.9',
        open: false,
      },
      attachTo: document.body,
    })

    expect(wrapper.find('[role="dialog"]').exists()).toBe(false)
    await wrapper.find('button.help-trigger').trigger('click')
    expect(wrapper.emitted('toggle')).toHaveLength(1)

    await wrapper.setProps({ open: true })
    const dialog = wrapper.find('[role="dialog"]')
    expect(dialog.exists()).toBe(true)
    expect(dialog.text()).toContain('达到该比例时触发 KOOM 堆分析')
    expect(dialog.text()).toContain('建议 0.80 ~ 0.90')
    expect(dialog.text()).toContain('0.5 ~ 0.98')
    expect(dialog.text()).toContain('0.9')

    // 点击外部关闭
    document.body.click()
    expect(wrapper.emitted('close')).toHaveLength(1)

    // 按 Esc 关闭
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    expect(wrapper.emitted('close')).toHaveLength(2)

    wrapper.unmount()
  })
})
