import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import MemoryLeakPathChain from './MemoryLeakPathChain.vue'

describe('MemoryLeakPathChain', () => {
  it('折叠并展开 11 个节点，以普通文本渲染引用并支持复制', async () => {
    const path = Array.from({ length: 11 }, (_, index) => ({
      reference: index === 0 ? '<script>alert(1)</script>' : `com.example.Node${index}`,
      referenceType: index === 10 ? 'INSTANCE_FIELD' : 'STATIC_FIELD', declaredClass: 'com.example.Owner',
    }))
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = mount(MemoryLeakPathChain, { props: { path, packageName: 'com.example' } })
    expect(wrapper.findAll('.chain-node')).toHaveLength(4)
    expect(wrapper.text()).toContain('展开中间 7 个节点')
    expect(wrapper.html()).toContain('&lt;script&gt;alert(1)&lt;/script&gt;')
    expect(wrapper.find('script').exists()).toBe(false)
    expect(wrapper.findAll('.chain-app').length).toBeGreaterThan(0)
    expect(wrapper.find('.chain-ref-code.truncated-id').exists()).toBe(true)
    expect(wrapper.find('.chain-copy button.copy-icon-button').exists()).toBe(true)
    await wrapper.find('.chain-copy button').trigger('click')
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('<script>alert(1)</script>'))
    await wrapper.find('.chain-collapsed button').trigger('click')
    expect(wrapper.findAll('.chain-node')).toHaveLength(11)
    expect(wrapper.findAll('.chain-node').map((node) => node.find('.chain-index').text())).toEqual(Array.from({ length: 11 }, (_, i) => String(i + 1)))
    await wrapper.find('.chain-collapsed button').trigger('click')
    expect(wrapper.findAll('.chain-node')).toHaveLength(4)
  })
})
