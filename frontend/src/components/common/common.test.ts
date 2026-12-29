import { mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import AppButton from './AppButton.vue'
import AppDialog from './AppDialog.vue'
import AppBadge from './AppBadge.vue'

/** 普通按钮透传原生属性，禁用期间不能重复触发。 */
it('按钮保留单个原生根节点与事件', async () => {
  /** 模拟调用方点击处理器。 */
  const click = vi.fn()
  /** 初始未指定类型，防止触发表单提交。 */
  const button = mount(AppButton, {
    props: { variant: 'quiet', size: 'lg' },
    attrs: { 'aria-label': '随机生成', onClick: click },
    slots: { default: '生成' },
  })
  expect(button.element.tagName).toBe('BUTTON')
  expect(button.attributes()).toMatchObject({ type: 'button', 'aria-label': '随机生成' })
  expect(button.classes()).toEqual(['button', 'button-quiet', 'button-lg'])
  expect(button.text()).toBe('生成')
  await button.trigger('click')
  await button.setProps({ disabled: true })
  await button.trigger('click')
  expect(click).toHaveBeenCalledTimes(1)
})

/** 原生提交和 Esc 关闭分别只发送一个事件。 */
it('表单弹窗保留标题、提交和关闭行为', async () => {
  /** 操作完成后标题可变化，无障碍名称保持原值。 */
  const dialog = mount(AppDialog, {
    props: { title: '创建用户', form: true, closeOnBackdrop: true },
    slots: { title: '创建用户成功', actions: '<button type="submit">确认</button>' },
  })
  /** 表单根节点供键盘和原生提交使用。 */
  const form = dialog.get('form')
  expect(form.attributes()).toMatchObject({ role: 'dialog', 'aria-modal': 'true', 'aria-label': '创建用户', novalidate: '' })
  expect(form.get('h2').text()).toBe('创建用户成功')
  await form.trigger('submit')
  expect(dialog.emitted('submit')).toHaveLength(1)
  await form.trigger('click')
  expect(dialog.emitted('dismiss')).toBeUndefined()
  await form.get('button').trigger('keydown', { key: 'Escape' })
  expect(dialog.emitted('dismiss')).toHaveLength(1)
  await dialog.trigger('click')
  expect(dialog.emitted('dismiss')).toHaveLength(2)
})

/** 移除成员场景的遮罩不能关闭确认框。 */
it('确认弹窗不创建表单，默认忽略遮罩点击', async () => {
  /** 不开启遮罩关闭。 */
  const dialog = mount(AppDialog, { props: { title: '移除成员' } })
  expect(dialog.get('section[role="dialog"] h2').text()).toBe('移除成员')
  expect(dialog.find('form').exists()).toBe(false)
  await dialog.trigger('click')
  expect(dialog.emitted('dismiss')).toBeUndefined()
})

/** 标签不承担状态判断或文案转换。 */
it('标签保持中性、语义色与单行约束', async () => {
  /** 业务仍可以追加专用类。 */
  const badge = mount(AppBadge, { attrs: { class: 'verification' }, slots: { default: '待核实' } })
  expect(badge.classes()).toEqual(['badge', 'verification'])
  for (const tone of ['success', 'warning', 'danger', 'primary'] as const) {
    await badge.setProps({ tone, singleLine: true })
    expect(badge.classes()).toEqual(['badge', 'badge-' + tone, 'badge-single-line', 'verification'])
    expect(badge.text()).toBe('待核实')
  }
})
