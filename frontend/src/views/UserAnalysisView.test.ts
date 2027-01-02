import { RouterLinkStub, enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { routerKey } from 'vue-router'
import { ApiError, requestJson } from '../api/http'
import {
  ANR_PRECURSOR_LOOKAHEAD_MS,
  ANR_PRECURSOR_LOOKBACK_MS,
  isValidDeviceId,
  isValidProcessId,
  prepareTarget,
  resolveAnrPrecursorWindow,
  takeTarget,
} from '../api/userAnalysis'
import EventIdentityFields from '../components/EventIdentityFields.vue'
import UserAnalysisView from './UserAnalysisView.vue'

/** 可变应用上下文。 */
const route = reactive({ params: { appId: 'one' } })
vi.mock('vue-router', async (original) => ({ ...await original<typeof import('vue-router')>(), useRoute: () => route }))
vi.mock('../api/http', async original => ({ ...await original<typeof import('../api/http')>(), requestJson: vi.fn(), errorMessage: () => '读取失败' }))
enableAutoUnmount(afterEach)
/** 测试身份。 */
const device = 'a'.repeat(64)
/** 同一组的汇总记录。 */
const item = { type: 'fps', eventId: 'first', occurredAt: 1000, receivedAt: 2000, summary: '59 FPS', deviceId: device, sessionId: '' }
/** 挂载含真实查询行为的页面。 */
function page() {
  return mount(UserAnalysisView, { global: { stubs: { AppLayout: { template: '<div><slot /></div>' }, RouterLink: true } } })
}
/** 解析最近请求。 */
function body() {
  return JSON.parse(String(vi.mocked(requestJson).mock.calls.at(-1)?.[1]?.body))
}
describe('用户分析', () => {
  beforeEach(() => {
    history.replaceState(null, '')
    route.params.appId = 'one'
    prepareTarget()
    vi.mocked(requestJson).mockReset().mockResolvedValue({ items: [], nextCursor: null })
  })
  it('组合入口保留毫秒，读取末页前不推断缺失', async () => {
    const processId = '11111111-1111-4111-8111-111111111111'
    const occurredAt = '2026-12-01T00:00:00.123Z'
    prepareTarget({ appId:'one', occurredAt, deviceId:device, processId, historical:true })
    vi.mocked(requestJson).mockResolvedValueOnce({ items:[{...item,type:'memory_leak'}], nextCursor:'more' })
    const view = page()
    await flushPromises()
    expect(body()).toMatchObject({ view:'timeline', deviceId:device, processId, timeField:'occurredAt',
      types:['memory_peak','memory_leak'], from:Date.parse(occurredAt)-86400000, to:Date.parse(occurredAt)+86400000 })
    expect(body()).not.toHaveProperty('sessionId')
    expect(view.text()).not.toContain('独立采样')
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('未查到运行峰值')
    expect(view.text()).toContain('接收进程')
    await view.get('.device input').setValue('')
    expect(view.text()).not.toContain('独立采样')
  })
  it('续查失败保留已有报告，重试命中峰值后不显示缺失',async()=>{
    prepareTarget({appId:'one',deviceId:device,processId:'11111111-1111-4111-8111-111111111111',
      occurredAt:'2026-12-01T00:00:00Z',historical:false})
    vi.mocked(requestJson).mockResolvedValueOnce({items:[{...item,type:'memory_leak',summary:'已有报告'}],nextCursor:'next'})
      .mockRejectedValueOnce(new Error()).mockResolvedValueOnce({items:[{...item,type:'memory_peak',summary:'峰值样本'}],nextCursor:null})
    const view=page()
    await flushPromises()
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('已有报告')
    expect(view.text()).toContain('读取失败')
    expect(view.text()).not.toContain('独立采样')
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('峰值样本')
    expect(view.text()).not.toContain('独立采样')
  })
  it('区分无报告、存储模式不可用和权限失效',async()=>{
    prepareTarget({appId:'one',deviceId:device,processId:'11111111-1111-4111-8111-111111111111',
      occurredAt:'2026-12-01T00:00:00Z',historical:false})
    vi.mocked(requestJson).mockResolvedValueOnce({items:[{...item,type:'memory_peak'}],nextCursor:null})
      .mockRejectedValueOnce(new ApiError({status:404,message:'缺少路由'}))
      .mockRejectedValueOnce(new ApiError({status:404,code:'APP_NOT_FOUND',message:'无访问权'}))
    const view=page()
    await flushPromises()
    expect(view.text()).toContain('未查到泄漏报告')
    await view.get('form').trigger('submit')
    await flushPromises()
    expect(view.text()).toContain('当前存储模式不支持')
    expect(view.text()).not.toContain('独立采样')
    await view.get('form').trigger('submit')
    await flushPromises()
    expect(view.text()).not.toContain('当前存储模式不支持')
  })
  /** 游标过期后保留已读信息，重新查询不能再携带旧游标。 */
  it('续页失效后明确提示并从首页恢复', async () => {
    vi.mocked(requestJson).mockResolvedValueOnce({ items: [item], nextCursor: 'old' })
      .mockRejectedValueOnce(new ApiError({ status: 400, code: 'INVALID_USER_ANALYSIS', message: '游标无效' }))
    /** 先读取一批，再模拟服务端游标失效。 */
    const view = page()
    await flushPromises()
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('结果不完整')
    expect(view.text()).toContain('59 FPS')
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    expect(body().cursor).toBeNull()
    expect(view.text()).toContain('暂无数据')
  })
  /** 编辑时间类型不会改变既有列表的排序提示。 */
  it('区分已提交的接收时间和草稿中的发生时间', async () => {
    /** 当前列表。 */
    const view = page()
    await flushPromises()
    await view.get('select').setValue('occurredAt')
    expect(view.text()).toContain('按接收时间降序')
    await view.get('form').trigger('submit')
    await flushPromises()
    expect(view.text()).toContain('按发生时间降序')
    expect(body().timeField).toBe('occurredAt')
  })
  /** 表单外的查询入口也必须执行设备摘要校验。 */
  it('非法设备摘要不能通过切换标签或重试提交', async () => {
    vi.mocked(requestJson).mockRejectedValueOnce(new Error())
    /** 首次失败后修改设备草稿。 */
    const view = page()
    await flushPromises()
    await view.get('.device input').setValue('bad')
    await view.findAll('nav button')[1].trigger('click')
    await view.get('.ua-results > button').trigger('click')
    expect(requestJson).toHaveBeenCalledTimes(1)
    expect(view.get('nav button').attributes('aria-pressed')).toBe('true')
  })
  /** 详情来源与敏感身份隔离。 */
  it.each([false, true])('返回恢复已查询条件，含身份时等待重新输入 %s', async sensitive => {
    vi.mocked(requestJson).mockResolvedValue({ items: [{ ...item, type: 'anr' }], nextCursor: null })
    /** 模拟一次成功查询，再编辑未提交的时间字段。 */
    const view = page()
    await flushPromises()
    await view.get('select').setValue('occurredAt')
    await view.findAll('input[type=checkbox]')[0].setValue(false)
    if (sensitive) await view.get('.device input').setValue(device)
    await view.get('form').trigger('submit')
    await flushPromises()
    /** 已提交的绝对窗口。 */
    const query = body()
    await view.get('select').setValue('receivedAt')
    await view.get('router-link-stub').trigger('click')
    expect(history.state.analysisQuery.timeField).toBe('occurredAt')
    expect(JSON.stringify(history.state)).not.toContain(device)
    view.unmount()
    /** 模拟浏览器回到来源记录。 */
    const restored = page()
    await flushPromises()
    expect(restored.get('select').element.value).toBe('occurredAt')
    expect(restored.get('.types summary').text()).toContain('5/9')
    expect(requestJson).toHaveBeenCalledTimes(sensitive ? 2 : 3)
    if (sensitive) expect(restored.text()).toContain('重新输入原身份条件')
    else expect(body()).toEqual(query)
  })
  /** 两类崩溃都通过事件标识直达现场。 */
  it.each(['java_crash', 'native_crash'])('从 %s 打开指定崩溃详情', async type => {
    vi.mocked(requestJson).mockResolvedValueOnce({ items: [{ ...item, type }], nextCursor: null })
    /** 用路由桩核对链接参数。 */
    const view = mount(UserAnalysisView, { global: { stubs: {
      AppLayout: { template: '<div><slot /></div>' }, RouterLink: RouterLinkStub,
    } } })
    await flushPromises()
    expect(view.getComponent(RouterLinkStub).props('to')).toEqual({
      name: 'crash-event-detail', params: { appId: 'one', eventId: 'first' },
    })
  })
  /** 未指定身份不调用时间线。 */
  it('共享摘要筛选并重置', async () => {
    const view = page()
    await flushPromises()
    expect(body().types).toHaveLength(6)
    expect(body().to - body().from).toBe(7 * 86400000)
    expect(body()).not.toHaveProperty('deviceIdType')
    expect(view.text()).toContain('暂无数据')
    await view.findAll('nav button')[1].trigger('click')
    expect(requestJson).toHaveBeenCalledTimes(1)
    expect(view.text()).toContain('请输入设备')
    expect(view.findAll('select')).toHaveLength(1)
    await view.findAll('input[placeholder]')[0].setValue(device)
    await view.findAll('input[type=checkbox]')[6].setValue(true)
    await view.get('form').trigger('submit')
    expect(body()).toMatchObject({ view: 'timeline', deviceId: device })
    expect(body().types).toContain('fps')
    await view.get('footer button').trigger('click')
    expect(body()).toMatchObject({ view: 'list', deviceId: '' })
  })
  /** 迟到响应不能跨应用显示。 */
  it('清理旧请求并处理错误重试', async () => {
    let finish!: (data: unknown) => void
    vi.mocked(requestJson).mockReturnValueOnce(new Promise(resolve => { finish = resolve })).mockRejectedValueOnce(new Error())
    const view = page()
    route.params.appId = 'two'
    await flushPromises()
    finish({ items: [item] })
    await flushPromises()
    expect(view.text()).toContain('读取失败')
    expect(view.text()).not.toContain('59 FPS')
    await view.get('form').trigger('submit')
    await flushPromises()
    expect(view.text()).toContain('暂无数据')
  })
  /** 时间线续页保持原组。 */
  it('按报告摘要定位并合并跨页未知启动', async () => {
    prepareTarget({ appId: 'one', field: 'deviceId', value: device, occurredAt: '2026-12-01T00:00:00Z' })
    vi.mocked(requestJson).mockResolvedValueOnce({ items: [item], nextCursor: 'next' })
      .mockResolvedValueOnce({ items: [{ ...item, eventId: 'second' }], nextCursor: null })
    const view = page()
    await flushPromises()
    expect(body()).toMatchObject({ timeField: 'occurredAt', view: 'timeline' })
    expect(body().to - body().from).toBe(2 * 86400000)
    // jsdom 对未挂载到文档的 summary 不执行原生切换，直接模拟用户收起。
    const group = view.get<HTMLDetailsElement>('.run').element
    expect(group.open).toBe(true)
    group.open = false
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    expect(body().cursor).toBe('next')
    expect(view.findAll('.run')).toHaveLength(1)
    expect(view.get<HTMLDetailsElement>('.run').element.open).toBe(false)
    expect(view.findAll('article')).toHaveLength(2)
    expect(view.text()).toContain('启动 未知')
    expect(view.find('a').exists()).toBe(false)
  })
  /** 补传 ANR 跨页追加到原启动，即使接收时间晚于下一次启动。 */
  it('按发生时间保留两次启动及补传归属', async () => {
    prepareTarget({ appId: 'one', field: 'deviceId', value: device, occurredAt: '2026-12-01T00:00:00Z' })
    vi.mocked(requestJson).mockResolvedValueOnce({
      items: [{ ...item, sessionId: 'previous', type: 'app_start', summary: '首次启动' }], nextCursor: 'next',
    }).mockResolvedValueOnce({ items: [
      { ...item, eventId: 'late', sessionId: 'previous', type: 'anr', occurredAt: 2000, receivedAt: 5000, summary: '补传事件' },
      { ...item, eventId: 'new', sessionId: 'current', type: 'app_start', occurredAt: 3000, receivedAt: 3500, summary: '再次启动' },
    ], nextCursor: null })
    const view = page()
    await flushPromises()
    await view.get('.ua-results > button').trigger('click')
    await flushPromises()
    // 分组与顺序均由实际渲染结果验证。
    const groups = view.findAll('.run')
    expect(groups).toHaveLength(2)
    expect(groups[0].get('summary').text()).toContain('previous')
    expect(groups[0].findAll('article').map(row => row.text())).toEqual([
      expect.stringContaining('首次启动'), expect.stringContaining('补传事件'),
    ])
    expect(groups[1].get('summary').text()).toContain('current')
    expect(groups[1].text()).not.toContain('补传事件')
    // 点击分组标题内的复制图标按钮不折叠 details，且完整复制原值。
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const firstGroup = groups[0].element as HTMLDetailsElement
    expect(firstGroup.open).toBe(true)
    expect(groups[0].find('summary .run-id.truncated-id').exists()).toBe(true)
    await groups[0].get('summary button[aria-label="复制设备 ID"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith(device)
    expect(firstGroup.open).toBe(true)
    await groups[0].get('summary button[aria-label="复制启动 ID"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith('previous')
    expect(firstGroup.open).toBe(true)
    vi.unstubAllGlobals()
  })
  /** 复制与跳转独立，只传递设备摘要。 */
  it('按详情摘要预填设备标识', async () => {
    const push = vi.fn()
    const view = mount(EventIdentityFields, { props: { appId: 'one', occurredAt: '2026-12-01T00:00:00Z',
      anonymousDeviceId: device, processId: 'same', sessionId: 'same' },
      global: { provide: { [routerKey as symbol]: { push } } } })
    await view.get('.identity-link').trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'user-analysis', params: { appId: 'one' } })
    expect(takeTarget('one')).toMatchObject({ field: 'deviceId', value: device })
    await view.findAll('.identity-link')[2].trigger('click')
    expect(takeTarget('one')).toMatchObject({ field: 'processId', value: 'same' })
    expect(takeTarget('one')).toBeUndefined()
  })
})

/** 连续跳转时，较早的取消不能清空后续目标。 */
it('按发起次序隔离取消回调', () => {
  /** 第一次待消费身份。 */
  const cancel = prepareTarget({ appId: 'one', field: 'sessionId', value: 'first', occurredAt: '2026-01-01T00:00:00Z' })
  prepareTarget({ appId: 'one', field: 'sessionId', value: 'second', occurredAt: '2026-01-01T00:00:00Z' })
  cancel()
  expect(takeTarget('one')?.appId).toBe('one')
  expect(takeTarget('one')).toBeUndefined()
})

describe('ANR 前序卡顿时间线预填与辅助工具', () => {
  /** 合法的 UUID v4 进程启动 ID。 */
  const processId = '22222222-2222-4222-8222-222222222222'

  beforeEach(() => {
    history.replaceState(null, '')
    route.params.appId = 'one'
    prepareTarget()
    vi.mocked(requestJson).mockReset().mockResolvedValue({ items: [], nextCursor: null })
  })

  it('从 ANR 同进程范围跳转时预填时间线、精准窗口与 anr/jank 类型且不写存储', async () => {
    /** ANR 采样锚点与对应窗口。 */
    const anchorMs = Date.parse('2026-12-01T08:00:00.456Z')
    const fromMs = anchorMs - ANR_PRECURSOR_LOOKBACK_MS
    const toMs = anchorMs + ANR_PRECURSOR_LOOKAHEAD_MS
    prepareTarget({ kind: 'anr-jank', appId: 'one', fromMs, toMs, deviceId: device, processId })
    /** 挂载页面消费一次性目标。 */
    const view = page()
    await flushPromises()

    expect(body()).toMatchObject({
      view: 'timeline',
      timeField: 'occurredAt',
      from: fromMs,
      to: toMs,
      deviceId: device,
      processId,
      types: ['anr', 'jank'],
    })
    expect(body()).not.toHaveProperty('sessionId')
    expect(view.findAll('nav button')[1].attributes('aria-pressed')).toBe('true')
    expect(view.text()).not.toContain('未查到运行峰值')
    expect(window.location.search).not.toContain(device)
    expect(window.location.search).not.toContain(processId)
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })

  it('从 ANR 同设备范围跳转时仅预填设备摘要而不携带进程或启动 ID', async () => {
    /** 窗口端点。 */
    const anchorMs = Date.parse('2026-12-01T08:00:00.000Z')
    const fromMs = anchorMs - ANR_PRECURSOR_LOOKBACK_MS
    const toMs = anchorMs + ANR_PRECURSOR_LOOKAHEAD_MS
    prepareTarget({ kind: 'anr-jank', appId: 'one', fromMs, toMs, deviceId: device })
    /** 挂载页面消费一次性目标。 */
    const view = page()
    await flushPromises()

    expect(body()).toMatchObject({
      view: 'timeline',
      timeField: 'occurredAt',
      from: fromMs,
      to: toMs,
      deviceId: device,
      types: ['anr', 'jank'],
    })
    expect(body()).not.toHaveProperty('processId')
    expect(body()).not.toHaveProperty('sessionId')
    expect(view.findAll('nav button')[1].attributes('aria-pressed')).toBe('true')
  })

  it('取消跳转撤销预填且禁止跨应用消费 ANR 目标', async () => {
    /** 模拟跳转取消后撤销预填。 */
    const cancel = prepareTarget({
      kind: 'anr-jank',
      appId: 'one',
      fromMs: 10_000,
      toMs: 75_000,
      deviceId: device,
      processId,
    })
    cancel()
    expect(takeTarget('one')).toBeUndefined()

    /** 模拟目标写入应用 one 后切到应用 two 进入用户分析。 */
    prepareTarget({
      kind: 'anr-jank',
      appId: 'one',
      fromMs: 10_000,
      toMs: 75_000,
      deviceId: device,
      processId,
    })
    route.params.appId = 'two'
    /** 在应用 two 中挂载页面，应回退为普通默认列表且隔离身份。 */
    const view = page()
    await flushPromises()
    expect(body()).toMatchObject({ view: 'list', deviceId: '', processId: '' })
    expect(takeTarget('one')).toBeUndefined()
  })

  it('优先使用 capturedAt 计算锚点与窗口，缺失时回退 occurredAt 并校验身份格式', () => {
    /** 合法采样时间戳。 */
    const captured = Date.parse('2026-12-01T08:00:00.500Z')
    expect(resolveAnrPrecursorWindow(captured, '2026-12-01T08:00:02.000Z')).toEqual({
      anchorMs: captured,
      anchorSource: 'capturedAt',
      fromMs: captured - 60_000,
      toMs: captured + 5_000,
    })
    // 接近 Unix 纪元时左边界截断为 0。
    expect(resolveAnrPrecursorWindow(12_000, null)).toEqual({
      anchorMs: 12_000,
      anchorSource: 'capturedAt',
      fromMs: 0,
      toMs: 17_000,
    })
    // 缺失或非法 capturedAt 时回退 occurredAt。
    const occurred = Date.parse('2026-12-01T08:00:02.000Z')
    expect(resolveAnrPrecursorWindow(null, '2026-12-01T08:00:02.000Z')).toEqual({
      anchorMs: occurred,
      anchorSource: 'occurredAt',
      fromMs: occurred - 60_000,
      toMs: occurred + 5_000,
    })
    expect(resolveAnrPrecursorWindow(-1, 'invalid')).toBeNull()
    expect(isValidDeviceId(device)).toBe(true)
    expect(isValidDeviceId('short')).toBe(false)
    expect(isValidProcessId(processId)).toBe(true)
    expect(isValidProcessId('11111111-1111-1111-8111-111111111111')).toBe(false)
  })
})
