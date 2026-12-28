import { mount, flushPromises } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { routerKey } from 'vue-router'
import EventIdentityFields from './EventIdentityFields.vue'
import { takeTarget } from '../api/userAnalysis'

/** 常规身份样本。 */
const values = {
  anonymousDeviceId: '11111111-1111-4111-8111-111111111111',
  sessionId: '22222222-2222-4222-8222-222222222222',
  processId: '22222222-2222-4222-8222-222222222222',
}

describe('EventIdentityFields', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
  })

  afterEach(() => {
    document.body.innerHTML = ''
    vi.unstubAllGlobals()
  })

  it('分别展示单行省略的设备、启动和进程 ID，配行内复制图标按钮', () => {
    const wrapper = mount(EventIdentityFields, { props: values })

    expect(wrapper.findAll('dt').map((item) => item.text())).toEqual(['设备 ID', '启动 ID', '进程 ID'])
    expect(wrapper.findAll('code.truncated-id').map((item) => item.text())).toEqual([
      values.anonymousDeviceId,
      values.sessionId,
      values.processId,
    ])
    const copyButtons = wrapper.findAll('button.copy-icon-button')
    expect(copyButtons).toHaveLength(3)
  })

  it('缺失值显示占位符并禁用对应复制图标按钮', () => {
    const wrapper = mount(EventIdentityFields, {
      props: { anonymousDeviceId: null, sessionId: '', processId: null },
    })

    expect(wrapper.findAll('code').map((item) => item.text())).toEqual(['—', '—', '—'])
    expect(wrapper.findAll('button.copy-icon-button').every((button) => (button.element as HTMLButtonElement).disabled)).toBe(true)
  })

  it('复制完整值并反馈成功，不影响单行排版', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = mount(EventIdentityFields, { props: values })

    await wrapper.get('button[aria-label="复制进程 ID"]').trigger('click')
    await flushPromises()

    expect(writeText).toHaveBeenCalledWith(values.processId)
    expect(wrapper.get('[role="status"]').text()).toContain('已复制进程 ID')
    expect(wrapper.get('button[aria-label="复制进程 ID"]').classes()).toContain('is-copied')
  })

  it('支持点击身份链接跳转用户分析时间线，且复制图标不触发跳转', async () => {
    const push = vi.fn().mockResolvedValue(undefined)
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = mount(EventIdentityFields, {
      props: {
        ...values,
        appId: 'app-demo',
        occurredAt: '2026-04-12T10:00:00Z',
      },
      global: {
        provide: {
          [routerKey as symbol]: { push, currentRoute: { value: { name: 'user-analysis' } } },
        },
      },
    })

    const links = wrapper.findAll('button.identity-link')
    expect(links).toHaveLength(3)
    expect(wrapper.findAll('code').map((item) => item.text())).toEqual([
      values.anonymousDeviceId,
      values.sessionId,
      values.processId,
    ])

    await wrapper.get('button[aria-label="复制设备 ID"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith(values.anonymousDeviceId)
    expect(push).not.toHaveBeenCalled()

    await links[0].trigger('click')
    await flushPromises()
    expect(push).toHaveBeenCalledWith({ name: 'user-analysis', params: { appId: 'app-demo' } })
    expect(takeTarget('app-demo')).toMatchObject({ field: 'deviceId', value: values.anonymousDeviceId })
  })

  it('剪贴板拒绝时反馈失败且空值不会调用剪贴板', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('denied'))
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    const wrapper = mount(EventIdentityFields, {
      props: { anonymousDeviceId: null, sessionId: 'session', processId: 'process' },
    })

    await wrapper.get('button[aria-label="复制进程 ID"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('复制进程 ID失败')
    await wrapper.get('button[aria-label="复制启动 ID"]').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledTimes(2)
    expect(writeText).toHaveBeenLastCalledWith('session')
    expect(wrapper.find('button[aria-label="复制设备 ID"]').element).toHaveProperty('disabled', true)
  })
})
