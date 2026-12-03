export type MemoryLeakInterval = '5m' | 'hour' | 'day'
export type MemoryLeakTrendMetric = 'occurrences' | 'affectedDevices'
export type MemoryLeakIssueSort = 'occurrences' | 'affectedDevices' | 'lastOccurredAt'
export type MemoryLeakOrder = 'asc' | 'desc'
export type MemoryLeakStatus = 'ok' | 'no_data' | string

export interface MemoryLeakPathNode {
  reference: string
  referenceType: string
  declaredClass?: string | null
}

export interface MemoryLeakIssue {
  signature: string
  leakClass: string | null
  leakReason: string | null
  gcRoot: string | null
  path: MemoryLeakPathNode[]
  lastOccurredAt: string | null
  occurrences: number
  occurrenceRatio: number | null
  affectedDevices: number
  deviceRatio: number | null
  versions: string[]
}

export interface MemoryLeakIssuesResponse {
  appId: string
  from: string
  to: string
  total: number
  totalOccurrences: number
  totalAffectedDevices: number
  page: number
  pageSize: number
  items: MemoryLeakIssue[]
  status: MemoryLeakStatus
  dataSource: string
}

export interface MemoryLeakTrendPoint {
  bucketStart: string
  occurrenceCount: number
  affectedDeviceCount: number
}

export interface MemoryLeakTrendResponse {
  appId: string
  from: string
  to: string
  interval: MemoryLeakInterval
  points: MemoryLeakTrendPoint[]
  status: MemoryLeakStatus
  dataSource: string
}

/** 报告列表中的标量字段。 */
export interface MemoryLeakReportItem {
  /** 事件标识。 */ eventId: string
  /** 发生时间。 */ occurredAt: string
  /** 应用版本。 */ appVersion: string | null
  /** 应用版本号。 */ versionCode: number | null
  /** 设备型号。 */ deviceModel: string | null
  /** 设备厂商。 */ manufacturer: string | null
  /** Android SDK 版本。 */ sdkInt: number | null
  /** 当前页面或场景。 */ scene: string | null
  /** SDK 转储触发原因。 */ dumpReason: string | null
  /** 进程名称，不是进程 ID。 */ processName: string | null
  /** 设备 ID，对应匿名设备标识。 */ anonymousDeviceId: string | null
}

/** 应用级或按问题签名筛选的报告分页。 */
export interface MemoryLeakReportsResponse {
  /** 应用标识。 */ appId: string
  /** 包含的起始时间。 */ from: string
  /** 不包含的结束时间。 */ to: string
  /** 匹配报告总数。 */ total: number
  /** 当前页码。 */ page: number
  /** 每页数量。 */ pageSize: number
  /** 当前页报告。 */ items: MemoryLeakReportItem[]
  /** 数据状态。 */ status: MemoryLeakStatus
  /** 数据来源。 */ dataSource: string
}

/** 报告中解析出的疑似问题及其引用链。 */
export interface MemoryLeakReportPath {
  /** 问题签名。 */ signature: string
  /** GC Root 描述。 */ gcRoot: string | null
  /** SDK 判断原因。 */ leakReason: string | null
  /** 实例数。 */ instanceCount: number
  /** 有序引用节点。 */ path: MemoryLeakPathNode[]
}

/** 公开的报告元数据、解析路径和未经字段裁剪的 SDK 报告。 */
export interface MemoryLeakReportDetail extends MemoryLeakReportItem {
  /** 服务端接收时间。 */ receivedAt: string
  /** 应用包名。 */ packageName: string
  /** 启动 ID，对应客户端会话标识。 */ sessionId: string | null
  /** 进程 ID；历史报告可能缺失。 */ processId: string | null
  /** 构建标识。 */ buildId: string | null
  /** 运行环境。 */ environment: string | null
  /** 应用渠道。 */ channel: string | null
  /** 已解析的疑似问题。 */ paths: MemoryLeakReportPath[]
  /** 原始 SDK JSON，内部字段可能随 SDK 版本变化。 */ report: Record<string, unknown>
}

export interface MemoryLeakQueryFilters {
  from?: string
  to?: string
  appVersion?: string
  deviceModel?: string
  processName?: string
  scene?: string
  manufacturer?: string
  sdkInt?: string | number
  dumpReason?: string
  anonymousDeviceId?: string
  signature?: string
  keyword?: string
  page?: number
  pageSize?: number
  sort?: MemoryLeakIssueSort
  order?: MemoryLeakOrder
  interval?: MemoryLeakInterval
}

export interface MemoryLeakFilterForm {
  from: string
  to: string
  appVersion: string
  deviceModel: string
  processName: string
  scene: string
  manufacturer: string
  sdkInt: string
  dumpReason: string
  anonymousDeviceId: string
  signature: string
  keyword: string
  page: number
  pageSize: number
  sort: MemoryLeakIssueSort
  order: MemoryLeakOrder
  interval: MemoryLeakInterval
  trendMetric: MemoryLeakTrendMetric
}
