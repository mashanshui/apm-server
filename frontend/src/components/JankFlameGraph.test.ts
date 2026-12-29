import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import JankFlameGraph from './JankFlameGraph.vue'

describe('JankFlameGraph', () => {
  it('提供 SVG 节点提示和可访问树形替代内容', async () => {
    const wrapper = mount(JankFlameGraph, {
      props: {
        nodes: [
          {
            className: 'com.example.Main',
            methodName: 'render',
            estimatedDurationNs: 5_000_000,
            estimatedUnattributedDurationNs: 1_000_000,
            children: [],
          },
        ],
      },
    })
    expect(wrapper.get('svg').attributes('aria-label')).toBe('采样估算火焰图')
    expect(wrapper.get('title').text()).toContain('采样估算 5 ms')
    expect(wrapper.text()).toContain('可访问的树形替代内容')
    expect(wrapper.text()).not.toContain('CPU')
  })

  it('空数据不生成虚假矩形', () => {
    const wrapper = mount(JankFlameGraph, { props: { nodes: [] } })
    expect(wrapper.find('svg').exists()).toBe(false)
    expect(wrapper.text()).toContain('没有可展示的采样估算火焰图')
  })
})

it('聚焦显示完整路径、搜索着色与放大回退', async () => {
  // 可放大子路径。
  const node = {
    className: 'Demo',
    methodName: 'work',
    estimatedDurationNs: 10,
    estimatedUnattributedDurationNs: 0,
    children: [],
    applicationFrame: true,
  }
  // 使用自适应 SVG。
  const wrapper = mount(JankFlameGraph, { props: { nodes: [{ ...node, methodName: 'main', children: [node] }] } })
  await wrapper.get('input').setValue('work')
  expect(wrapper.findAll('.flame-svg rect')[1].attributes('fill')).toBe('var(--flame-match)')
  await wrapper.findAll('g')[1].trigger('focus')
  expect(wrapper.text()).toContain('Demo.main → Demo.work')
  // 键盘选中可复制完整路径，按钮采用统一复制图标 + 文案样式。
  expect(wrapper.find('.flame-selection button svg.copy-icon-svg').exists()).toBe(true)
  const writeText = vi.fn().mockResolvedValue(undefined)
  vi.stubGlobal('navigator', { clipboard: { writeText } })
  await wrapper.get('.flame-selection button').trigger('click')
  expect(writeText).toHaveBeenCalledWith('Demo.main → Demo.work')
  vi.unstubAllGlobals()
  await wrapper.findAll('g')[1].trigger('keydown', { key: 'Enter' })
  expect(wrapper.findAll('.flame-svg rect')).toHaveLength(1)
  expect(wrapper.get('.flame-selection strong').text()).toBe('Demo.main → Demo.work')
  await wrapper.get('.button').trigger('click')
  expect(wrapper.findAll('.flame-svg rect')).toHaveLength(2)
})
