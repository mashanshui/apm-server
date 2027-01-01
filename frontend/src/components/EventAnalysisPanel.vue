<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import AppBadge from './common/AppBadge.vue'
import AppButton from './common/AppButton.vue'
import CopyableValue from './CopyableValue.vue'
import StatusMessage from './StatusMessage.vue'
import { analysisApi } from '../api/analysisApi'
import { errorMessage, isAbortError } from '../api/http'
import { formatDateTime, formatNumber, repairStates, verificationStates } from '../utils/format'
import type { AnalysisEventType, AnalysisRepairRecord, AnalysisReport, AnalysisResult } from '../types/analysis'

/** 语义徽章配色档位，与 AppBadge 保持一致。 */
type BadgeTone = 'primary' | 'success' | 'warning' | 'danger'

/** 源码单行展示结构。 */
interface SourceCodeLine {
  /** 对应源码文件中的实际行号。 */
  lineNumber: number
  /** 剥离公共前导缩进后的纯文本行内容。 */
  text: string
}

/** 建议或风险分组卡片结构。 */
interface AdvisoryGroup {
  /** 分组稳定标识。 */
  key: 'fixSuggestions' | 'validationSuggestions' | 'risks' | 'unknowns'
  /** 分组中文标题。 */
  label: string
  /** 分组视觉语义：行动建议或风险缺口。 */
  kind: 'action' | 'caution'
  /** 纯文本条目列表。 */
  items: string[]
}

/** 只接收当前事件身份。 */
const props = defineProps<{ appId: string; eventType: AnalysisEventType; eventId: string }>()
/** 使用路由自身的部署前缀和编码。 */
const router = useRouter()
/** 使用命名路由生成不携带筛选条件的规范事件链接。 */
const targets = {
  crash: { name: 'crash-event-detail', label: '崩溃' },
  anr: { name: 'anr-event-detail', label: 'ANR' },
  jank: { name: 'jank-event-detail', label: '卡顿' },
  'memory-leak': { name: 'memory-leak-report-detail', label: '内存泄漏' },
} satisfies Record<AnalysisEventType, { name: string; label: string }>
/** 不复制当前页面的筛选参数或片段。 */
const link = computed(() => new URL(router.resolve({
  name: targets[props.eventType].name, params: { appId: props.appId, eventId: props.eventId },
}).href, window.location.origin).href)
/** 当前页报告。 */
const reports = ref<AnalysisReport[]>([])
/** 从零开始的页码。 */
const page = ref(0)
/** 当前请求状态。 */
const loading = ref(false)
/** 可重试的失败信息。 */
const error = ref('')
/** 已展开详情的报告标识集合，默认仅展开当前页首条有效报告。 */
const expandedIds = ref<Set<string>>(new Set())
/** 已展开历史修复尝试列表的报告标识集合。 */
const expandedRepairHistoryIds = ref<Set<string>>(new Set())
/** 已开启自动换行的源码片段键集合。 */
const wrappedSources = ref<Set<string>>(new Set())
/** 通过请求身份丢弃迟到的旧响应。 */
let pending: AbortController | undefined

/** 当前页所有支持展开详情的有效报告标识。 */
const expandableIds = computed(() => reports.value.filter(isExpandableReport).map(item => item.reportId))
/** 当前页是否已全部展开有效报告。 */
const allExpanded = computed(() => expandableIds.value.length > 0 && expandableIds.value.every(id => expandedIds.value.has(id)))

/**
 * 获取单份报告按时间倒序排列的挂接修复记录列表。
 *
 * @param item 单条分析报告
 * @returns 挂接修复记录数组
 */
function appendedRepairs(item: AnalysisReport): AnalysisRepairRecord[] {
  return item.repairs ?? []
}

/**
 * 获取单份报告最新一条挂接修复记录。
 *
 * @param item 单条分析报告
 * @returns 最新修复记录，无挂接记录时返回 null
 */
function latestRepair(item: AnalysisReport): AnalysisRepairRecord | null {
  return appendedRepairs(item)[0] ?? null
}

/**
 * 获取报告更早的追加修复记录（不含最新一条）。
 *
 * @param item 单条分析报告
 * @returns 历史修复尝试数组
 */
function earlierRepairs(item: AnalysisReport): AnalysisRepairRecord[] {
  return appendedRepairs(item).slice(1)
}

/**
 * 获取报告卡头应展示的有效修改状态：优先取最新挂接修复状态，否则取主报告自身状态。
 *
 * @param item 单条分析报告
 * @returns 修改状态枚举，缺失时返回 undefined
 */
function effectiveRepairStatus(item: AnalysisReport): NonNullable<AnalysisResult['repair']>['status'] | undefined {
  return latestRepair(item)?.repairStatus ?? item.result?.repair?.status
}

/**
 * 获取报告卡头应展示的有效验证状态：优先取最新挂接修复验证状态，否则取主报告自身状态。
 *
 * @param item 单条分析报告
 * @returns 验证状态枚举，缺失时返回 undefined
 */
function effectiveVerificationStatus(item: AnalysisReport): NonNullable<AnalysisResult['verification']>['status'] | undefined {
  return latestRepair(item)?.verificationStatus ?? item.result?.verification?.status
}

/**
 * 判断报告是否具备可展开的正文或挂接修复记录。
 *
 * @param item 单条分析报告
 * @returns 未过期正文或存在挂接修复记录时返回 true
 */
function isExpandableReport(item: AnalysisReport): boolean {
  return (!item.contentExpired && Boolean(item.result)) || appendedRepairs(item).length > 0
}

/**
 * 判断指定报告当前是否处于展开状态。
 *
 * @param reportId 报告唯一标识
 * @returns 已展开时返回 true
 */
function isReportExpanded(reportId: string): boolean {
  return expandedIds.value.has(reportId)
}

/**
 * 切换单条报告详情的展开与收起状态。
 *
 * @param reportId 报告唯一标识
 */
function toggleReport(reportId: string): void {
  /** 复制集合以触发响应式更新。 */
  const next = new Set(expandedIds.value)
  if (next.has(reportId)) {
    next.delete(reportId)
  } else {
    next.add(reportId)
  }
  expandedIds.value = next
  console.debug('[AI分析] 切换报告展开状态', { reportId, expanded: next.has(reportId) })
}

