import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { expect, it, vi } from 'vitest'
import EventAnalysisPanel from './EventAnalysisPanel.vue'
import CopyableValue from './CopyableValue.vue'
import { analysisApi } from '../api/analysisApi'
import type { AnalysisReport } from '../types/analysis'

/** 真实命名路由包含部署前缀。 */
const router = createRouter({ history: createMemoryHistory('/console'), routes: [
  { name: 'anr-event-detail', path: '/apps/:appId/anrs/events/:eventId', component: EventAnalysisPanel },
  { name: 'jank-event-detail', path: '/apps/:appId/janks/events/:eventId', component: EventAnalysisPanel },
  { name: 'memory-leak-report-detail', path: '/apps/:appId/memory-leaks/reports/:eventId', component: EventAnalysisPanel },
  { name: 'crash-event-detail', path: '/apps/:appId/crashes/events/:eventId', component: EventAnalysisPanel },
] })

/**
 * 挂载单事件 AI 分析面板。
 *
 * @returns Vue Test Utils 包装实例
 */
function panel() {
  return mount(EventAnalysisPanel, { props: { appId: 'a', eventType: 'crash', eventId: 'event' }, global: { plugins: [router] } })
}

/**
 * 构造符合协议版本 6 的完整测试报告，允许按需覆盖局部字段。
 *
 * @param reportId 报告唯一标识
 * @param overrides 覆盖字段
 * @returns 完整分析报告对象
 */
function buildReport(reportId: string, overrides: Partial<AnalysisReport> = {}): AnalysisReport {
  return {
    reportId,
    appId: 'a',
    eventId: 'event',
    createdAt: '2026-12-30T13:17:41Z',
    tokenName: '本地 Codex',
    eventType: 'crash', schemaVersion: 6,
    evidenceId: 'ev-1',
    contentExpired: false,
    repairs: [],
    result: {
      eventType: 'crash', schemaVersion: 6,
      evidenceId: 'ev-1',
      eventId: 'event',
      conclusion: 'ROOT_CAUSE_CANDIDATE',
      summary: '高度符合示例应用主动触发的空指针崩溃测试。',
      candidates: [
        {
          title: '测试按钮触发空值非空断言',
          reason: '执行 value!! 时触发 NullPointerException。',
          evidenceRefs: ['stack:frame-1', 'source:CrashTestCases.kt:14'],
        },
      ],
      sourceRefs: [
        {
          path: 'android/app/src/main/java/com/shanshui/performance/CrashTestCases.kt',
          startLine: 10,
          endLine: 14,
          snippet: '    fun nullPointer(): Int {\n        val value: String? = null\n        return value!!.length\n    }\n',
          snippetSha256: 'should-not-display',
          currentCheck: 'CURRENT_MATCH',
        },
      ],
      unknowns: ['是否仅限调试构建触发'],
      risks: ['未覆盖发布包混淆差异'],
      fixSuggestions: ['使用安全调用避免非空断言'],
      validationSuggestions: ['补充单元测试验证空值分支'],
      execution: { host: 'Codex', modelId: 'gpt-5', toolVersion: '0.7.0' },
      repair: { status: 'NOT_REQUESTED', files: [], reason: '本次仅请求分析', metadataSource: 'HOST_REPORTED' },
      verification: { status: 'NOT_RUN', commands: [], reason: '未执行本地测试', metadataSource: 'HOST_REPORTED' },
      usage: { inputTokens: 1200, outputTokens: 350, cacheReadTokens: null, cacheWriteTokens: null, cost: null },
    },
    ...overrides,
  }
}

