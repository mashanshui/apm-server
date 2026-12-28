import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import IssueTable from './IssueTable.vue'

const issue = {
  groupingKind: 'temporary' as const, buildId: 'build-1',
  fingerprint: 'fp-001',
  fingerprintVersion: 'v1',
  exceptionType: 'java.lang.IllegalStateException',
  eventCount: 3,
  crashedSessionCount: 2,
  affectedDeviceCount: 2,
  firstSeenAt: '2026-08-19T00:00:00Z',
  lastSeenAt: '2026-08-19T01:00:00Z',
}

/** 跨问题共享设备，分母不随页码变化。 */
const result = { appId: 'app', from: '', to: '', dataSource: 'memory', issues: [issue], nextCursor: null,
  totalIssues: 126, totalEvents: 10, totalAffectedDevices: 3 }
/** 默认排序。 */
const paging = { page: 1, sortBy: 'lastSeenAt', order: 'desc' } as const

describe('IssueTable', () => {
  it('展示全局占比和归组信息，切换表头恢复首页', async () => {
    /** 处于列表第二页。 */
    const wrapper = mount(IssueTable, { props: { result, paging: { ...paging, page: 2 } } })
    await wrapper.get('.link-button').trigger('click')
    expect(wrapper.emitted('open')?.[0]?.[0]).toEqual(issue)
    expect(wrapper.get('.link-button.fingerprint').attributes('title')).toBeUndefined()
    expect(wrapper.find('.fingerprint-row .copy-icon-button').exists()).toBe(true)
    expect(wrapper.text()).toContain('3（30%）')
    expect(wrapper.text()).toContain('2（66.67%）')
    expect(wrapper.get('[aria-sort="descending"]').text()).toContain('最近上报')
    for (const button of wrapper.findAll('th button')) await button.trigger('click')
    expect(wrapper.emitted('change')).toEqual([
      [{ ...paging, order: 'asc' }], [{ ...paging, sortBy: 'eventCount' }], [{ ...paging, sortBy: 'affectedDeviceCount' }],
    ])
    await wrapper.setProps({ result: { ...result, issues: [{ ...issue, eventCount: 0 }], totalEvents: 0 } })
    expect(wrapper.text()).toContain('0（—）')
  })

  it('校验页码，支持翻页、跳页和结果缩减后的恢复', async () => {
    /** 七页问题。 */
    const wrapper = mount(IssueTable, { props: { result, paging } })
    expect(wrapper.get('nav button').attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('nav .pagination-actions > button')).toHaveLength(7)
    for (const input of ['0', '1.5', '8', 'abc']) {
      await wrapper.get('input').setValue(input)
      await wrapper.get('form').trigger('submit')
      expect(wrapper.get('[role="alert"]').text()).toContain('整数')
    }
    expect(wrapper.emitted('change')).toBeUndefined()
    await wrapper.get('input').setValue('7')
    await wrapper.get('form').trigger('submit')
    expect(wrapper.emitted('change')?.[0]).toEqual([{ ...paging, page: 7 }])
    await wrapper.setProps({ paging: { ...paging, page: 7 } })
    expect(wrapper.findAll('.pagination-actions > button').at(-1)?.attributes('disabled')).toBeDefined()
    await wrapper.setProps({ result: { ...result, totalIssues: 40, issues: [] } })
    await wrapper.get('.notice button').trigger('click')
    expect(wrapper.emitted('change')?.[1]).toEqual([{ ...paging, page: 2 }])
    await wrapper.setProps({ result: { ...result, totalIssues: 0, issues: [] } })
    expect(wrapper.findAll('nav button:enabled')).toHaveLength(0)
  })
})