/**
 * 判断指定报告的更早修复历史是否处于展开状态。
 *
 * @param reportId 报告唯一标识
 * @returns 已展开时返回 true
 */
function isRepairHistoryExpanded(reportId: string): boolean {
  return expandedRepairHistoryIds.value.has(reportId)
}

/**
 * 切换指定报告更早修复尝试列表的展开状态。
 *
 * @param reportId 报告唯一标识
 */
function toggleRepairHistory(reportId: string): void {
  /** 复制集合以触发响应式更新。 */
  const next = new Set(expandedRepairHistoryIds.value)
  if (next.has(reportId)) {
    next.delete(reportId)
  } else {
    next.add(reportId)
  }
  expandedRepairHistoryIds.value = next
  console.debug('[AI分析] 切换历史修复记录展开状态', { reportId, expanded: next.has(reportId) })
}

/**
 * 在多条报告场景下批量展开或收起当前页全部有效报告。
 */
function toggleAllReports(): void {
  /** 目标展开状态与当前状态相反。 */
  const shouldExpand = !allExpanded.value
  expandedIds.value = shouldExpand ? new Set(expandableIds.value) : new Set()
  console.debug('[AI分析] 批量切换报告展开状态', { expanded: shouldExpand, count: expandableIds.value.length })
}

/**
 * 生成单个源码引用块的唯一界面键。
 *
 * @param reportId 报告唯一标识
 * @param index 源码引用序号
 * @returns 唯一键字符串
 */
function sourceBlockKey(reportId: string, index: number): string {
  return `${reportId}:${index}`
}

/**
 * 判断指定源码片段是否启用了自动换行。
 *
 * @param reportId 报告唯一标识
 * @param index 源码引用序号
 * @returns 已启用自动换行时返回 true
 */
function isSourceWrapped(reportId: string, index: number): boolean {
  return wrappedSources.value.has(sourceBlockKey(reportId, index))
}

/**
 * 切换指定源码片段的自动换行状态。
 *
 * @param reportId 报告唯一标识
 * @param index 源码引用序号
 */
function toggleSourceWrap(reportId: string, index: number): void {
  /** 当前源码块唯一键。 */
  const key = sourceBlockKey(reportId, index)
  /** 复制集合以触发响应式更新。 */
  const next = new Set(wrappedSources.value)
  if (next.has(key)) {
    next.delete(key)
  } else {
    next.add(key)
  }
  wrappedSources.value = next
  console.debug('[AI分析] 切换源码片段自动换行', { key, wrapped: next.has(key) })
}

/**
 * 将源码片段规范化为带真实行号的纯文本行，并剥离所有非空行的公共前导缩进。
 *
 * @param snippet 宿主回传的原始源码文本
 * @param startLine 片段在原文件中的起始行号
 * @returns 带行号的纯文本行列表
 */
function formatSourceLines(snippet: string, startLine: number): SourceCodeLine[] {
  /** 统一换行符并去掉末尾单个换行，避免多出无效空行。 */
  const normalized = snippet.replace(/\r\n?/g, '\n').replace(/\n$/, '')
  /** 原始拆分行。 */
  const rawLines = normalized ? normalized.split('\n') : ['']
  /** 提取所有非空行的前导空白字符序列。 */
  const indents = rawLines
    .filter(line => /\S/.test(line))
    .map(line => /^[ \t]*/.exec(line)?.[0] ?? '')
  /** 所有非空行共享的精确前导空白前缀，兼容空格与制表符。 */
  let commonIndent = indents[0] ?? ''
  for (let i = 1; i < indents.length && commonIndent.length > 0; i += 1) {
    /** 当前行前导空白。 */
    const current = indents[i]
    /** 逐字符缩小公共前缀长度。 */
    let shared = 0
    while (shared < commonIndent.length && shared < current.length && commonIndent[shared] === current[shared]) {
      shared += 1
    }
    commonIndent = commonIndent.slice(0, shared)
  }
  /** 起始行号兜底为 1。 */
  const baseLine = Number.isFinite(startLine) && startLine > 0 ? startLine : 1
  return rawLines.map((line, index) => ({
    lineNumber: baseLine + index,
    text: commonIndent && line.startsWith(commonIndent) ? line.slice(commonIndent.length) : line.trimEnd() ? line : '',
  }))
}

/**
 * 返回报告结论对应的中文文案与语义色调。
 *
 * @param conclusion 结论枚举值
 * @returns 中文标签和徽章色调
 */
function conclusionMeta(conclusion: AnalysisResult['conclusion'] | undefined): { label: string; tone: BadgeTone } {
  if (conclusion === 'INSUFFICIENT_EVIDENCE') {
    return { label: '证据不足', tone: 'warning' }
  }
  return { label: '根因候选', tone: 'primary' }
}

/**
 * 将修复状态映射为对应的语义徽章色调。
 *
 * @param status 修复状态枚举
 * @returns 徽章色调；中性状态返回 undefined
 */
function repairBadgeTone(status: NonNullable<AnalysisResult['repair']>['status']): BadgeTone | undefined {
  switch (status) {
    case 'APPLIED':
      return 'success'
    case 'PARTIAL':
    case 'CONFLICT':
      return 'warning'
    case 'FAILED':
      return 'danger'
    default:
      return undefined
  }
}

/**
 * 将验证状态映射为对应的语义徽章色调。
 *
 * @param status 验证状态枚举
 * @returns 徽章色调；未运行返回 undefined
 */
function verificationBadgeTone(status: NonNullable<AnalysisResult['verification']>['status']): BadgeTone | undefined {
  switch (status) {
    case 'PASSED':
      return 'success'
    case 'FAILED':
      return 'danger'
    default:
      return undefined
  }
}

/**
 * 返回源码提交时核对结果的文案与语义色调。
 *
 * @param currentCheck 提交时核对枚举
 * @returns 中文标签和徽章色调
 */
function sourceCheckMeta(currentCheck: AnalysisResult['sourceRefs'][number]['currentCheck']): { label: string; tone?: BadgeTone } {
  if (currentCheck === 'CURRENT_MATCH') {
    return { label: '提交时核对 · 与当前代码相符', tone: 'success' }
  }
  if (currentCheck === 'CURRENT_DIFFERENT') {
    return { label: '提交时核对 · 与当前代码不同', tone: 'warning' }
  }
  return { label: '提交时核对 · 无法核验' }
}