/** 仅展示当前版本及其过期记录。 */
it('生成无参数绝对链接并显示报告及过期状态', async () => {
  await router.push('/apps/a/crashes/events/event?repair=1#secret')
  /** 用于验证拒绝旧版正文。 */
  const old = { appId: 'a', eventId: 'event', reportId: 'old', schemaVersion: 4, result: { schemaVersion: 4, summary: '旧报告' } }
  /** 当前报告绑定事件和证据。 */
  const current = { appId: 'a', eventId: 'event', reportId: 'new', eventType: 'crash', schemaVersion: 6, evidenceId: 'id', result: {
    eventType: 'crash', schemaVersion: 6, eventId: 'event', evidenceId: 'id', summary: '当前报告', execution: { toolVersion: '0.7.0' },
  } }
  /** 验证实际 API 解析。 */
  const fetch = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(Response.json([current,
    { ...current, reportId: 'expired', contentExpired: true, result: null }]))
  /** 当前挂载。 */
  const wrapper = panel()
  await flushPromises()
  expect(wrapper.text()).toContain('当前报告')
  expect(wrapper.text()).toContain('报告正文已过期')
  expect(wrapper.text()).toContain('已配置 apm-analyze 的 AI Agent')
  expect(wrapper.text()).not.toContain('创建分析任务')
  expect(wrapper.findAllComponents(CopyableValue).map(button => button.props('value'))).toEqual(
    ['分析这个崩溃', '分析并修复这个崩溃'].map(prefix => '请使用 apm-analyze ' + prefix + '事件并回传报告 ' + location.origin + '/console/apps/a/crashes/events/event'))
  // 同时拒绝旧报告、伪装成当前版本的旧正文和旧过期记录。
  for (const invalid of [{ ...current, eventType: 'anr' }, { ...current, result: { ...current.result, eventType: 'jank' } }, old, { ...current, result: old.result }, { ...current, schemaVersion: 4, contentExpired: true, result: null }]) {
    fetch.mockResolvedValueOnce(Response.json([invalid]))
    await expect(analysisApi.list('a', 'crash', 'event')).rejects.toMatchObject({ code: 'PROTOCOL_INVALID' })
  }
  wrapper.unmount()
  fetch.mockRestore()
})

/** 完整报告展示结构化区块、源码行号剥离缩进、默认省略未执行空块及批量展开。 */
it('按结构化卡片展示报告并支持源码换行与批量展开收起', async () => {
  await router.push('/apps/a/crashes/events/event')
  /** 第一条报告：未请求修复与尚未验证，应省略详情空块但保留卡头徽章。 */
  const latest = buildReport('r-latest')
  /** 第二条报告：含本地修改与验证命令，默认处于收起状态。 */
  const older = buildReport('r-older', {
    result: {
      ...buildReport('r-older').result!,
      conclusion: 'INSUFFICIENT_EVIDENCE',
      summary: '已提交修复并运行构建验证。',
      repair: {
        status: 'APPLIED',
        reason: '改为安全调用并返回默认值',
        files: [{ path: 'android/app/CrashTestCases.kt', summary: '替换 !! 为 ?.' }],
        metadataSource: 'HOST_REPORTED',
      },
      verification: {
        status: 'PASSED',
        reason: '本地单元测试通过',
        metadataSource: 'HOST_REPORTED',
        commands: [{ command: './gradlew :app:testDebugUnitTest', exitCode: 0, summary: '12 passed' }],
      },
    },
  })
  const list = vi.spyOn(analysisApi, 'list').mockResolvedValueOnce([latest, older])
  const wrapper = panel()
  await flushPromises()

  // 最新报告默认展开，历史第二条默认折叠。
  expect(wrapper.find('#analysis-report-body-r-latest').exists()).toBe(true)
  expect(wrapper.find('#analysis-report-body-r-older').exists()).toBe(false)

  // 未请求修复 / 尚未验证时在卡头保留状态徽章，详情区省略空块。
  expect(wrapper.text()).toContain('未请求修复')
  expect(wrapper.text()).toContain('尚未验证')
  expect(wrapper.find('#analysis-report-body-r-latest').text()).not.toContain('本次仅请求分析')
  expect(wrapper.find('#analysis-report-body-r-latest').text()).not.toContain('未执行本地测试')

  // 源码片段剥离 4 空格公共前导缩进并生成从 10 起算的真实行号，且不暴露 sha256。
  const lineNumbers = wrapper.findAll('#analysis-report-body-r-latest .source-line-no').map(node => node.text())
  const lineTexts = wrapper.findAll('#analysis-report-body-r-latest .source-line-text').map(node => node.element.textContent)
  expect(lineNumbers).toEqual(['10', '11', '12', '13'])
  expect(lineTexts[0]).toBe('fun nullPointer(): Int {')
  expect(lineTexts[1]).toBe('    val value: String? = null')
  expect(wrapper.text()).not.toContain('should-not-display')

  // 证据引用、建议与风险分组、底部执行元数据正常展示。
  expect(wrapper.text()).toContain('stack:frame-1')
  expect(wrapper.text()).toContain('修复建议')
  expect(wrapper.text()).toContain('风险')
  expect(wrapper.text()).toContain('模型 gpt-5')
  expect(wrapper.text()).toContain('Token 输入 1,200 / 输出 350')

  // 切换源码自动换行。
  const wrapButton = wrapper.find('.source-wrap-toggle')
  expect(wrapButton.attributes('aria-pressed')).toBe('false')
  await wrapButton.trigger('click')
  expect(wrapButton.attributes('aria-pressed')).toBe('true')
  expect(wrapper.find('.source-code-block').classes()).toContain('is-wrapped')

  // 点击“全部展开”展开第二条并展示其本地修改与验证命令退出码。
  const batchButton = wrapper.findAll('.analysis-toolbar-actions button').find(btn => btn.text() === '全部展开')
  expect(batchButton).toBeTruthy()
  await batchButton!.trigger('click')
  expect(wrapper.find('#analysis-report-body-r-older').exists()).toBe(true)
  expect(wrapper.find('#analysis-report-body-r-older').text()).toContain('改为安全调用并返回默认值')
  expect(wrapper.find('#analysis-report-body-r-older').text()).toContain('./gradlew :app:testDebugUnitTest')
  expect(wrapper.find('#analysis-report-body-r-older').text()).toContain('退出码 0')

  // 点击“全部收起”折叠所有详情区。
  const collapseAll = wrapper.findAll('.analysis-toolbar-actions button').find(btn => btn.text() === '全部收起')
  expect(collapseAll).toBeTruthy()
  await collapseAll!.trigger('click')
  expect(wrapper.find('#analysis-report-body-r-latest').exists()).toBe(false)
  expect(wrapper.find('#analysis-report-body-r-older').exists()).toBe(false)

  wrapper.unmount()
  list.mockRestore()
})

