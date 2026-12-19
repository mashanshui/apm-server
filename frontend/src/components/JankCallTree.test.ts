import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import JankCallTree from './JankCallTree.vue'

describe('JankCallTree', () => {
  it('递归展示有限字段，所有层级默认展开且仍可手动折叠', async () => {
    const longName = 'veryLongMethodName'.repeat(12)
    const wrapper = mount(JankCallTree, {
      attachTo: document.body,
      props: {
        nodes: [
          {
            className: 'com.example.Root',
            methodName: 'run',
            estimatedDurationNs: 10_000_000,
            estimatedUnattributedDurationNs: 1_000_000,
            children: [
              {
                className: 'com.example.Child',
                methodName: longName,
                estimatedDurationNs: 8_000_000,
                estimatedUnattributedDurationNs: 2_000_000,
                children: [
                  {
                    className: 'com.example.Deep',
                    methodName: 'work',
                    estimatedDurationNs: 4_000_000,
                    estimatedUnattributedDurationNs: 1_000_000,
                    children: [
                      {
                        className: 'com.example.Hidden',
                        methodName: 'leaf',
                        estimatedDurationNs: 2_000_000,
                        estimatedUnattributedDurationNs: 2_000_000,
                        children: [],
                      },
                    ],
                  },
                ],
              },
            ],
          },
        ],
      },
    })

    expect(wrapper.text()).toContain(longName)
    expect(wrapper.text()).toContain('com.example.Hidden.leaf')
    const toggles = wrapper.findAll('.tree-toggle')
    expect(toggles.every((toggle) => toggle.attributes('aria-expanded') === 'true')).toBe(true)
    ;(toggles[2].element as HTMLElement).focus()
    expect(document.activeElement).toBe(toggles[2].element)
    await toggles[2].trigger('click')
    expect(wrapper.text()).not.toContain('com.example.Hidden.leaf')
    expect(toggles[2].attributes('aria-expanded')).toBe('false')
    await toggles[2].trigger('click')
    expect(wrapper.text()).toContain('com.example.Hidden.leaf')
    expect(wrapper.text()).not.toContain('.java:')
    wrapper.unmount()
  })

  it('空树展示明确状态', () => {
    const wrapper = mount(JankCallTree, { props: { nodes: [] } })
    expect(wrapper.text()).toContain('没有可展示的采样估算调用树')
  })
})

it('按估算排序，过滤保留祖先，显示比例和三态归属', async () => {
  // 非业务祖先包含可定位业务帧。
  const child = {
    className: 'Demo',
    methodName: 'work',
    estimatedDurationNs: 5,
    estimatedUnattributedDurationNs: 0,
    children: [],
    applicationFrame: true,
    stackIds: ['s'],
  }
  // 同级顺序与输入相反。
  const wrapper = mount(JankCallTree, {
    props: {
      covered: 10,
      nodes: [
        { ...child, methodName: 'idle', applicationFrame: false },
        { ...child, methodName: 'parent', applicationFrame: null, estimatedDurationNs: 8, children: [child] },
      ],
    },
  })
  expect(wrapper.findAll('.method')[0].text()).toContain('parent')
  expect(wrapper.text()).toContain('未知')
  expect(wrapper.text()).toContain('50.0%')
  await wrapper.get('[type=checkbox]').setValue(true)
  expect(wrapper.text()).not.toContain('idle')
  expect(wrapper.text()).toContain('parent')
  // 复制完整祖先链。
  const writeText = vi.fn()
  vi.stubGlobal('navigator', { clipboard: { writeText } })
  await wrapper
    .findAll('button')
    .filter((b) => b.text() === '复制路径')
    .at(-1)!
    .trigger('click')
  expect(writeText).toHaveBeenCalledWith('Demo.parent → Demo.work')
  vi.unstubAllGlobals()
  await wrapper.get('.business').trigger('click')
  expect(wrapper.emitted('locate')?.[0]).toEqual([['s']])
  await wrapper.get('input').setValue('missing')
  expect(wrapper.text()).toContain('无匹配')
})