/**
 * 判断详情区是否需要渲染主报告自带的「本地修改」区块；未请求修复且无文件变动时省略空块。
 *
 * @param repair 宿主自报修改信息
 * @returns 需要展开详情区块时返回 true
 */
function shouldShowRepairDetail(repair: AnalysisResult['repair']): boolean {
  if (!repair) return false
  return repair.status !== 'NOT_REQUESTED' || Boolean(repair.files?.length)
}

/**
 * 判断详情区是否需要渲染主报告自带的「验证结果」区块；尚未验证且无执行命令时省略空块。
 *
 * @param verification 宿主自报验证信息
 * @returns 需要展开详情区块时返回 true
 */
function shouldShowVerificationDetail(verification: AnalysisResult['verification']): boolean {
  if (!verification) return false
  return verification.status !== 'NOT_RUN' || Boolean(verification.commands?.length)
}

/**
 * 组装非空的建议与风险分组列表，供双栏卡片网格渲染。
 *
 * @param result 分析报告正文
 * @returns 含条目的分组数组
 */
function advisoryGroups(result: AnalysisResult): AdvisoryGroup[] {
  /** 固定顺序的候选分组。 */
  const groups: AdvisoryGroup[] = [
    { key: 'fixSuggestions', label: '修复建议', kind: 'action', items: result.fixSuggestions ?? [] },
    { key: 'validationSuggestions', label: '验证建议', kind: 'action', items: result.validationSuggestions ?? [] },
    { key: 'risks', label: '风险', kind: 'caution', items: result.risks ?? [] },
    { key: 'unknowns', label: '未知项', kind: 'caution', items: result.unknowns ?? [] },
  ]
  return groups.filter(group => group.items.length > 0)
}

/**
 * 汇总宿主自报的执行环境与用量元数据，用于底部轻量脚注展示。
 *
 * @param result 分析报告正文
 * @returns 非空元数据文案列表
 */
function executionFooterItems(result: AnalysisResult): string[] {
  /** 收集有效元信息项。 */
  const items: string[] = []
  /** 执行来源信息。 */
  const execution = result.execution
  if (execution?.modelId) {
    /** 避免 provider 与 model 重复前缀。 */
    const modelLabel = execution.providerId && !execution.modelId.startsWith(`${execution.providerId}/`)
      ? `${execution.providerId}/${execution.modelId}`
      : execution.modelId
    items.push(`模型 ${modelLabel}`)
  }
  if (execution?.hostVersion) {
    items.push(`宿主 ${execution.hostVersion}`)
  }
  if (execution?.toolVersion) {
    items.push(`工具 v${execution.toolVersion}`)
  }
  /** 仅在存在非空 token 计数时补充用量摘要。 */
  const usage = result.usage
  if (usage && (usage.inputTokens !== null || usage.outputTokens !== null)) {
    /** 输入与输出计数分段。 */
    const parts: string[] = []
    if (usage.inputTokens !== null) parts.push(`输入 ${formatNumber(usage.inputTokens)}`)
    if (usage.outputTokens !== null) parts.push(`输出 ${formatNumber(usage.outputTokens)}`)
    items.push(`Token ${parts.join(' / ')}`)
  }
  return items
}

/**
 * 判断报告卡片左侧语义色条样式类。
 *
 * @param item 单条分析报告
 * @returns 语义状态类名
 */
function reportToneClass(item: AnalysisReport): string {
  if (item.contentExpired || !item.result) return 'is-neutral'
  return item.result.conclusion === 'INSUFFICIENT_EVIDENCE' ? 'is-warning' : 'is-primary'
}

/**
 * 切换事件或失权时立即释放旧正文与交互状态。
 */
function reset(): void {
  pending?.abort()
  reports.value = []
  expandedIds.value = new Set()
  expandedRepairHistoryIds.value = new Set()
  wrappedSources.value = new Set()
  loading.value = false
  error.value = ''
}

/**
 * 手动刷新或切换历史页，加载完成后默认仅展开当前页第一条有效报告。
 *
 * @param target 从零开始的目标页码
 */
