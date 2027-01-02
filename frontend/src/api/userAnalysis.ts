import { pathSegment, requestJson } from './http'

/** 详情页只在内存中传递一次筛选条件。 */
export interface IdentityTarget {
  /** 所属应用。 */ appId: string
  /** 发生时间。 */ occurredAt: string
  /** 所选字段。 */ field: 'deviceId' | 'sessionId' | 'processId'
  /** 原始字段值。 */ value: string
}

/** 一次性内存时间线，只使用设备与进程交集。 */
export interface MemoryTarget {
  /** 应用边界。 */ appId: string
  /** 原事件时间。 */ occurredAt: string
  /** 安装摘要。 */ deviceId: string
  /** 进程实例。 */ processId: string
  /** 是否仅能关联接收进程。 */ historical: boolean
}

/** 从 ANR 详情定向跳转前序卡顿时间线的一次性内存目标。 */
export interface AnrJankTarget {
  /** 固定目标标识，用于区分内存同进程入口。 */ kind: 'anr-jank'
  /** 所属应用边界。 */ appId: string
  /** 发生时间查询起点（毫秒，包含）。 */ fromMs: number
  /** 发生时间查询终点（毫秒，不包含）。 */ toMs: number
  /** 匿名设备摘要（64 位十六进制）。 */ deviceId: string
  /** 可选进程启动 ID（UUID v4）；同设备模式或缺省时不传入。 */ processId?: string
}

/** 用户分析支持的一次性内存跳转目标联合类型。 */
export type UserAnalysisTarget = IdentityTarget | MemoryTarget | AnrJankTarget

/** 用户分析支持的监控事件类型。 */
export type UserAnalysisEventType =
  | 'app_start'
  | 'java_crash'
  | 'native_crash'
  | 'anr'
  | 'jank'
  | 'memory_leak'
  | 'fps'
  | 'suspension'
  | 'memory_peak'

/** 用户分析查询返回的单条事件摘要。 */
export interface UserAnalysisItem {
  /** 事件标识。 */ eventId: string
  /** 监控类型。 */ type: UserAnalysisEventType
  /** 设备摘要。 */ deviceId: string
  /** 启动身份。 */ sessionId: string
  /** 进程身份。 */ processId: string
  /** 发生时间戳（毫秒）。 */ occurredAt: number
  /** 接收时间戳（毫秒）。 */ receivedAt: number
  /** 事件摘要文案。 */ summary: string
  /** 应用版本名。 */ appVersion: string
  /** 设备型号。 */ deviceModel: string
}

/** 用户分析查询请求体，身份条件仅通过 POST 请求体传递。 */
export interface UserAnalysisQueryRequest {
  /** 视图类型：列表或时间线。 */ view: 'list' | 'timeline'
  /** 时间筛选口径。 */ timeField: 'receivedAt' | 'occurredAt'
  /** 窗口起点（毫秒，包含）。 */ from: number
  /** 窗口终点（毫秒，不包含）。 */ to: number
  /** 监控类型筛选列表。 */ types: string[]
  /** 可选匿名设备摘要。 */ deviceId?: string
  /** 可选启动会话 ID。 */ sessionId?: string
  /** 可选进程启动 ID。 */ processId?: string
  /** 可选服务端分页游标。 */ cursor?: string | null
  /** 可选单页条数上限。 */ limit?: number
}

/** 用户分析查询分页响应。 */
export interface UserAnalysisQueryResponse {
  /** 当前页事件摘要列表。 */ items: UserAnalysisItem[]
  /** 下一页游标，无更多数据时为 null。 */ nextCursor: string | null
}

/** ANR 前序卡顿查询的时间锚点与半开查询区间。 */
export interface AnrPrecursorWindow {
  /** 时间锚点（毫秒）。 */ anchorMs: number
  /** 锚点来源：SDK 现场采样点或 ANR 发生时间。 */ anchorSource: 'capturedAt' | 'occurredAt'
  /** 查询窗口起点（毫秒，包含，不早于 Unix 纪元）。 */ fromMs: number
  /** 查询窗口终点（毫秒，不包含）。 */ toMs: number
}

/** ANR 前序卡顿向前追溯时长（60 秒）。 */
export const ANR_PRECURSOR_LOOKBACK_MS = 60_000
/** ANR 前序卡顿向后临界余量（5 秒，覆盖采样后刚结束的慢消息）。 */
export const ANR_PRECURSOR_LOOKAHEAD_MS = 5_000
/** 匿名设备摘要校验正则（64 位十六进制 SHA-256 摘要）。 */
const DEVICE_ID_PATTERN = /^[a-f0-9]{64}$/i
/** 进程启动 ID 校验正则（UUID v4）。 */
const PROCESS_ID_UUID_V4_PATTERN = /^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/i

/** 离开页面后不持久化任何身份。 */
let pending: UserAnalysisTarget | undefined

/**
 * 校验设备摘要是否为合法的 64 位十六进制字符串。
 *
 * @param value 待校验的设备摘要
 * @returns 是否为合法设备摘要
 */
