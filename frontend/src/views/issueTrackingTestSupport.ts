import type { Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { expect, vi } from 'vitest'
import { issueTrackingApi } from '../api/issueTrackingApi'
import { useAppStore } from '../stores/apps'
import type { IssueKey, IssueTracking } from '../types/issueTracking'

/** 尚未解决的快照。 */
export const notApplicable: IssueTracking['fixVerification'] = { status: 'NOT_APPLICABLE', reasons: [], matchedEvents: 0, affectedDevices: 0,
      ignoredOlderEvents: 0, firstMatchedAt: null, lastMatchedAt: null, windowFrom: null, windowTo: null, sample: null }

/** 两个详情页执行相同的编辑、提交和销毁重建流程，重载只读取模拟服务端已保存的数据。 */
export async function verifyTrackingReload(view: Component, key: IssueKey, sample: {
  appVersion: string; versionCode: number | null; buildId: string
}) {
  // 可指派的当前用户。
  const actor = { userId: 'dev', displayName: '开发者', role: 'DEVELOPER', assignable: true }
  useAppStore().apps = [{ appId: key.appId, role: 'DEVELOPER', name: '示例', packageName: 'com.example',
    description: null, createdAt: '', updatedAt: '' }]
  // 模拟后端初始状态与后续持久化结果。
  let record: IssueTracking = { ...key, tracked: false, version: 0,
    fixVerification: notApplicable,
    status: 'OPEN', assignee: null, note: null,
    fixedAppVersion: null, fixedVersionCode: null, fixedBuildId: null, resolvedAt: null, updatedAt: null,
    updatedBy: null, historyTotal: 0, history: [] }
  vi.mocked(issueTrackingApi.members).mockResolvedValue([actor])
  vi.mocked(issueTrackingApi.get).mockImplementation(async () => structuredClone(record))
  vi.mocked(issueTrackingApi.put).mockImplementation(async (_, update) => {
    // 提交请求决定重新打开时可见的状态与历史。
    const { expectedVersion, assigneeUserId, ...fields } = update
    // 固定服务端解决时间。
    const resolvedAt = '2026-12-01T00:00:00Z'
    record = { ...record, ...fields, version: expectedVersion + 1, tracked: true, resolvedAt,
      assignee: assigneeUserId === actor.userId ? { ...actor, member: true, active: true } : null,
      updatedBy: actor, updatedAt: resolvedAt, historyTotal: 1, history: [{
        id: 1, action: 'CREATED', actor, createdAt: resolvedAt, before: null,
        after: { ...fields, assigneeUserId, resolvedAt },
      }] }
    return structuredClone(record)
  })

  /** 挂载真实详情页和面板，仅替换外部布局与链接。 */
  function openDetail() {
    return mount(view, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: { template: '<a><slot /></a>' },
    } } })
  }

  // 第一次打开并展开行内编辑表单。
  const first = openDetail()
  try {
    await flushPromises()
    await first.get('.tracking .tracking-toggle-btn').trigger('click')
    await first.get('.tracking select').setValue('RESOLVED')
    await first.findAll('.tracking select')[1].setValue(actor.userId)
    await first.get('.tracking .tracking-sample-btn').trigger('click')
    await first.get('.tracking textarea').setValue('回归已通过')
    await first.get('.tracking form').trigger('submit')
    await flushPromises()
    expect(issueTrackingApi.put).toHaveBeenCalledWith(key, {
      expectedVersion: 0, status: 'RESOLVED', assigneeUserId: actor.userId, note: '回归已通过',
      fixedAppVersion: sample.appVersion, fixedVersionCode: sample.versionCode, fixedBuildId: sample.buildId,
    }, expect.any(AbortSignal))
    expect(first.get('.tracking article').text()).toContain('回归已通过')
  } finally {
    first.unmount()
  }
  // 新实例不能继承上一个实例的本地草稿。
  const reloaded = openDetail()
  try {
    await flushPromises()
    expect(issueTrackingApi.get).toHaveBeenCalledTimes(2)
    expect(issueTrackingApi.get).toHaveBeenLastCalledWith(key, expect.any(AbortSignal))
    await reloaded.get('.tracking .tracking-toggle-btn').trigger('click')
    expect(reloaded.findAll<HTMLSelectElement>('.tracking select').map(s => s.element.value))
      .toEqual(['RESOLVED', actor.userId])
    expect(reloaded.findAll<HTMLInputElement>('.tracking input').map(i => i.element.value))
      .toEqual([sample.appVersion, String(sample.versionCode), sample.buildId])
    expect(reloaded.get<HTMLTextAreaElement>('.tracking textarea').element.value).toBe('回归已通过')
    expect(reloaded.get('.tracking article').text()).toContain('回归已通过')
  } finally {
    reloaded.unmount()
  }
}