async function load(target: number): Promise<void> {
  reset()
  page.value = target
  /** 本次请求的独立取消信号。 */
  const current = pending = new AbortController()
  loading.value = true
  try {
    /** 后端按事件倒序返回本页。 */
    const items = await analysisApi.list(props.appId, props.eventType, props.eventId, target, current.signal)
    if (!current.signal.aborted) {
      reports.value = items
      /** 默认展开当前页第一条可展开的报告。 */
      const firstExpandable = items.find(isExpandableReport)
      expandedIds.value = firstExpandable ? new Set([firstExpandable.reportId]) : new Set()
      console.debug('[AI分析] 已加载报告', { page: target, count: items.length, defaultExpanded: firstExpandable?.reportId ?? null })
    }
  } catch (failure) {
    if (!current.signal.aborted && !isAbortError(failure)) {
      error.value = errorMessage(failure)
      console.warn('[AI分析] 报告读取失败', { page: target, message: error.value })
    }
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}

watch(() => [props.appId, props.eventType, props.eventId], () => load(0), { immediate: true })
window.addEventListener('apm:auth-expired', reset)
onBeforeUnmount(() => { window.removeEventListener('apm:auth-expired', reset); reset() })
</script>

<template>
  <section class="panel detail-card analysis-panel" aria-label="AI分析">
    <!-- 顶部引导与快捷指令栏 -->
    <div class="analysis-guide">
      <div class="analysis-guide-main">
        <div class="analysis-guide-copy">
          <h2>AI分析</h2>
          <p>在当前项目中打开已配置 apm-analyze 的 AI Agent，发送详情页链接即可分析并回传报告。明确要求修复时才会修改源码。</p>
        </div>
        <div class="analysis-guide-actions">
          <CopyableValue show-label button-only variant="primary" label="分析指令" button-text="复制分析指令" :value="'请使用 apm-analyze 分析这个' + targets[eventType].label + '事件并回传报告 ' + link" />
          <CopyableValue show-label button-only label="修复指令" button-text="复制分析并修复指令" :value="'请使用 apm-analyze 分析并修复这个' + targets[eventType].label + '事件并回传报告 ' + link" />
        </div>
      </div>
      <p class="analysis-workspace-hint">
        <svg class="analysis-hint-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" aria-hidden="true">
          <circle cx="8" cy="8" r="6.5" stroke="currentColor" stroke-width="1.3" />
          <path d="M8 7.2V11.2M8 4.8H8.01" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
        </svg>
        <span>分析使用当前工作区，可能包含未提交改动，与历史 APK 存在差异。</span>
      </p>
    </div>

    <!-- 历史报告工具栏 -->
    <div class="analysis-toolbar">
      <div class="analysis-toolbar-title">
        <h3>历史报告</h3>
        <AppBadge v-if="!loading && !error && reports.length" single-line>本页 {{ reports.length }} 条</AppBadge>
      </div>
      <div class="analysis-toolbar-actions">
        <AppButton v-if="expandableIds.length > 1" size="sm" @click="toggleAllReports">
          {{ allExpanded ? '全部收起' : '全部展开' }}
        </AppButton>
        <AppButton size="sm" :disabled="loading" @click="load(0)">{{ loading ? '刷新中…' : '刷新历史' }}</AppButton>
      </div>
    </div>

    <StatusMessage v-if="loading" kind="loading" message="正在加载报告" />
    <StatusMessage v-else-if="error" kind="error" :message="error" @retry="load(page)" />
    <StatusMessage v-else-if="!reports.length" kind="empty" :message="page ? '已到最后一页' : '暂无分析报告，回传后请刷新历史'" />

    <!-- 历史报告卡片列表 -->
    <div v-else class="analysis-report-list">
      <article
        v-for="(item, position) in reports"
        :key="item.reportId"
        class="analysis-report-card"
        :class="[reportToneClass(item), { 'is-expanded': isReportExpanded(item.reportId) }]"
      >
        <!-- 报告摘要卡头 -->
        <header class="report-card-header">
          <div class="report-header-row">
            <div class="report-badges">
              <AppBadge v-if="item.contentExpired" single-line>正文已过期</AppBadge>
              <AppBadge v-else-if="item.result" :tone="conclusionMeta(item.result.conclusion).tone" single-line>
                {{ conclusionMeta(item.result.conclusion).label }}
              </AppBadge>
              <AppBadge v-else tone="warning" single-line>格式不支持</AppBadge>

              <AppBadge v-if="page === 0 && position === 0" tone="primary" single-line>最新</AppBadge>

              <template v-if="(!item.contentExpired && item.result) || appendedRepairs(item).length">
                <span class="report-host-tag">{{ item.result?.execution?.host ?? latestRepair(item)?.result?.execution?.host ?? '宿主' }} 自报</span>
                <AppBadge
                  v-if="effectiveRepairStatus(item)"
                  :tone="repairBadgeTone(effectiveRepairStatus(item)!)"
                  single-line
                >
                  {{ repairStates[effectiveRepairStatus(item)!] ?? effectiveRepairStatus(item) }}
                </AppBadge>
                <AppBadge
                  v-if="effectiveVerificationStatus(item)"
                  :tone="verificationBadgeTone(effectiveVerificationStatus(item)!)"
                  single-line
                >
                  {{ verificationStates[effectiveVerificationStatus(item)!] ?? effectiveVerificationStatus(item) }}
                </AppBadge>
                <AppBadge v-if="appendedRepairs(item).length > 1" single-line>
                  {{ appendedRepairs(item).length }} 次修复记录
                </AppBadge>
              </template>
            </div>

            <div class="report-header-right">
              <span class="report-meta">
                <time>{{ formatDateTime(item.createdAt) }}</time>
                <span class="report-meta-sep" aria-hidden="true">·</span>
                <span class="report-token-name">{{ item.tokenName ?? '来源 Token 不可用' }}</span>
                <span class="report-meta-sep" aria-hidden="true">·</span>
                <span>版本 {{ item.schemaVersion }}</span>
              </span>
              <button
                v-if="isExpandableReport(item)"
                type="button"
                class="report-toggle-button"
                :aria-expanded="isReportExpanded(item.reportId)"
                :aria-controls="`analysis-report-body-${item.reportId}`"
                @click="toggleReport(item.reportId)"
              >
                <span>{{ isReportExpanded(item.reportId) ? '收起详情' : '展开详情' }}</span>
                <svg
                  class="report-toggle-chevron"
                  :class="{ 'is-open': isReportExpanded(item.reportId) }"
                  viewBox="0 0 16 16"
                  width="14"
                  height="14"
                  fill="none"
                  aria-hidden="true"
                >
                  <path d="M4.2 6.2L8 10L11.8 6.2" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
                </svg>
              </button>
            </div>
          </div>

          <p v-if="item.contentExpired" class="report-expired-note">报告正文已过期，当前仅保留提交元数据。</p>
          <p v-else-if="item.result" class="report-summary analysis-text">{{ item.result.summary }}</p>
          <p v-else class="report-expired-note">该报告格式暂不支持展示</p>
        </header>

        <!-- 报告结构化详情区 -->
        <div
          v-if="isExpandableReport(item) && isReportExpanded(item.reportId)"
          :id="`analysis-report-body-${item.reportId}`"
          class="report-card-body"
        >
          <template v-if="!item.contentExpired && item.result">
            <!-- 1. 根因候选 -->
            <section v-if="item.result.candidates?.length" class="report-section">
              <div class="report-section-head">
                <h4>根因候选</h4>
                <span class="report-section-count">{{ item.result.candidates.length }} 项</span>
              </div>
              <div class="candidate-list">
                <div v-for="(candidate, index) in item.result.candidates" :key="index" class="candidate-card">
                  <div class="candidate-title-row">
                    <span class="candidate-index">#{{ index + 1 }}</span>
                    <h5>{{ candidate.title }}</h5>
                  </div>
                  <p class="candidate-reason analysis-text">{{ candidate.reason }}</p>
                  <div v-if="candidate.evidenceRefs?.length" class="evidence-ref-list" aria-label="证据引用">
                    <span class="evidence-ref-label">证据引用</span>
                    <code v-for="(refItem, refIndex) in candidate.evidenceRefs" :key="refIndex" class="evidence-ref-chip">{{ refItem }}</code>
                  </div>
                </div>
              </div>
            </section>

            <!-- 2. 源码引用 -->
            <section v-if="item.result.sourceRefs?.length" class="report-section">
              <div class="report-section-head">
                <h4>源码引用</h4>
                <span class="report-section-count">{{ item.result.sourceRefs.length }} 处</span>
              </div>
              <div class="source-ref-list">
                <div v-for="(source, index) in item.result.sourceRefs" :key="index" class="source-card">
                  <div class="source-card-header">
                    <div class="source-location">
                      <code class="source-path">{{ source.path }}:{{ source.startLine }}–{{ source.endLine }}</code>
                      <CopyableValue button-only label="源码位置" :value="`${source.path}:${source.startLine}-${source.endLine}`" />
                    </div>
                    <div class="source-header-meta">
                      <AppBadge :tone="sourceCheckMeta(source.currentCheck).tone" single-line>
                        {{ sourceCheckMeta(source.currentCheck).label }}
                      </AppBadge>
                      <button
                        type="button"
                        class="source-wrap-toggle"
                        :aria-pressed="isSourceWrapped(item.reportId, index) ? 'true' : 'false'"
                        @click="toggleSourceWrap(item.reportId, index)"
                      >
                        {{ isSourceWrapped(item.reportId, index) ? '关闭换行' : '自动换行' }}
                      </button>
                    </div>
                  </div>
                  <div class="source-code-block" :class="{ 'is-wrapped': isSourceWrapped(item.reportId, index) }">
                    <div
                      v-for="line in formatSourceLines(source.snippet, source.startLine)"
                      :key="line.lineNumber"
                      class="source-code-line"
                    >
                      <span class="source-line-no" aria-hidden="true">{{ line.lineNumber }}</span>
                      <code class="source-line-text">{{ line.text || ' ' }}</code>
                    </div>
                  </div>
                </div>
              </div>
            </section>
          </template>

          <!-- 3. 挂接的后续修复与验证记录（先分析后修复合并展示） -->
          <section v-if="latestRepair(item)" class="report-section">
            <div class="report-section-head">
              <h4>本地修改与验证</h4>
              <AppBadge :tone="repairBadgeTone(latestRepair(item)!.repairStatus)" single-line>
                {{ repairStates[latestRepair(item)!.repairStatus] ?? latestRepair(item)!.repairStatus }}
              </AppBadge>
              <AppBadge :tone="verificationBadgeTone(latestRepair(item)!.verificationStatus)" single-line>
                {{ verificationStates[latestRepair(item)!.verificationStatus] ?? latestRepair(item)!.verificationStatus }}
              </AppBadge>
              <span class="repair-record-meta">
                {{ formatDateTime(latestRepair(item)!.createdAt) }}
                · {{ latestRepair(item)!.result?.execution?.host ?? '宿主' }} 自报
                <template v-if="latestRepair(item)!.tokenName"> · {{ latestRepair(item)!.tokenName }}</template>
              </span>
            </div>
            <div class="outcome-card">
              <p v-if="latestRepair(item)!.contentExpired" class="report-expired-note">修复记录正文已过期，当前仅保留提交元数据。</p>
              <template v-else-if="latestRepair(item)!.result">
                <p class="repair-record-summary analysis-text">{{ latestRepair(item)!.result!.summary }}</p>
                <p v-if="latestRepair(item)!.result!.repair.reason" class="outcome-reason analysis-text">{{ latestRepair(item)!.result!.repair.reason }}</p>
                <ul v-if="latestRepair(item)!.result!.repair.files?.length" class="repair-file-list">
                  <li v-for="file in latestRepair(item)!.result!.repair.files" :key="file.path" class="repair-file-item">
                    <code class="repair-file-path">{{ file.path }}</code>
                    <span v-if="file.summary" class="repair-file-summary analysis-text">{{ file.summary }}</span>
                  </li>
                </ul>
                <div v-if="shouldShowVerificationDetail(latestRepair(item)!.result!.verification)" class="repair-verification-group">
                  <p v-if="latestRepair(item)!.result!.verification.reason" class="outcome-reason analysis-text">{{ latestRepair(item)!.result!.verification.reason }}</p>
                  <div v-if="latestRepair(item)!.result!.verification.commands?.length" class="command-list">
                    <div v-for="(check, index) in latestRepair(item)!.result!.verification.commands" :key="index" class="command-card">
                      <div class="command-card-header">
                        <div class="command-line-wrap">
                          <span class="command-prompt" aria-hidden="true">$</span>
                          <code class="command-text">{{ check.command }}</code>
                        </div>
                        <div class="command-header-actions">
                          <CopyableValue button-only label="验证命令" :value="check.command" />
                          <AppBadge :tone="check.exitCode === 0 ? 'success' : 'danger'" single-line>
                            退出码 {{ check.exitCode }}
                          </AppBadge>
                        </div>
                      </div>
                      <p v-if="check.summary" class="command-summary analysis-text">{{ check.summary }}</p>
                    </div>
                  </div>
                </div>
              </template>
            </div>

            <!-- 更早修复尝试折叠区 -->
            <div v-if="earlierRepairs(item).length" class="repair-history-wrap">
              <button
                type="button"
                class="repair-history-toggle"
                :aria-expanded="isRepairHistoryExpanded(item.reportId)"
                @click="toggleRepairHistory(item.reportId)"
              >
                {{ isRepairHistoryExpanded(item.reportId)
                  ? '收起更早修复记录'
                  : `查看更早的 ${earlierRepairs(item).length} 次修复记录` }}
              </button>
              <div v-if="isRepairHistoryExpanded(item.reportId)" class="repair-history-list">
                <div v-for="record in earlierRepairs(item)" :key="record.repairId" class="repair-history-item">
                  <div class="repair-history-head">
                    <AppBadge :tone="repairBadgeTone(record.repairStatus)" single-line>
                      {{ repairStates[record.repairStatus] ?? record.repairStatus }}
                    </AppBadge>
                    <AppBadge :tone="verificationBadgeTone(record.verificationStatus)" single-line>
                      {{ verificationStates[record.verificationStatus] ?? record.verificationStatus }}
                    </AppBadge>
                    <span class="repair-record-meta">
                      {{ formatDateTime(record.createdAt) }}
                      · {{ record.result?.execution?.host ?? '宿主' }} 自报
                      <template v-if="record.tokenName"> · {{ record.tokenName }}</template>
                    </span>
                  </div>
                  <p v-if="record.contentExpired" class="report-expired-note">修复记录正文已过期，当前仅保留提交元数据。</p>
                  <template v-else-if="record.result">
                    <p class="repair-record-summary analysis-text">{{ record.result.summary }}</p>
                    <ul v-if="record.result.repair.files?.length" class="repair-file-list">
                      <li v-for="file in record.result.repair.files" :key="file.path" class="repair-file-item">
                        <code class="repair-file-path">{{ file.path }}</code>
                        <span v-if="file.summary" class="repair-file-summary analysis-text">{{ file.summary }}</span>
                      </li>
                    </ul>
                    <div v-if="record.result.verification.commands?.length" class="command-list">
                      <div v-for="(check, index) in record.result.verification.commands" :key="index" class="command-card">
                        <div class="command-card-header">
                          <div class="command-line-wrap">
                            <span class="command-prompt" aria-hidden="true">$</span>
                            <code class="command-text">{{ check.command }}</code>
                          </div>
                          <div class="command-header-actions">
                            <CopyableValue button-only label="验证命令" :value="check.command" />
                            <AppBadge :tone="check.exitCode === 0 ? 'success' : 'danger'" single-line>
                              退出码 {{ check.exitCode }}
                            </AppBadge>
                          </div>
                        </div>
                        <p v-if="check.summary" class="command-summary analysis-text">{{ check.summary }}</p>
                      </div>
                    </div>
                  </template>
                </div>
              </div>
            </div>
          </section>

          <template v-if="!item.contentExpired && item.result">
            <!-- 4. 主报告自带的本地修改（一步到位分析并修复时展示） -->
            <section v-if="shouldShowRepairDetail(item.result.repair) && item.result.repair" class="report-section">
              <div class="report-section-head">
                <h4>{{ latestRepair(item) ? '首次报告内修改' : '本地修改' }}</h4>
                <AppBadge :tone="repairBadgeTone(item.result.repair.status)" single-line>
                  {{ repairStates[item.result.repair.status] ?? item.result.repair.status }}
                </AppBadge>
              </div>
              <div class="outcome-card">
                <p v-if="item.result.repair.reason" class="outcome-reason analysis-text">{{ item.result.repair.reason }}</p>
                <ul v-if="item.result.repair.files?.length" class="repair-file-list">
                  <li v-for="file in item.result.repair.files" :key="file.path" class="repair-file-item">
                    <code class="repair-file-path">{{ file.path }}</code>
                    <span v-if="file.summary" class="repair-file-summary analysis-text">{{ file.summary }}</span>
                  </li>
                </ul>
              </div>
            </section>

            <!-- 5. 主报告自带的验证结果（一步到位分析并修复时展示） -->
            <section v-if="shouldShowVerificationDetail(item.result.verification) && item.result.verification" class="report-section">
              <div class="report-section-head">
                <h4>{{ latestRepair(item) ? '首次报告内验证' : '验证结果' }}</h4>
                <AppBadge :tone="verificationBadgeTone(item.result.verification.status)" single-line>
                  {{ verificationStates[item.result.verification.status] ?? item.result.verification.status }}
                </AppBadge>
              </div>
              <div class="outcome-card">
                <p v-if="item.result.verification.reason" class="outcome-reason analysis-text">{{ item.result.verification.reason }}</p>
                <div v-if="item.result.verification.commands?.length" class="command-list">
                  <div v-for="(check, index) in item.result.verification.commands" :key="index" class="command-card">
                    <div class="command-card-header">
                      <div class="command-line-wrap">
                        <span class="command-prompt" aria-hidden="true">$</span>
                        <code class="command-text">{{ check.command }}</code>
                      </div>
                      <div class="command-header-actions">
                        <CopyableValue button-only label="验证命令" :value="check.command" />
                        <AppBadge :tone="check.exitCode === 0 ? 'success' : 'danger'" single-line>
                          退出码 {{ check.exitCode }}
                        </AppBadge>
                      </div>
                    </div>
                    <p v-if="check.summary" class="command-summary analysis-text">{{ check.summary }}</p>
                  </div>
                </div>
              </div>
            </section>

            <!-- 6. 建议与风险双栏卡片网格 -->
            <section v-if="advisoryGroups(item.result).length" class="report-section">
              <div class="advisory-grid" :class="{ 'is-single': advisoryGroups(item.result).length === 1 }">
                <div
                  v-for="group in advisoryGroups(item.result)"
                  :key="group.key"
                  class="advisory-card"
                  :class="`is-${group.kind}`"
                >
                  <div class="advisory-card-head">
                    <h5>{{ group.label }}</h5>
                    <span class="report-section-count">{{ group.items.length }}</span>
                  </div>
                  <ul class="advisory-list">
                    <li v-for="(entry, index) in group.items" :key="index" class="analysis-text">{{ entry }}</li>
                  </ul>
                </div>
              </div>
            </section>
          </template>

          <!-- 7. 底部平台免责声明与宿主元信息 -->
          <footer class="report-card-footer">
            <p class="report-disclaimer">源码片段、修改与测试结果由宿主提供，平台未独立验证。</p>
            <div v-if="item.result && executionFooterItems(item.result).length" class="report-execution-meta">
              <span v-for="(meta, index) in executionFooterItems(item.result)" :key="index" class="execution-meta-item">
                {{ meta }}
              </span>
            </div>
          </footer>
        </div>
      </article>
    </div>

    <!-- 分页栏复用全站样式 -->
    <div v-if="page || reports.length === 20" class="pagination-bar analysis-pagination">
      <span>第 {{ page + 1 }} 页</span>
      <div class="pagination-actions">
        <AppButton size="sm" :disabled="!page || loading" @click="load(page - 1)">上一页</AppButton>
        <AppButton size="sm" :disabled="reports.length < 20 || loading || page >= 1000" @click="load(page + 1)">下一页</AppButton>
      </div>
    </div>
  </section>
</template>

<style scoped>
.analysis-panel {
  margin-top: var(--space-14);
}

/* 顶部引导与快捷指令栏 */
.analysis-guide {
  padding: var(--space-14) var(--space-16);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-soft);
}