export function isValidDeviceId(value: string | null | undefined): value is string {
  return typeof value === 'string' && DEVICE_ID_PATTERN.test(value)
}

/**
 * 校验进程启动 ID 是否为合法的 UUID v4 字符串。
 *
 * @param value 待校验的进程启动 ID
 * @returns 是否为合法 UUID v4 进程 ID
 */
export function isValidProcessId(value: string | null | undefined): value is string {
  return typeof value === 'string' && PROCESS_ID_UUID_V4_PATTERN.test(value)
}

/**
 * 判断一次性目标是否为 ANR 前序卡顿时间线目标。
 *
 * @param target 一次性预填目标
 * @returns 是否为 ANR 前序卡顿时间线目标
 */
export function isAnrJankTarget(target: UserAnalysisTarget | undefined): target is AnrJankTarget {
  return Boolean(target && 'kind' in target && target.kind === 'anr-jank')
}

/**
 * 判断一次性目标是否为内存同进程时间线目标。
 *
 * @param target 一次性预填目标
 * @returns 是否为内存同进程时间线目标
 */
export function isMemoryTarget(target: UserAnalysisTarget | undefined): target is MemoryTarget {
  return Boolean(target && !('kind' in target) && 'deviceId' in target)
}

/**
 * 计算 ANR 前序卡顿的时间锚点与 `[max(0, anchor - 60s), anchor + 5s)` 查询窗口。
 * 优先使用有效的 `dispatchTimeline.capturedAt` 以对齐消息调度时序图 0s 基准线，缺失或非法时回退至 `metadata.occurredAt`。
 *
 * @param capturedAt 消息调度时序图的 SDK 采样时间戳（毫秒）
 * @param occurredAt ANR 事件发生时间（ISO 字符串）
 * @returns 解析后的锚点与窗口；两者均无效时返回 null
 */
export function resolveAnrPrecursorWindow(
  capturedAt: number | null | undefined,
  occurredAt: string | null | undefined,
): AnrPrecursorWindow | null {
  // 优先采用非负安全整数且能构成合法日期的 SDK 采样点，与时序图 0s 对齐。
  if (typeof capturedAt === 'number' && Number.isSafeInteger(capturedAt) && capturedAt >= 0 && !Number.isNaN(new Date(capturedAt).getTime())) {
    return {
      anchorMs: capturedAt,
      anchorSource: 'capturedAt',
      fromMs: Math.max(0, capturedAt - ANR_PRECURSOR_LOOKBACK_MS),
      toMs: capturedAt + ANR_PRECURSOR_LOOKAHEAD_MS,
    }
  }
  /** 回退解析 ANR 发生时间。 */
  const parsedOccurredAt = typeof occurredAt === 'string' ? Date.parse(occurredAt) : Number.NaN
  if (Number.isFinite(parsedOccurredAt) && parsedOccurredAt >= 0) {
    return {
      anchorMs: parsedOccurredAt,
      anchorSource: 'occurredAt',
      fromMs: Math.max(0, parsedOccurredAt - ANR_PRECURSOR_LOOKBACK_MS),
      toMs: parsedOccurredAt + ANR_PRECURSOR_LOOKAHEAD_MS,
    }
  }
  return null
}

/**
 * 调用用户分析查询接口，统一通过 POST 请求体传递身份筛选条件。
 *
 * @param appId 所属应用标识
 * @param query 查询请求体
 * @param signal 可选取消信号
 * @returns 当前页事件摘要与下一页游标
 */
export async function queryUserAnalysis(
  appId: string,
  query: UserAnalysisQueryRequest,
  signal?: AbortSignal,
): Promise<UserAnalysisQueryResponse> {
  /** 用户分析查询接口路径。 */
  const url = `/api/v1/apps/${pathSegment(appId)}/user-analysis/query`
  try {
    /** 服务端返回的分页结果。 */
    const response = await requestJson<UserAnalysisQueryResponse>(url, {
      method: 'POST',
      signal,
      body: JSON.stringify(query),
    })
    console.info('[userAnalysis] 查询成功', { view: query.view, count: response.items.length, hasMore: response.nextCursor !== null })
    return response
  } catch (error) {
    if (!signal?.aborted) {
      console.warn('[userAnalysis] 查询失败', { view: query.view })
    }
    throw error
  }
}

/**
 * 记录本次一次性内存跳转目标，并返回仅撤销当前目标的取消函数。
 *
 * @param target 一次性跳转目标，缺省时清空待消费目标
 * @returns 仅撤销当前目标的取消回调
 */
export function prepareTarget(target?: UserAnalysisTarget) {
  pending = target
  // 取消旧跳转时，不清除随后发起的另一条跳转。
  return () => {
    if (pending === target) pending = undefined
  }
}

/**
 * 只消费一次且禁止跨应用使用。
 *
 * @param appId 目标页面所属应用标识
 * @returns 同应用的待消费目标；无目标或跨应用时返回 undefined
 */
export function takeTarget(appId: string): UserAnalysisTarget | undefined {
  /** 取出并立即清除。 */
  const target = pending
  pending = undefined
  return target?.appId === appId ? target : undefined
}