/** 所有报告文本按纯文本渲染，禁止执行或解析 HTML 标签。 */
it('对报告正文和源码中的 HTML 标签进行纯文本转义', async () => {
  await router.push('/apps/a/crashes/events/event')
  const xssReport = buildReport('r-xss', {
    result: {
      ...buildReport('r-xss').result!,
      summary: '<img src=x onerror=alert(1)>',
      sourceRefs: [{
        path: 'src/<b>Test.kt</b>',
        startLine: 1,
        endLine: 1,
        snippet: '<script>alert(1)</script>',
        snippetSha256: 'hash',
        currentCheck: 'UNAVAILABLE',
      }],
    },
  })
  const list = vi.spyOn(analysisApi, 'list').mockResolvedValueOnce([xssReport])
  const wrapper = panel()
  await flushPromises()
  expect(wrapper.find('img').exists()).toBe(false)
  expect(wrapper.find('script').exists()).toBe(false)
  expect(wrapper.text()).toContain('<img src=x onerror=alert(1)>')
  expect(wrapper.text()).toContain('<script>alert(1)</script>')
  wrapper.unmount()
  list.mockRestore()
})

/** 迟到的报告不可写回新事件。 */
it('切换事件清空旧数据并取消读取', async () => {
  /** 挂起首个请求。 */
  const list = vi.spyOn(analysisApi, 'list').mockImplementationOnce(() => new Promise(() => {})).mockResolvedValue([])
  /** 当前挂载。 */
  const wrapper = panel()
  await wrapper.setProps({ eventId: 'other' })
  await flushPromises()
  expect(list.mock.calls[0]?.[4]?.aborted).toBe(true)
  expect(wrapper.text()).toContain('暂无分析报告')
  wrapper.unmount()
  list.mockRestore()
})