.analysis-guide-main {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-12) var(--space-16);
}

.analysis-guide-copy {
  flex: 1 1 320px;
  min-width: 0;
}

.analysis-guide-copy h2 {
  margin: 0 0 var(--space-4);
}

.analysis-guide-copy p {
  margin: 0;
  color: var(--muted);
  font-size: var(--font-size-12-5);
  line-height: var(--leading-1-55);
}

.analysis-guide-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-8);
  flex-shrink: 0;
}

.analysis-guide-actions :deep(.copy-label-button.button) {
  min-height: var(--control-md);
  padding: 0 var(--space-14);
  font-size: var(--font-size-12-5);
}

.analysis-workspace-hint {
  display: flex;
  align-items: center;
  gap: var(--space-6);
  margin: var(--space-10) 0 0;
  padding-top: var(--space-10);
  border-top: 1px solid var(--detail-line);
  color: var(--muted);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-5);
}

.analysis-hint-icon {
  flex: 0 0 auto;
  color: var(--muted);
}

/* 历史报告工具栏 */
.analysis-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-10);
  margin: var(--space-18) 0 var(--space-12);
}

.analysis-toolbar-title {
  display: flex;
  align-items: center;
  gap: var(--space-8);
  min-width: 0;
}

.analysis-toolbar-title h3 {
  margin: 0;
  color: var(--text-strong);
  font-size: var(--font-size-14);
  font-weight: 650;
}

