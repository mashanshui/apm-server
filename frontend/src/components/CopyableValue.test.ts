import { mount, flushPromises } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import CopyableValue from './CopyableValue.vue'

/** 父行不会收到按钮事件，旧操作即使迟到也无反馈。 */
it('隔离键盘与点击，保留授权全文并忽略过期回调', async () => {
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
  const wrapper = mount(CopyableValue, { props: { value, label: '签名' } })
  /** 外层可跳转的行。 */
  const row = document.createElement('div')
  expect(wrapper.get('button').attributes('title')).toBe(value)
  await wrapper.get('button').trigger('mouseenter')
  await wrapper.get('button').trigger('focus')
  expect(wrapper.find('.full-value').exists()).toBe(false)
  row.append(wrapper.element)
  row.onclick = row.onkeydown = open
  await wrapper.get('button').trigger('keydown', { key: 'Enter' })
  await wrapper.get('button').trigger('click')
  expect(open).not.toHaveBeenCalled()
  expect(writeText).toHaveBeenCalledWith(value)
  await wrapper.setProps({ value: '新值' })
  finish()
  await flushPromises()
  expect(wrapper.text()).not.toContain('已复制')
  writeText.mockRejectedValueOnce(new Error())
  await wrapper.get('button').trigger('click')
  await flushPromises()
  expect(wrapper.get('.full-value.fallback').text()).toBe('新值')
  await wrapper.setProps({ value: null })
  expect(wrapper.get('button').attributes('disabled')).toBeDefined()
  expect(wrapper.find('.full-value').exists()).toBe(false)
  wrapper.unmount()
  vi.unstubAllGlobals()
})
