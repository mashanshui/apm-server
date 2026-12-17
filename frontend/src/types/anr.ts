import type { CrashDiagnostics } from './crashDiagnostics'

/** 当前筛选绑定的查询条件。 */
export interface AnrFilters {
  /** Android 版本。 */ osVersion?: string
  /** 设备型号。 */ deviceModel?: string
  /** 仅详情查询使用。 */ fingerprint?: string
  /** 包含的起始时间。 */ from: string
  /** 不包含的结束时间。 */ to: string
  /** 可选应用版本。 */ appVersion: string
  /** 可选 Matrix 判定来源。 */ source: '' | 'message_timeout' | 'process_error_state'
}

/** 当前筛选范围内的事件和去重设备数量。 */
export interface AnrOverview {
  /** 当前问题数。 */ issueCount: number
  /** 应用 ID。 */ appId: string
  /** 包含的起始时间。 */ from: string
  /** 不包含的结束时间。 */ to: string
  /** 已接收的逻辑事件数。 */ eventCount: number
  /** 受影响的去重设备数。 */ deviceCount: number
}

/** 列表中的有限事件摘要。 */
export interface AnrEventSummary {
  /** 当前归组。 */ group: AnrGroup
  /** 系统。 */ osVersion: string
  /** 构建。 */ buildId: string
  /** 已脱敏标识。 */ anonymousDeviceId: string
  /** 原事件 ID。 */ eventId: string
  /** 原发生时间。 */ occurredAt: string
  /** 应用版本。 */ appVersion: string
  /** 版本号。 */ versionCode: number | null
  /** 设备型号。 */ deviceModel: string
  /** Matrix 判定来源。 */ source: AnrFilters['source']
}

/** 后端返回的游标分页。 */
export interface AnrEventPage {
  /** 应用 ID。 */ appId: string
  /** 包含的起始时间。 */ from: string
  /** 不包含的结束时间。 */ to: string
  /** 当前页摘要。 */ events: AnrEventSummary[]
  /** 不透明续页游标。 */ nextCursor: string | null
}

/** 单个文本分区的源端状态。 */
export interface AnrTextPartition {
  /** 实际采集状态。 */ status: 'ok' | 'partial' | 'unavailable' | 'skipped'
  /** 失败或截断原因。 */ reason?: string | null
  /** 是否已知截断。 */ truncated: boolean
  /** 原采集时间。 */ capturedAt?: number | null
  /** 已脱敏原文。 */ text?: string | null
  /** trace 的固定来源。 */ source?: string | null
}

/** 相对于 SDK 现场采样点的一条主线程调度记录。 */
export interface AnrDispatchRecord {
  /** 短消息组、长消息、无调度间隔或执行中消息。 */ type: 'short_group' | 'long_message' | 'dispatch_gap' | 'running'
  /** 相对采样点的开始时间，单位微秒。 */ startOffsetUs: number
  /** 已完成记录的结束时间，单位微秒。 */ endOffsetUs?: number | null
  /** 实际执行或间隔耗时，单位微秒。 */ wallTimeUs: number
  /** 主线程 CPU 耗时，缺失时未取得。 */ cpuTimeMs?: number | null
  /** 记录包含的消息数量。 */ count: number
  /** 已清理的 Handler 类名。 */ handler?: string | null
  /** 已清理的 Callback 类名。 */ callback?: string | null
}

/** 同一次 ANR 采样取得的有界调度快照。 */
export interface AnrDispatchTimeline {
  /** 快照的采集状态。 */ status: 'ok' | 'partial' | 'unavailable'
  /** 已知缺口或不可用原因。 */ reasons?: string[] | null
  /** 是否有记录因容量或字节预算被裁剪。 */ truncated: boolean
  /** SDK 现场采样的 Unix 毫秒。 */ capturedAt?: number | null
  /** 按时间升序排列的已完成记录。 */ history: AnrDispatchRecord[]
  /** 现场采样时尚未结束的消息。 */ running?: AnrDispatchRecord | null
}

/** 后台 Java 还原结果和实际 mapping 来源。 */
export interface AnrJavaView {
  /** 独立分区的处理状态。 */ status: 'pending' | 'failed' | 'partial' | 'symbolicated' | 'not_applicable'
  /** 安全处理原因。 */ reason?: string | null
  /** 可用的还原文本。 */ text?: string | null
  /** 符号文件 ID。 */ symbolFileId?: string | null
  /** 符号文件修订。 */ symbolFileRevision?: number | null
  /** 符号文件摘要。 */ symbolFileSha256?: string | null
  /** 处理时间。 */ processedAt?: string | null
}

/** 单个 ANR 的原始身份和现场。 */
export interface AnrEventDetail {
  /** 当前归组。 */ group: AnrGroup
  /** 原事件元数据。 */ metadata: {
    eventId: string; occurredAt: string; receivedAt: string; packageName: string; appVersion: string
    versionCode: number | null; buildId: string; osVersion: string; deviceModel: string
    environment: string; channel: string; sessionId: string | null; processId: string | null
    anonymousDeviceId: string | null
  }
  /** 不可变原始 ANR 载荷。 */ anr: {
    source: AnrFilters['source']; mainThreadStack?: string | null; mainThreadStackTruncated: boolean
    message?: string | null; messageWhenMillis?: number | null; foreground?: boolean | null; cgroup?: string | null
    anrInfo?: AnrTextPartition | null; trace?: AnrTextPartition | null; diagnostics?: CrashDiagnostics | null
    dispatchTimeline?: AnrDispatchTimeline | null
  }
  /** 主线程 Java 还原状态。 */ mainThreadJava: AnrJavaView
  /** trace 中 Java 帧还原状态。 */ traceJava: AnrJavaView
}

/** 脱敏归组。 */
export interface AnrGroup {
  /** 问题键。 */ fingerprint: string
  /** 规则版本。 */ fingerprintVersion: string
  /** 归组状态。 */ status: 'temporary' | 'formal' | 'single'
  /** 首帧或固定提示。 */ summary: string
}
/** 允许全局排序的列。 */
export type AnrSort = 'eventCount' | 'affectedDeviceCount' | 'lastSeenAt'
/** 已提交分页。 */
export interface AnrPage { page: number; sortBy: AnrSort; order: 'asc' | 'desc' }
/** 同一窗口的问题和分母。 */
export interface AnrIssues extends Pick<AnrOverview, 'issueCount' | 'deviceCount' | 'eventCount'> {
  /** 当前页。 */
  issues: Array<{ group: AnrGroup; lastSeenAt: string; eventCount: number; affectedDeviceCount: number
    appVersion?: string; versionCode?: number; buildId?: string }>
}
/** UTC 时间桶。 */
export interface AnrTrend {
  /** 粒度。 */ granularity: 'hour' | 'day'
  /** 时间序列。 */ points: Array<{ start: string; eventCount: number; deviceCount: number }>
}