.analysis-toolbar-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-8);
}

/* 报告卡片列表 */
.analysis-report-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-14);
}

.analysis-report-card {
  overflow: hidden;
  border: 1px solid var(--line);
  border-left: 3px solid var(--line-strong);
  border-radius: var(--radius-md);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  overflow-wrap: anywhere;
}

.analysis-report-card.is-primary {
  border-left-color: var(--primary);
}

.analysis-report-card.is-warning {
  border-left-color: var(--warning-accent);
}

.analysis-report-card.is-neutral {
  border-left-color: var(--line-strong);
  background: var(--surface-subtle);
}

/* 报告摘要卡头 */
.report-card-header {
  padding: var(--space-14) var(--space-16);
}

.analysis-report-card.is-expanded .report-card-header {
  border-bottom: 1px solid var(--detail-line);
  background: var(--surface-subtle);
}

.report-header-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-8) var(--space-14);
}

.report-badges {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-6);
  min-width: 0;
}

.report-host-tag {
  color: var(--text-secondary);
  font-size: var(--font-size-12);
  font-weight: 500;
  white-space: nowrap;
}

.report-header-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-10);
  margin-left: auto;
}

.report-meta {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-5);
  color: var(--muted);
  font-size: var(--font-size-12);
  font-variant-numeric: tabular-nums;
}

