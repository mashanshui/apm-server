import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import TruncatedId from './TruncatedId.vue'

/**
 * 为元素构造可控的宽度与视口位置，用于在 jsdom 中测试溢出与气泡定位。
 *
 * @param el 目标 DOM 元素
 * @param metrics 模拟的滚动宽度、可视宽度与矩形位置
 */
function mockElementGeometry(
  el: HTMLElement,
  metrics: {
    scrollWidth: number
    clientWidth: number
    rect?: Partial<DOMRect>
  },
): void {
  Object.defineProperty(el, 'scrollWidth', { configurable: true, value: metrics.scrollWidth })
  Object.defineProperty(el, 'clientWidth', { configurable: true, value: metrics.clientWidth })
  const baseRect: DOMRect = {
    x: 200,
    y: 200,
    left: 200,
    top: 200,
    right: 320,
    bottom: 220,
    width: 120,
    height: 20,
    toJSON: () => ({}),
    ...metrics.rect,
  }
  vi.spyOn(el, 'getBoundingClientRect').mockReturnValue(baseRect)
}

describe('TruncatedId', () => {
  afterEach(() => {
    document.body.innerHTML = ''
    vi.restoreAllMocks()
  })

  it('未发生截断溢出时不弹出冗余气泡，且不渲染原生 title', async () => {
    /** 挂载短值组件。 */
    const wrapper = mount(TruncatedId, {
      props: { value: 'short-id' },
      attachTo: document.body,
    })
    const trigger = wrapper.get('code')
    mockElementGeometry(trigger.element as HTMLElement, { scrollWidth: 80, clientWidth: 120 })

    expect(trigger.attributes('title')).toBeUndefined()
    expect(trigger.text()).toBe('short-id')

    await trigger.trigger('mouseenter')
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    await trigger.trigger('focusin')
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    wrapper.unmount()
  })

  it('发生截断溢出时通过 Teleport 在顶层弹出深色气泡，并支持悬停、失焦与 Esc 关闭', async () => {
    /** 完整长标识样本。 */
    const fullId = 'f29e0a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1d2e3f4a5b6c7d8e9f'
    const wrapper = mount(TruncatedId, {
      props: { value: fullId },
      attachTo: document.body,
    })
    const trigger = wrapper.get('code')
    mockElementGeometry(trigger.element as HTMLElement, {
      scrollWidth: 360,
      clientWidth: 120,
      rect: { left: 300, right: 420, top: 240, bottom: 260, width: 120, height: 20 },
    })

    await trigger.trigger('mouseenter')
    const tooltip = document.body.querySelector('[role="tooltip"]') as HTMLElement | null
    expect(tooltip).not.toBeNull()
    expect(tooltip?.textContent?.trim()).toBe(fullId)
    expect(tooltip?.dataset.placement).toBe('top')
    expect(trigger.attributes('aria-describedby')).toBe(tooltip?.id)

    await trigger.trigger('mouseleave')
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    await trigger.trigger('focusin')
    expect(document.body.querySelector('[role="tooltip"]')).not.toBeNull()

    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await wrapper.vm.$nextTick()
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    wrapper.unmount()
  })

  it('靠近视口顶部时自动翻转到下方，并在水平边缘钳制坐标防越界', async () => {
    vi.stubGlobal('innerWidth', 1280)
    vi.stubGlobal('innerHeight', 840)

    const fullId = '11111111-2222-3333-4444-555555555555'
    const wrapper = mount(TruncatedId, {
      props: { value: fullId },
      attachTo: document.body,
    })
    const trigger = wrapper.get('code')
    mockElementGeometry(trigger.element as HTMLElement, {
      scrollWidth: 260,
      clientWidth: 100,
      rect: { left: 8, right: 108, top: 10, bottom: 30, width: 100, height: 20 },
    })

    await trigger.trigger('mouseenter')
    const tooltip = document.body.querySelector('[role="tooltip"]') as HTMLElement | null
    expect(tooltip).not.toBeNull()
    expect(tooltip?.dataset.placement).toBe('bottom')
    expect(Number.parseInt(tooltip?.style.left || '0', 10)).toBeGreaterThanOrEqual(12)

    wrapper.unmount()
    vi.unstubAllGlobals()
  })

  it('窗口滚动、值变更或卸载时立即关闭气泡，空值展示占位符且不可弹出', async () => {
    const wrapper = mount(TruncatedId, {
      props: { value: 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee' },
      attachTo: document.body,
    })
    const trigger = wrapper.get('code')
    mockElementGeometry(trigger.element as HTMLElement, { scrollWidth: 280, clientWidth: 110 })

    await trigger.trigger('mouseenter')
    expect(document.body.querySelector('[role="tooltip"]')).not.toBeNull()

    window.dispatchEvent(new Event('scroll'))
    await wrapper.vm.$nextTick()
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    await trigger.trigger('focusin')
    expect(document.body.querySelector('[role="tooltip"]')).not.toBeNull()

    await wrapper.setProps({ value: 'bbbbbbbb-cccc-dddd-eeee-ffffffffffff' })
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    await wrapper.setProps({ value: null })
    expect(trigger.text()).toBe('—')
    await trigger.trigger('mouseenter')
    expect(document.body.querySelector('[role="tooltip"]')).toBeNull()

    wrapper.unmount()
  })

  it('支持 button 标签渲染并透传点击事件', async () => {
    /** 记录点击回调。 */
    const onClick = vi.fn()
    const wrapper = mount(TruncatedId, {
      props: { value: 'device-1234567890', as: 'button', alwaysTooltip: true },
      attrs: { class: 'identity-link', onClick },
      attachTo: document.body,
    })
    const button = wrapper.get('button.identity-link')
    mockElementGeometry(button.element as HTMLElement, { scrollWidth: 100, clientWidth: 100 })

    await button.trigger('mouseenter')
    expect(document.body.querySelector('[role="tooltip"]')?.textContent?.trim()).toBe('device-1234567890')

    await button.trigger('click')
    expect(onClick).toHaveBeenCalledTimes(1)

    wrapper.unmount()
  })
})
