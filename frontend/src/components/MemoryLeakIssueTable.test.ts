import { describe, expect, it } from 'vitest'
import { mount, RouterLinkStub } from '@vue/test-utils'
import MemoryLeakIssueTable from './MemoryLeakIssueTable.vue'

const issue = {
  signature: 'sig-<x>', leakClass: 'com.example.<Activity>', leakReason: 'Activity Leak', gcRoot: 'thread <main>',
  path: [{ reference: 'owner<one>', referenceType: 'field', declaredClass: 'Holder' }, { reference: 'array[0]', referenceType: 'array' }],
  lastOccurredAt: '2026-01-01T00:00:00Z', occurrences: 3, occurrenceRatio: 0.75, affectedDevices: 2, deviceRatio: 1, versions: ['1.0.0'],
}

describe('MemoryLeakIssueTable', () => {
  it('展开长引用链并按普通文本渲染特殊字符，不展示无来源内存量', async () => {
    const query = { from: '2026-01-01T00:00:00Z', page: '2', sort: 'occurrences', keyword: 'value' }
    const wrapper = mount(MemoryLeakIssueTable, { props: { issues: [issue], total: 1, page: 1, pageSize: 20, appId: 'app-1', query }, global: { stubs: { RouterLink: RouterLinkStub } } })
    expect(wrapper.getComponent(RouterLinkStub).props('to')).toEqual({ name: 'memory-leak-issue-detail', params: { appId: 'app-1', signature: issue.signature }, query })
    expect(wrapper.find('.memory-leak-issue-cell details').exists()).toBe(false)
    expect(wrapper.get('.memory-leak-issue-cell strong').attributes('title')).toBe(issue.leakClass)
    expect(wrapper.get('.memory-leak-issue-cell strong').text()).toBe('<Activity>')
    expect(wrapper.html()).toContain('&lt;Activity&gt;')
    expect(wrapper.text()).toContain('75.0%')
    expect(wrapper.text()).not.toMatch(/retained|最大泄漏内存|P50/)
    await wrapper.find('.memory-leak-path-cell .link-button').trigger('click')
    expect(wrapper.text()).toContain('owner<one>')
    expect(wrapper.text()).toContain('array[0]')
    expect(wrapper.findAll('.memory-leak-expanded-row')).toHaveLength(1)
    await wrapper.find('.memory-leak-path-cell .link-button').trigger('click')
    expect(wrapper.find('.memory-leak-expanded-row').exists()).toBe(false)
    expect(wrapper.emitted('previous')).toBeUndefined()
    expect(wrapper.emitted('next')).toBeUndefined()
  })
})