.report-meta-sep {
  color: var(--line-strong);
}

.report-token-name {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.report-toggle-button {
  display: inline-flex;
  align-items: center;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-9);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--primary);
  font-size: var(--font-size-12);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 140ms ease, background-color 140ms ease, color 140ms ease;
}

.report-toggle-button:hover {
  border-color: var(--primary-border);
  background: var(--primary-soft);
  color: var(--primary-dark);
}

.report-toggle-button:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 2px;
}

.report-toggle-chevron {
  transition: transform 140ms ease;
}

.report-toggle-chevron.is-open {
  transform: rotate(180deg);
}

.report-summary {
  margin: var(--space-10) 0 0;
  color: var(--text-strong);
  font-size: var(--font-size-13-5);
  font-weight: 500;
  line-height: var(--leading-1-6);
}

.report-expired-note {
  margin: var(--space-8) 0 0;
  color: var(--muted);
  font-size: var(--font-size-12-5);
  line-height: var(--leading-1-5);
}

/* 报告展开详情区 */
.report-card-body {
  display: flex;
  flex-direction: column;
  gap: var(--space-18);
  padding: var(--space-16);
}

.report-section {
  display: flex;
  flex-direction: column;
  gap: var(--space-10);
  min-width: 0;
}

.report-section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-8);
}

.report-section-head h4 {
  margin: 0;
  color: var(--text-strong);
  font-size: var(--font-size-13);
  font-weight: 650;
}

.report-section-count {
  color: var(--muted);
  font-size: var(--font-size-11-5);
  font-variant-numeric: tabular-nums;
}

.analysis-text {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

/* 1. 根因候选 */
.candidate-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-10);
}

.candidate-card {
  padding: var(--space-12) var(--space-14);
  border: 1px solid var(--detail-line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
}

.candidate-title-row {
  display: flex;
  align-items: baseline;
  gap: var(--space-8);
}

.candidate-index {
  flex: 0 0 auto;
  padding: var(--space-1) var(--space-6);
  border-radius: var(--radius-4);
  background: var(--primary-soft);
  color: var(--primary);
  font-family: var(--font-mono);
  font-size: var(--font-size-11);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.candidate-title-row h5 {
  margin: 0;
  color: var(--text-strong);
  font-size: var(--font-size-13);
  font-weight: 650;
  line-height: var(--leading-1-45);
}

.candidate-reason {
  margin: var(--space-6) 0 0;
  color: var(--text);
  font-size: var(--font-size-12-5);
  line-height: var(--leading-1-6);
}

.evidence-ref-list {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-6);
  margin-top: var(--space-8);
  padding-top: var(--space-8);
  border-top: 1px solid var(--detail-line);
}

.evidence-ref-label {
  color: var(--muted);
  font-size: var(--font-size-11);
  font-weight: 600;
}

.evidence-ref-chip {
  padding: var(--space-2) var(--space-6);
  border: 1px solid var(--line);
  border-radius: var(--radius-4);
  background: var(--surface);
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--font-size-11);
}

/* 2. 源码引用 */
.source-ref-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-12);
}

.source-card {
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
}

.source-card-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-8) var(--space-12);
  padding: var(--space-9) var(--space-12);
  border-bottom: 1px solid var(--line);
  background: var(--surface-soft);
}