/** 先分析后修复挂接在同一张报告卡片内，卡头反映最新状态并支持展开更早尝试。 */
it('合并展示主报告与多条挂接修复记录并拒绝非法挂接归属', async () => {
  await router.push('/apps/a/crashes/events/event')
  const merged = buildReport('r-merged', {
    repairs: [
      {
        repairId: 'rep-2',
        reportId: 'r-merged',
        appId: 'a',
        eventId: 'event',
        tokenName: '本地 Agent',
        createdAt: '2026-12-31T14:20:00Z',
        eventType: 'crash', schemaVersion: 6,
        repairStatus: 'APPLIED',
        verificationStatus: 'PASSED',
        contentExpired: false,
        result: {
          eventType: 'crash', schemaVersion: 6,
          reportId: 'r-merged',
          eventId: 'event',
          summary: '二次修复改为安全调用并通过单测',
          execution: { host: 'Antigravity', toolVersion: '0.7.0', mode: 'HOST_AGENT', metadataSource: 'HOST_REPORTED' },
          repair: {
            status: 'APPLIED',
            files: [{ path: 'android/app/CrashTestCases.kt', summary: '改为 ?. 并返回 0' }],
            reason: '完成最小修复',
            metadataSource: 'HOST_REPORTED',
          },
          verification: {
            status: 'PASSED',
            metadataSource: 'HOST_REPORTED',
            commands: [{ command: './gradlew :app:testDebugUnitTest', exitCode: 0, summary: 'all passed' }],
            reason: '本地单测通过',
          },
        },
      },
      {
        repairId: 'rep-1',
        reportId: 'r-merged',
        appId: 'a',
        eventId: 'event',
        tokenName: '本地 Agent',
        createdAt: '2026-12-31T14:10:00Z',
        eventType: 'crash', schemaVersion: 6,
        repairStatus: 'APPLIED',
        verificationStatus: 'FAILED',
        contentExpired: true,
        result: null,
      },
    ],
  })
  const fetch = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(Response.json([merged]))
  const wrapper = panel()
  await flushPromises()

  // 只渲染 1 张主报告卡片，卡头状态升级为最新修复结果而非原“未请求修复”。
  expect(wrapper.findAll('.analysis-report-card')).toHaveLength(1)
  const headerText = wrapper.find('.report-card-header').text()
  expect(headerText).toContain('已修改代码')
  expect(headerText).toContain('宿主验证通过')
  expect(headerText).toContain('2 次修复记录')
  expect(headerText).not.toContain('未请求修复')

  // 详情区展示最新修复摘要与命令，更早修复记录默认收起，点击后展开过期提示。
  expect(wrapper.text()).toContain('二次修复改为安全调用并通过单测')
  expect(wrapper.text()).toContain('退出码 0')
  expect(wrapper.text()).not.toContain('修复记录正文已过期')
  await wrapper.find('.repair-history-toggle').trigger('click')
  expect(wrapper.text()).toContain('修复记录正文已过期')

  // 归属错误的挂接修复记录应触发 PROTOCOL_INVALID。
  fetch.mockResolvedValueOnce(Response.json([{
    ...merged,
    repairs: [{ ...merged.repairs![0], reportId: 'other-report' }],
  }]))
  await expect(analysisApi.list('a', 'crash', 'event')).rejects.toMatchObject({ code: 'PROTOCOL_INVALID' })

  wrapper.unmount()
  fetch.mockRestore()
})

/** 切换类型时复制规范详情链接，绝不传播查询参数或片段。 */
it('按同一事件 ID 的不同类型生成链接和查询', async () => {
  const list = vi.spyOn(analysisApi, 'list').mockResolvedValue([]) // 隔离网络。
  const wrapper = panel() // 从崩溃切换到其他模块。
  for (const [eventType, path, label] of [
    ['anr', 'anrs/events', 'ANR'], ['jank', 'janks/events', '卡顿'],
    ['memory-leak', 'memory-leaks/reports', '内存泄漏'],
  ] as const) {
    await wrapper.setProps({ eventType })
    expect(list).toHaveBeenLastCalledWith('a', eventType, 'event', 0, expect.any(AbortSignal))
    expect(wrapper.findAllComponents(CopyableValue).map(button => button.props('value'))).toEqual(
      ['分析', '分析并修复'].map(verb => `请使用 apm-analyze ${verb}这个${label}事件并回传报告 ${location.origin}/console/apps/a/${path}/event`))
  }
  wrapper.unmount()
  list.mockRestore()
})
