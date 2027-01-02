import { RouterLinkStub, enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../api/http'
import { jankApi } from '../api/jankApi'
import { queryUserAnalysis, takeTarget, type UserAnalysisItem } from '../api/userAnalysis'
import type { JankEventDetailResponse } from '../types/jank'
import AnrPrecursorJankPanel from './AnrPrecursorJankPanel.vue'

/** 模拟路由跳转与当前路由状态。 */
const routerPush = vi.hoisted(() => vi.fn())
const currentRoute = vi.hoisted(() => ({ value: { name: 'anr-event-detail' as string } }))

vi.mock('vue-router', async (original) => ({
  ...(await original<typeof import('vue-router')>()),
  useRouter: () => ({ push: routerPush, currentRoute }),
}))

vi.mock('../api/userAnalysis', async (original) => ({
  ...(await original<typeof import('../api/userAnalysis')>()),
  queryUserAnalysis: vi.fn(),
}))

vi.mock('../api/jankApi', async (original) => ({
  ...(await original<typeof import('../api/jankApi')>()),
  jankApi: {
    ...(await original<typeof import('../api/jankApi')>()).jankApi,
    event: vi.fn(),
  },
}))

enableAutoUnmount(afterEach)

/** 测试用 64 位设备摘要。 */
const DEVICE_ID = 'a'.repeat(64)
/** 测试用 UUID v4 进程启动 ID。 */
const PROCESS_ID = '11111111-1111-4111-8111-111111111111'
/** 测试用 SDK 采样时间锚点。 */
const CAPTURED_AT = Date.parse('2026-12-01T10:00:00.000Z')
/** 测试用 ANR 发生时间。 */
const OCCURRED_AT = '2026-12-01T10:00:01.000Z'

/** 构造一条卡顿摘要记录。 */
function jankSummary(eventId: string, occurredAt: number, summary = 'HomeActivity · 680 ms'): UserAnalysisItem {
  return {
    eventId,
    type: 'jank',
    deviceId: DEVICE_ID,
    sessionId: 'session-1',
    processId: PROCESS_ID,
    occurredAt,
    receivedAt: occurredAt + 1200,
    summary,
    appVersion: '2.1.0',
    deviceModel: 'Pixel 9',
  }
}

/** 构造一条完整卡顿详情响应。 */
function jankDetail(eventId: string, appId = 'app-1'): JankEventDetailResponse {
  return {
    appId,
    eventId,
    fingerprint: 'f'.repeat(64),
    fingerprintVersion: 'jank-v1',
    algorithmVersion: 'v1',
    scene: 'HomeActivity',
    occurredAt: '2026-12-01T09:59:55.800Z',
    receivedAt: '2026-12-01T09:59:57.000Z',
    packageName: 'com.demo.app',
    appVersion: '2.1.0',
    versionCode: 210,
    buildId: 'build-1',
    osVersion: '15',
    deviceModel: 'Pixel 9',
    environment: 'prod',
    channel: 'official',
    networkType: 'wifi',
    anonymousDeviceId: DEVICE_ID,
    sessionId: 'session-1',
    processId: PROCESS_ID,
    criticalPath: ['com.demo.app.HomeActivity.render', 'com.demo.app.DbHelper.querySync'],
    jank: {
      scene: 'HomeActivity',
      algorithmVersion: 'v1',
      messageDurationNs: 680_000_000,
      thresholdNs: 300_000_000,
      samplingIntervalNs: 10_000_000,
      samples: [{ offsetNs: 0, stackId: 'stack-1' }],
      stackDictionary: {},
      expectedSampleCount: 68,
      parsedSampleCount: 62,
      missingSampleCount: 6,
    },
    analysis: {
      exactMessageDurationNs: 680_000_000,
      estimatedDurationNs: 612_000_000,
      coveredDurationNs: 612_000_000,
      uncoveredDurationNs: 68_000_000,
      estimatedUnattributedDurationNs: 0,
      expectedSampleCount: 68,
      parsedSampleCount: 62,
      missingSampleCount: 6,
      algorithmVersion: 'v1',
      warnings: [],
      callTree: [
        {
          className: 'com.demo.app.HomeActivity',
          methodName: 'render',
          applicationFrame: true,
          estimatedDurationNs: 612_000_000,
          estimatedUnattributedDurationNs: 100_000_000,
          stackIds: ['stack-1'],
          children: [
            {
              className: 'com.demo.app.DbHelper',
              methodName: 'querySync',
              applicationFrame: true,
              estimatedDurationNs: 512_000_000,
              estimatedUnattributedDurationNs: 512_000_000,
              stackIds: ['stack-1'],
              children: [],
            },
          ],
        },
      ],
      sampleSlices: [
        {
          startOffsetNs: 0,
          endOffsetNs: 612_000_000,
          durationNs: 612_000_000,
          covered: true,
          stackId: 'stack-1',
        },
        {
          startOffsetNs: 612_000_000,
          endOffsetNs: 680_000_000,
          durationNs: 68_000_000,
          covered: false,
          stackId: null,
        },
      ],
      stackDictionary: {
        'stack-1': [
          {
            className: 'com.demo.app.DbHelper',
            methodName: 'querySync',
            fileName: 'DbHelper.kt',
            lineNumber: 42,
            applicationFrame: true,
          },
        ],
      },
    },
  }
}

/** 挂载前序卡顿面板。 */
function mountPanel(overrides: Partial<InstanceType<typeof AnrPrecursorJankPanel>['$props']> = {}) {
  return mount(AnrPrecursorJankPanel, {
    props: {
      appId: 'app-1',
      eventId: 'anr-1',
      active: true,
      occurredAt: OCCURRED_AT,
      capturedAt: CAPTURED_AT,
      anonymousDeviceId: DEVICE_ID,
      processId: PROCESS_ID,
      ...overrides,
    },
    global: {
      stubs: {
        RouterLink: RouterLinkStub,
      },
    },
  })
}

describe('AnrPrecursorJankPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    takeTarget('app-1')
    currentRoute.value = { name: 'anr-event-detail' }
    routerPush.mockImplementation(async () => {
      currentRoute.value = { name: 'user-analysis' }
      return undefined
    })
    vi.mocked(queryUserAnalysis).mockResolvedValue({ items: [], nextCursor: null })
    vi.mocked(jankApi.event).mockResolvedValue(jankDetail('jank-1'))
  })

  it('未激活时不发请求，激活后按 capturedAt 锚点与同进程交集查询，切离再切回不重复请求', async () => {
    vi.mocked(queryUserAnalysis).mockResolvedValueOnce({
      items: [
        jankSummary('jank-1', CAPTURED_AT - 4200, 'HomeActivity · 680 ms'),
        jankSummary('jank-2', CAPTURED_AT + 1100, 'FeedActivity · 420 ms'),
      ],
      nextCursor: null,
    })

    const wrapper = mountPanel({ active: false })
    await flushPromises()
    expect(queryUserAnalysis).not.toHaveBeenCalled()

    await wrapper.setProps({ active: true })
    await flushPromises()
    expect(queryUserAnalysis).toHaveBeenCalledTimes(1)
    expect(queryUserAnalysis).toHaveBeenCalledWith(
      'app-1',
      expect.objectContaining({
        view: 'timeline',
        timeField: 'occurredAt',
        from: CAPTURED_AT - 60_000,
        to: CAPTURED_AT + 5_000,
        types: ['jank'],
        deviceId: DEVICE_ID,
        processId: PROCESS_ID,
        cursor: null,
      }),
      expect.any(AbortSignal),
    )
    expect(wrapper.text()).toContain('SDK 采样点')
    expect(wrapper.text()).toContain('采样前 4.2 s')
    expect(wrapper.text()).toContain('采样后 1.1 s')
    expect(wrapper.text()).toContain('HomeActivity · 680 ms')

    // 切离分区再切回不重复请求。
    await wrapper.setProps({ active: false })
    await wrapper.setProps({ active: true })
    await flushPromises()
    expect(queryUserAnalysis).toHaveBeenCalledTimes(1)
  })

  it('缺失 capturedAt 回退 occurredAt，缺失有效 processId 自动退化为同设备并提示', async () => {
    const occurredMs = Date.parse(OCCURRED_AT)
    const wrapper = mountPanel({ capturedAt: null, processId: 'not-a-uuid' })
    await flushPromises()

    expect(queryUserAnalysis).toHaveBeenCalledWith(
      'app-1',
      expect.objectContaining({
        from: occurredMs - 60_000,
        to: occurredMs + 5_000,
        deviceId: DEVICE_ID,
        types: ['jank'],
      }),
      expect.any(AbortSignal),
    )
    expect(vi.mocked(queryUserAnalysis).mock.calls[0][1]).not.toHaveProperty('processId')
    expect(wrapper.text()).toContain('ANR 发生时间')
    expect(wrapper.text()).toContain('缺少有效进程 ID')
    expect(wrapper.find('[aria-label="前序卡顿查询范围"]').exists()).toBe(false)
  })

  it('缺失有效 deviceId 或时间锚点时不发请求并禁用跳转', async () => {
    const wrapper = mountPanel({ anonymousDeviceId: 'short-id' })
    await flushPromises()

    expect(queryUserAnalysis).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('缺少有效设备摘要或有效时间锚点')
    const jumpButton = wrapper.findAll('button').find(button => button.text().includes('在用户分析时间线中查看'))!
    expect((jumpButton.element as HTMLButtonElement).disabled).toBe(true)
  })

  it('切换同进程与同设备范围时取消在途请求、清空旧结果并重新查询', async () => {
    let firstSignal: AbortSignal | undefined
    vi.mocked(queryUserAnalysis)
      .mockImplementationOnce((_appId, _body, signal) => {
        firstSignal = signal
        return new Promise(() => {})
      })
      .mockResolvedValueOnce({
        items: [jankSummary('jank-dev', CAPTURED_AT - 10_000, 'OtherProcess · 520 ms')],
        nextCursor: null,
      })

    const wrapper = mountPanel()
    await flushPromises()
    expect(firstSignal?.aborted).toBe(false)

    const deviceButton = wrapper.findAll('[aria-label="前序卡顿查询范围"] button')[1]
    await deviceButton.trigger('click')
    await flushPromises()

    expect(firstSignal?.aborted).toBe(true)
    expect(queryUserAnalysis).toHaveBeenCalledTimes(2)
    expect(vi.mocked(queryUserAnalysis).mock.calls[1][1]).not.toHaveProperty('processId')
    expect(wrapper.text()).toContain('OtherProcess · 520 ms')
  })

  /** 网络异常和非应用缺失的 404 均应保留已加载记录，并沿用原游标重试。 */
  it.each([
    ['网络异常', new Error('network')],
    ['404', new ApiError({ status: 404, message: 'Not Found' })],
  ] as const)('续页遇到%s时保留已有列表，重试后按 eventId 去重', async (_reason, failure) => {
    vi.mocked(queryUserAnalysis)
      .mockResolvedValueOnce({
        items: [jankSummary('jank-1', CAPTURED_AT - 9000, 'Page1 · 500 ms')],
        nextCursor: 'cursor-1',
      })
      .mockRejectedValueOnce(failure)
      .mockResolvedValueOnce({
        items: [
          jankSummary('jank-1', CAPTURED_AT - 9000, 'Page1 · 500 ms'),
          jankSummary('jank-2', CAPTURED_AT - 3000, 'Page2 · 700 ms'),
        ],
        nextCursor: null,
      })

    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.findAll('.precursor-item')).toHaveLength(1)

    await wrapper.get('.precursor-footer button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('Page1 · 500 ms')
    expect(wrapper.text()).toContain('续页失败')
    expect(wrapper.get('.precursor-footer button').text()).toContain('重试续页')

    await wrapper.get('.precursor-footer button').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.precursor-item')).toHaveLength(2)
    expect(vi.mocked(queryUserAnalysis).mock.calls[2][1].cursor).toBe('cursor-1')
    expect(wrapper.text()).toContain('Page2 · 700 ms')
  })

  it('点击在用户分析时间线中查看时写入一次性内存目标，跳转失败时撤销预填', async () => {
    const wrapper = mountPanel()
    await flushPromises()

    const jumpButton = wrapper.findAll('button').find(button => button.text().includes('在用户分析时间线中查看'))!
    await jumpButton.trigger('click')
    await flushPromises()

    expect(routerPush).toHaveBeenCalledWith({ name: 'user-analysis', params: { appId: 'app-1' } })
    expect(takeTarget('app-1')).toEqual({
      kind: 'anr-jank',
      appId: 'app-1',
      fromMs: CAPTURED_AT - 60_000,
      toMs: CAPTURED_AT + 5_000,
      deviceId: DEVICE_ID,
      processId: PROCESS_ID,
    })

    // 切换为同设备且模拟跳转失败 -> 目标应被撤销。
    const deviceButton = wrapper.findAll('[aria-label="前序卡顿查询范围"] button')[1]
    await deviceButton.trigger('click')
    await flushPromises()
    routerPush.mockImplementationOnce(async () => {
      currentRoute.value = { name: 'anr-event-detail' }
      return new Error('navigation cancelled')
    })
    await jumpButton.trigger('click')
    await flushPromises()
    expect(takeTarget('app-1')).toBeUndefined()
  })

  it('点击列表项按需加载并缓存卡顿详情，支持调用树定位时间片与新标签直达完整详情', async () => {
    vi.mocked(queryUserAnalysis).mockResolvedValueOnce({
      items: [jankSummary('jank-1', CAPTURED_AT - 4200, 'HomeActivity · 680 ms')],
      nextCursor: null,
    })

    const wrapper = mountPanel()
    await flushPromises()
    expect(jankApi.event).not.toHaveBeenCalled()

    await wrapper.get('.precursor-row').trigger('click')
    await flushPromises()

    expect(jankApi.event).toHaveBeenCalledTimes(1)
    expect(jankApi.event).toHaveBeenCalledWith('app-1', 'jank-1', expect.any(AbortSignal))
    expect(wrapper.text()).toContain('680 ms')
    expect(wrapper.text()).toContain('90%')
    expect(wrapper.text()).toContain('com.demo.app.HomeActivity.render → com.demo.app.DbHelper.querySync')

    // 校验新标签跳转完整卡顿详情链接。
    const detailLink = wrapper.getComponent(RouterLinkStub)
    expect(detailLink.props('to')).toEqual({
      name: 'jank-event-detail',
      params: { appId: 'app-1', eventId: 'jank-1' },
    })
    expect(detailLink.attributes('target')).toBe('_blank')
    expect(detailLink.attributes('rel')).toBe('noopener noreferrer')

    // 点击调用树中的「定位」切换至采样时间线并渲染堆栈。
    const locateButton = wrapper.findAll('.precursor-call-tree button').find(button => button.text() === '定位')!
    await locateButton.trigger('click')
    await flushPromises()
    expect(wrapper.find('.jank-timeline').exists()).toBe(true)
    expect(wrapper.text()).toContain('DbHelper.kt:42')

    // 收起再展开同一条记录命中本地缓存，不重复请求详情接口。
    await wrapper.get('.precursor-row').trigger('click')
    await wrapper.get('.precursor-row').trigger('click')
    await flushPromises()
    expect(jankApi.event).toHaveBeenCalledTimes(1)
  })

  it('区分非 ClickHouse 404 存储限制、查询失败重试、真实空态采集边界以及切换事件/卸载清理', async () => {
    vi.mocked(queryUserAnalysis)
      .mockRejectedValueOnce(new ApiError({ status: 404, message: 'Not Found' }))
      .mockRejectedValueOnce(new ApiError({ status: 500, message: '服务端异常' }))
      .mockResolvedValueOnce({ items: [], nextCursor: null })

    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.text()).toContain('当前存储模式不支持前序卡顿关联查询')
    expect(wrapper.text()).not.toContain('未查到前序卡顿个例')

    // 切换事件后触发新查询 -> 服务端错误支持重试。
    await wrapper.setProps({ eventId: 'anr-2' })
    await flushPromises()
    expect(wrapper.text()).toContain('服务端异常')

    await wrapper.get('.error-state button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('当前时间窗口内未查到前序卡顿个例')
    expect(wrapper.text()).toContain('消息结束后导出')
    expect(wrapper.text()).toContain('30 天保留期限')

    // 验证卸载时取消在途请求。
    let pendingSignal: AbortSignal | undefined
    vi.mocked(queryUserAnalysis).mockImplementationOnce((_appId, _body, signal) => {
      pendingSignal = signal
      return new Promise(() => {})
    })
    await wrapper.setProps({ eventId: 'anr-3' })
    await flushPromises()
    expect(pendingSignal?.aborted).toBe(false)
    wrapper.unmount()
    expect(pendingSignal?.aborted).toBe(true)
  })

  it('区分 APP_NOT_FOUND 404 与存储不支持，并验证详情失败重试与切换事件取消在途详情请求', async () => {
    vi.mocked(queryUserAnalysis)
      .mockRejectedValueOnce(new ApiError({ status: 404, code: 'APP_NOT_FOUND', message: '应用不存在' }))
      .mockResolvedValueOnce({
        items: [jankSummary('jank-1', CAPTURED_AT - 2000, 'DetailActivity · 450 ms')],
        nextCursor: null,
      })
      .mockResolvedValueOnce({ items: [], nextCursor: null })

    let pendingDetailSignal: AbortSignal | undefined
    vi.mocked(jankApi.event)
      .mockRejectedValueOnce(new ApiError({ status: 500, message: '卡顿详情读取失败' }))
      .mockImplementationOnce((_appId, _eventId, signal) => {
        pendingDetailSignal = signal
        return new Promise(() => {})
      })

    const wrapper = mountPanel()
    await flushPromises()
    expect(wrapper.text()).toContain('应用不存在')
    expect(wrapper.text()).not.toContain('当前存储模式不支持')

    await wrapper.get('.error-state button').trigger('click')
    await flushPromises()
    await wrapper.get('.precursor-row').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('卡顿详情读取失败')

    // 重试详情进入在途状态，此时切换应用应立即取消详情请求并清空列表。
    await wrapper.get('.precursor-detail .error-state button').trigger('click')
    await flushPromises()
    expect(pendingDetailSignal?.aborted).toBe(false)

    await wrapper.setProps({ appId: 'app-2' })
    await flushPromises()
    expect(pendingDetailSignal?.aborted).toBe(true)
    expect(wrapper.find('.precursor-detail').exists()).toBe(false)
  })
})