.source-location {
  display: flex;
  align-items: center;
  gap: var(--space-6);
  min-width: 0;
  flex: 1 1 240px;
}

.source-path {
  color: var(--text-strong);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.source-header-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-8);
}

.source-wrap-toggle {
  padding: var(--space-3) var(--space-8);
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-4);
  background: var(--surface);
  color: var(--text-secondary);
  font-size: var(--font-size-11-5);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 140ms ease, color 140ms ease, background-color 140ms ease;
}

.source-wrap-toggle:hover,
.source-wrap-toggle[aria-pressed='true'] {
  border-color: var(--primary-border);
  background: var(--primary-soft);
  color: var(--primary);
}

.source-wrap-toggle:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 2px;
}

.source-code-block {
  margin: 0;
  padding: var(--space-10) 0;
  overflow-x: auto;
  background: var(--surface-code);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-6);
}

.source-code-line {
  display: grid;
  grid-template-columns: 44px minmax(0, 1fr);
  align-items: start;
  gap: var(--space-10);
  min-width: max-content;
  padding: 0 var(--space-14) 0 var(--space-8);
}

.source-code-block.is-wrapped .source-code-line {
  min-width: 0;
}

.source-line-no {
  color: var(--text-subdued);
  text-align: right;
  user-select: none;
  font-variant-numeric: tabular-nums;
}

.source-line-text {
  min-width: 0;
  color: var(--text-strong);
  font-family: var(--font-mono);
  white-space: pre;
}

.source-code-block.is-wrapped .source-line-text {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

/* 3, 4 & 5. 本地修改、挂接修复历史与验证结果 */
.outcome-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-10);
  padding: var(--space-12) var(--space-14);
  border: 1px solid var(--detail-line);
  border-radius: var(--radius-sm);
  background: var(--surface-soft);
}

.repair-record-meta {
  color: var(--muted);
  font-size: var(--font-size-11-5);
  font-variant-numeric: tabular-nums;
}

.repair-record-summary {
  margin: 0;
  color: var(--text-strong);
  font-size: var(--font-size-13);
  font-weight: 500;
  line-height: var(--leading-1-55);
}

.repair-verification-group {
  display: flex;
  flex-direction: column;
  gap: var(--space-8);
  padding-top: var(--space-8);
  border-top: 1px solid var(--detail-line);
}

.repair-history-wrap {
  display: flex;
  flex-direction: column;
  gap: var(--space-8);
}

.repair-history-toggle {
  align-self: flex-start;
  padding: var(--space-4) var(--space-10);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--primary);
  font-size: var(--font-size-12);
  font-weight: 600;
  cursor: pointer;
}

.repair-history-toggle:hover {
  border-color: var(--primary-border);
  background: var(--primary-soft);
}

.repair-history-toggle:focus-visible {
  outline: 2px solid var(--primary);
  outline-offset: 2px;
}

.repair-history-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-10);
}

.repair-history-item {
  display: flex;
  flex-direction: column;
  gap: var(--space-8);
  padding: var(--space-10) var(--space-12);
  border: 1px solid var(--detail-line);
  border-radius: var(--radius-sm);
  background: var(--surface);
}

.repair-history-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-6);
}

.outcome-reason {
  margin: 0;
  color: var(--text);
  font-size: var(--font-size-12-5);
  line-height: var(--leading-1-55);
}

.repair-file-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
  margin: 0;
  padding: 0;
  list-style: none;
}

.repair-file-item {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--space-4) var(--space-10);
  padding: var(--space-8) var(--space-10);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
}

.repair-file-path {
  color: var(--text-strong);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.repair-file-summary {
  color: var(--text-secondary);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-5);
}

.command-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-8);
}

.command-card {
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
}

.command-card-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-8) var(--space-10);
  padding: var(--space-8) var(--space-12);
  background: var(--surface-code);
}

.command-line-wrap {
  display: flex;
  align-items: baseline;
  gap: var(--space-6);
  min-width: 0;
  flex: 1 1 220px;
}

.command-prompt {
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  font-weight: 700;
  user-select: none;
}

.command-text {
  color: var(--text-strong);
  font-family: var(--font-mono);
  font-size: var(--font-size-12);
  overflow-wrap: anywhere;
}

.command-header-actions {
  display: flex;
  align-items: center;
  gap: var(--space-6);
  flex-shrink: 0;
}

.command-summary {
  margin: 0;
  padding: var(--space-8) var(--space-12);
  border-top: 1px solid var(--detail-line);
  color: var(--text-secondary);
  font-size: var(--font-size-12);
  line-height: var(--leading-1-55);
}

/* 6. 建议与风险双栏卡片网格 */
.advisory-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-12);
}

.advisory-grid.is-single {
  grid-template-columns: minmax(0, 1fr);
}

.advisory-card {
  padding: var(--space-12) var(--space-14);
  border: 1px solid var(--line);
  border-left: 3px solid var(--primary-border);
  border-radius: var(--radius-sm);
  background: var(--surface);
}

.advisory-card.is-caution {
  border-color: var(--warning-border);
  border-left-color: var(--warning-accent);
  background: var(--warning-soft);
}

.advisory-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-8);
  margin-bottom: var(--space-8);
}

.advisory-card-head h5 {
  margin: 0;
  color: var(--text-strong);
  font-size: var(--font-size-12-5);
  font-weight: 650;
}

.advisory-card.is-caution .advisory-card-head h5 {
  color: var(--warning-text);
}

.advisory-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
  margin: 0;
  padding-left: var(--space-16);
  color: var(--text);
  font-size: var(--font-size-12-5);
  line-height: var(--leading-1-55);
}

/* 7. 底部声明与执行元数据 */
.report-card-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-8) var(--space-16);
  padding-top: var(--space-12);
  border-top: 1px solid var(--detail-line);
  color: var(--muted);
  font-size: var(--font-size-11-5);
}

.report-disclaimer {
  margin: 0;
  line-height: var(--leading-1-5);
}

.report-execution-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-6) var(--space-12);
  font-variant-numeric: tabular-nums;
}

.execution-meta-item {
  white-space: nowrap;
}

/* 分页栏 */
.analysis-pagination {
  margin-top: var(--space-14);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
}

@media (max-width: 900px) {
  .advisory-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
