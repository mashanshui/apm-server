import { mount, flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import CopyableValue from './CopyableValue.vue'

describe('CopyableValue', () => {
  afterEach(() => {
    document.body.innerHTML = ''
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('隔离键盘与点击，带值模式组合 TruncatedId 不做 6…5 硬截断，并忽略过期回调', async () => {
    /** 延迟完成的剪贴板。 */
    let finish!: () => void
    /** 完整授权样本。 */
    const value = '0123456789'.repeat(6)
    /** 模拟剪贴板写入。 */
    const writeText = vi.fn(() => new Promise<void>(resolve => { finish = resolve }))
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    /** 模拟父行。 */
    const open = vi.fn()
    /** 复制控件。 */
    const wrapper = mount(CopyableValue, {
      props: { value, label: '签名' },
      attachTo: document.body,
    })
    /** 外层可跳转的行。 */
    const row = document.createElement('div')
    const button = wrapper.get('button')
    const code = wrapper.get('code.truncated-id')

    expect(code.text()).toBe(value)
    expect(code.text()).not.toContain('…')
    expect(button.attributes('title')).toBeUndefined()
    expect(button.attributes('aria-label')).toBe('复制签名')
    expect(wrapper.find('.full-value').exists()).toBe(false)

    row.append(wrapper.element)
    row.onclick = row.onkeydown = open
    await button.trigger('keydown', { key: 'Enter' })
    await button.trigger('click')
    expect(open).not.toHaveBeenCalled()
    expect(writeText).toHaveBeenCalledWith(value)

    await wrapper.setProps({ value: '新值' })
    finish()
    await flushPromises()
    expect(wrapper.find('[role="status"]').exists()).toBe(false)

    writeText.mockRejectedValueOnce(new Error('denied'))
    await button.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('复制签名失败')
    expect(wrapper.get('.full-value.fallback').text()).toBe('新值')
    expect(wrapper.emitted('failed')?.[0]).toEqual(['新值'])

    await wrapper.setProps({ value: null })
    expect(button.attributes('disabled')).toBeDefined()
    expect(wrapper.find('.full-value').exists()).toBe(false)
    expect(wrapper.get('code.truncated-id').text()).toBe('—')
    wrapper.unmount()
  })

  it('行内纯图标模式支持深色悬浮提示、成功后切绿色对勾并自动复位', async () => {
    vi.useFakeTimers()
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })

    const wrapper = mount(CopyableValue, {
      props: { buttonOnly: true, label: '事件 ID', value: 'evt-123456' },
      attachTo: document.body,
    })
    const button = wrapper.get('button.copy-icon-button')

    await button.trigger('mouseenter')
    const tooltip = document.body.querySelector('[role="tooltip"]')
    expect(tooltip?.textContent?.trim()).toBe('复制事件 ID')

    await button.trigger('click')
    await flushPromises()

    expect(button.classes()).toContain('is-copied')
    expect(wrapper.find('.copy-icon-check').exists()).toBe(true)
    expect(wrapper.get('[role="status"]').text()).toBe('已复制事件 ID')
    expect(document.body.querySelector('[role="tooltip"]')?.textContent?.trim()).toBe('已复制事件 ID')
    expect(wrapper.emitted('copied')?.[0]).toEqual(['evt-123456'])

    vi.advanceTimersByTime(2000)
    await wrapper.vm.$nextTick()
    expect(button.classes()).not.toContain('is-copied')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    expect(document.body.querySelector('[role="tooltip"]')?.textContent?.trim()).toBe('复制事件 ID')

    await button.trigger('mouseleave')
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()
    wrapper.unmount()
  })

  it('图标 + 文案模式支持 button / primary / link 变体且保留复制反馈', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })

    const wrapper = mount(CopyableValue, {
      props: {
        buttonOnly: true,
        showLabel: true,
        label: 'Key',
        buttonText: '复制 Key',
        variant: 'primary',
        value: 'secret-key-001',
      },
      attachTo: document.body,
    })

    const button = wrapper.get('button')
    expect(button.classes()).toContain('button-primary')
    expect(button.classes()).toContain('copy-label-button')
    expect(button.text()).toContain('复制 Key')
    expect(button.find('svg.copy-icon-svg').exists()).toBe(true)

    await button.trigger('click')
    await flushPromises()
    expect(button.text()).toContain('已复制')
    expect(wrapper.get('[role="status"]').text()).toBe('已复制Key')

    await wrapper.setProps({ variant: 'link', buttonText: '复制详情链接' })
    expect(button.classes()).toContain('link-button')
    expect(button.text()).toContain('复制详情链接')
    wrapper.unmount()
  })
})
