import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AppSelect from './AppSelect.vue'

/** 基础角色测试选项。 */
const ROLE_OPTIONS = [
  { value: 'OWNER', label: '所有者' },
  { value: 'ADMIN', label: '管理员' },
  { value: 'DEVELOPER', label: '开发者' },
  { value: 'VIEWER', label: '查看者' },
]

describe('AppSelect', () => {
  it('默认展示当前选中项文案，点击展开后可切换选项并收起菜单', async () => {
    const wrapper = mount(AppSelect, {
      props: {
        modelValue: 'VIEWER',
        options: ROLE_OPTIONS,
        ariaLabel: '分配角色',
      },
      attachTo: document.body,
    })

    const trigger = wrapper.get('button.app-select-trigger')
    expect(trigger.text()).toBe('查看者')
    expect(trigger.attributes('aria-expanded')).toBe('false')

    await trigger.trigger('click')
    expect(trigger.attributes('aria-expanded')).toBe('true')

    const options = document.body.querySelectorAll('.app-select-option')
    expect(options).toHaveLength(4)
    expect(options[3].getAttribute('aria-selected')).toBe('true')

    ;(options[1] as HTMLButtonElement).click()
    await wrapper.vm.$nextTick()

    expect(wrapper.emitted('update:modelValue')).toEqual([['ADMIN']])
    expect(wrapper.emitted('change')).toEqual([['ADMIN']])
    expect(trigger.attributes('aria-expanded')).toBe('false')
    wrapper.unmount()
  })

  it('支持键盘方向键导航、回车确认与 Esc 关闭', async () => {
    const wrapper = mount(AppSelect, {
      props: {
        modelValue: 'OWNER',
        options: ROLE_OPTIONS,
        ariaLabel: '分配角色',
      },
      attachTo: document.body,
    })

    const trigger = wrapper.get('button.app-select-trigger')
    await trigger.trigger('keydown', { key: 'ArrowDown' })
    expect(trigger.attributes('aria-expanded')).toBe('true')

    await trigger.trigger('keydown', { key: 'ArrowDown' })
    await trigger.trigger('keydown', { key: 'Enter' })
    expect(wrapper.emitted('update:modelValue')).toEqual([['ADMIN']])
    expect(trigger.attributes('aria-expanded')).toBe('false')

    await trigger.trigger('keydown', { key: 'ArrowDown' })
    await trigger.trigger('keydown', { key: 'Escape' })
    expect(trigger.attributes('aria-expanded')).toBe('false')
    wrapper.unmount()
  })

  it('禁用状态下无法展开菜单', async () => {
    const wrapper = mount(AppSelect, {
      props: {
        modelValue: 'VIEWER',
        options: ROLE_OPTIONS,
        disabled: true,
      },
      attachTo: document.body,
    })

    const trigger = wrapper.get('button.app-select-trigger')
    await trigger.trigger('click')
    expect(trigger.attributes('aria-expanded')).toBe('false')
    expect(document.body.querySelectorAll('.app-select-option')).toHaveLength(0)
    wrapper.unmount()
  })
})
