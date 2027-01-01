/** 只检查面板收到的事件身份，避免访问网络。 */
vi.mock('../components/EventAnalysisPanel.vue', () => ({ default: {
  props: ['eventType', 'eventId'], template: '<div class="analysis-stub">{{ eventType }}/{{ eventId }}</div>',
} }))
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, expect, it, vi } from 'vitest'
import { jankApi } from '../api/jankApi'
import { coverage } from '../utils/jankEvidence'
import View from './JankEventDetailView.vue'
import type { JankEventDetailResponse, JankEventListResponse } from '../types/jank'

/** 合成单事件详情。 */
function sample(id: string) {
  return {
    anonymousDeviceId: null,
    sessionId: null,
    processId: null,
    appId: 'a',
    eventId: id,
    fingerprint: 'fp',
    scene: 'scene-' + id,
    occurredAt: '2026-11-12T00:00:00Z',
    jank: { thresholdNs: 10 },
    analysis: {
      callTree: [],
      sampleSlices: [],
      exactMessageDurationNs: 100,
      coveredDurationNs: 0,
      expectedSampleCount: 4,
      parsedSampleCount: 3,
      missingSampleCount: 1,
      warnings: ['低覆盖'],
    },
  } as unknown as JankEventDetailResponse
}
/** 独立路由与真实请求编排。 */
async function setup(path: string, ids = ['one', 'two']) {
  // 只模拟底层传输。
  vi.spyOn(jankApi, 'events').mockResolvedValue({
    events: ids.map((eventId) => ({ eventId })),
    nextCursor: null,
  } as JankEventListResponse)
  // 内存路由支持真实历史回退。
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { name: 'jank-issues', path: '/:appId/list', component: View },
      { name: 'jank-event-detail', path: '/:appId/event/:eventId', component: View },
      { name: 'jank-issue-events', path: '/:appId/group/:fingerprint', component: View },
    ],
  })
  await router.push('/a/list?page=3')
  await router.push(path)
  // 保留真实证据页。
  const wrapper = mount(View, {
    attachTo: document.body,
    global: {
      plugins: [router],
      stubs: { AppLayout: { template: '<div><slot/></div>' }, EventIdentityFields: true },
    },
  })
  await flushPromises()
  return { wrapper, router }
}
afterEach(() => vi.restoreAllMocks())
it('自动选最新，切换保留标签，一次返回第三页', async () => {
  vi.spyOn(jankApi, 'event').mockImplementation(async (_, id) => sample(id))
  const { wrapper, router } = await setup('/a/group/fp?from=2026-11-11&to=2026-11-12&page=3&source=issues')
  expect(wrapper.text()).toContain('scene-one')
  // 验证折叠和链接复制，以及指纹/事件 ID 仅展示一次。
  expect(wrapper.findAll('.meta-item dt').filter((item) => item.text() === '问题指纹')).toHaveLength(1)
  expect(wrapper.findAll('.meta-item dt').filter((item) => item.text() === '事件 ID')).toHaveLength(1)
  expect(wrapper.findAll('.summary-actions button')).toHaveLength(1)
  expect(wrapper.find('button[aria-label="复制事件 ID"].copy-icon-button').exists()).toBe(true)
  expect(wrapper.find('button[aria-label="复制问题指纹"].copy-icon-button').exists()).toBe(true)
  const writeText = vi.fn().mockResolvedValue(undefined)
  vi.stubGlobal('navigator', { clipboard: { writeText } })
  await wrapper
    .findAll('button')
    .find((b) => b.text() === '复制详情链接')!
    .trigger('click')
  expect(writeText).toHaveBeenCalledWith(window.location.href)
  vi.unstubAllGlobals()
  const toggle = wrapper.get('[aria-controls="jank-reports"]')
  expect(toggle.attributes('aria-expanded')).toBe('true')
  await toggle.trigger('click')
  expect(wrapper.get('aside').isVisible()).toBe(false)
  expect(toggle.attributes('aria-label')).toBe('展开上报列表')
  expect(toggle.attributes('aria-expanded')).toBe('false')
  await toggle.trigger('click')
  expect(wrapper.get('#jank-reports').isVisible()).toBe(true)
  await wrapper.findAll('[role=tab]')[3].trigger('click')
  await wrapper.findAll('.report')[1].trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('scene-two')
  expect(wrapper.text()).toContain('期望 4　已解析 3　缺失 1')
  expect(wrapper.text()).toContain('低覆盖')
  expect(wrapper.text()).not.toContain('CPU')
  router.back()
  await flushPromises()
  expect(router.currentRoute.value.fullPath).toBe('/a/list?page=3')
  wrapper.unmount()
})
it('直达事件不在首屏也保留指定证据', async () => {
  vi.spyOn(jankApi, 'event').mockImplementation(async (_, id) => sample(id))
  const { wrapper } = await setup('/a/event/deep', [])
  expect(wrapper.text()).toContain('scene-deep')
  await wrapper.get('[role=tablist] button:last-child').trigger('click')
  expect(wrapper.get('.analysis-stub').text()).toBe('jank/deep')
  expect(wrapper.text()).toContain('当前窗口没有同组上报')
  expect(wrapper.text()).toContain('0%')
  wrapper.unmount()
})
it('拒绝混组并忽略迟到样本', async () => {
  // 首次选择延迟返回。
  let finish!: (v: JankEventDetailResponse) => void
  vi.spyOn(jankApi, 'event').mockImplementation(async (_, id) =>
    id === 'one'
      ? new Promise((resolve) => {
          finish = resolve
        })
      : sample(id),
  )
  const { wrapper } = await setup('/a/group/wrong?eventId=one')
  await wrapper.findAll('.report')[1].trigger('click')
  await flushPromises()
  finish(sample('one'))
  await flushPromises()
  expect(wrapper.text()).toContain('不符')
  expect(wrapper.text()).not.toContain('scene-one')
  wrapper.unmount()
})
it('覆盖率保留零并拒绝非法分母与越界值', () => {
  expect(coverage(0, 5)).toBe('0%')
  for (const n of [0, -1, NaN, Infinity]) expect(coverage(0, n)).toContain('不可用')
  expect(coverage(6, 5)).toContain('不可用')
})
