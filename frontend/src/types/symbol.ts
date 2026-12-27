/** 符号表上传来源：网页用户或构建插件自动上传。 */
export type SymbolUploadSource = 'WEB' | 'BUILD_PLUGIN'

/** 单份符号表元数据。 */
export interface SymbolFileMetadata {
  /** 符号登记身份。 */
  symbolId: string
  /** 所属应用标识。 */
  appId: string
  /** 文件类型及不可变登记版本。 */
  type: 'MAPPING' | 'NATIVE_SO'
  /** 登记所属应用版本；旧无版本记录为空。 */
  appVersion: string | null
  /** mapping 适用范围；旧记录和 SO 为空。 */
  mappingScope: 'default' | 'build' | null
  /** 构建专用 mapping 的构建标识。 */
  buildId: string | null
  /** SO 的实际 ELF 架构，mapping 不适用。 */
  abi: string | null
  /** SO 的完整小写十六进制 ELF Build ID，mapping 不适用。 */
  elfBuildId: string | null
  /** SO 是否包含已定义函数符号。 */
  hasFunctionSymbols: boolean | null
  /** SO 是否包含调试信息。 */
  hasDebugInfo: boolean | null
  /** SO 是否包含行号调试信息。 */
  hasDebugLine: boolean | null
  /** 文件修订号。 */
  revision: number
  /** 上传时的原始文件名。 */
  originalFilename: string
  /** 文件字节数。 */
  sizeBytes: number
  /** 小写 SHA-256 摘要。 */
  sha256: string
  /** 最近上传者标识；构建自动上传时为空。 */
  uploadedBy: string | null
  /** 上传来源：WEB 或 BUILD_PLUGIN。 */
  uploadSource?: SymbolUploadSource
  /** 首次上传时间。 */
  uploadedAt: string
  /** 最近更新时间。 */
  updatedAt: string
}

/** 符号表文件游标分页响应。 */
export interface SymbolFilePage {
  /** 所属应用标识。 */
  appId: string
  /** 当前页符号文件列表。 */
  items: SymbolFileMetadata[]
  /** 下一页游标。 */
  nextCursor: string | null
}

/** 单个应用版本的符号表覆盖汇总。 */
export interface SymbolVersionSummary {
  /** 应用版本原值。 */
  appVersion: string
  /** 是否存在版本默认 mapping。 */
  hasDefaultMapping: boolean
  /** 构建专用 mapping 数量。 */
  buildMappingCount: number
  /** 活动 mapping 总数。 */
  mappingCount: number
  /** 活动 SO 文件数量。 */
  nativeSoCount: number
  /** 已覆盖的去重 ABI 列表。 */
  nativeAbis: string[]
  /** 该版本最近更新时间。 */
  latestUpdatedAt: string
}

/** 符号表按版本聚合的游标分页响应。 */
export interface SymbolVersionPage {
  /** 所属应用标识。 */
  appId: string
  /** 当前页版本汇总列表。 */
  items: SymbolVersionSummary[]
  /** 当前应用缺失版本号的旧 mapping 数量。 */
  legacyUnversionedCount: number
  /** 下一页游标。 */
  nextCursor: string | null
}

/** 同版本 JVM 本轮后台还原进度；idle 不证明全部历史事件已成功。 */
export interface JvmSymbolicationProgress {
  /** 任务状态。 */
  state: 'queued' | 'running' | 'waiting_mapping' | 'retry_wait' | 'idle'
  /** 本轮首次成功确认的事件数。 */
  succeededCount: number
  /** 本轮失败尝试次数。 */
  failedCount: number
  /** 更新时间。 */
  updatedAt: string | null
  /** 安全错误分类。 */
  errorCategory: string | null
}

/** 同版本 Native 本轮后台还原进度。 */
export interface NativeSymbolicationProgress {
  /** 固定为 native。 */
  crashKind: 'native'
  /** Native 工作状态。 */
  state: 'queued' | 'running' | 'waiting_symbols' | 'retry_wait' | 'idle'
  /** 本轮已确认状态更新次数，不是完成事件数。 */
  publishedCount: number
  /** 本轮已确认的新增失败单元次数。 */
  failedUnitCount: number
  /** 更新时间。 */
  updatedAt: string | null
  /** 安全错误分类。 */
  errorCategory: string | null
}

/** 按应用版本统一返回的 JVM 与 Native 后台还原进度。 */
export interface SymbolVersionProgress {
  /** 应用版本原值。 */
  appVersion: string
  /** JVM 后台进展。 */
  jvm: JvmSymbolicationProgress
  /** Native 后台进展。 */
  native: NativeSymbolicationProgress
}

/** SO 批次冲突包含所有候选，新建项 current 为空。 */
export interface NativeSnapshot {
  /** 模块 CPU 架构。 */
  abi: string
  /** 完整 ELF Build ID。 */
  elfBuildId: string
  /** 本次传入文件的 SHA-256。 */
  incomingSha256: string
  /** 服务端当前活动元数据，新建时为空。 */
  current: SymbolFileMetadata | null
}

/** 用户确认全批的每个身份，缺失记录也必须明确确认。 */
export interface NativeExpected {
  /** 模块 CPU 架构。 */
  abi: string
  /** 完整 ELF Build ID。 */
  elfBuildId: string
  /** 预期当前 symbolId，预期不存在时为 null。 */
  symbolId: string | null
  /** 预期当前修订号，预期不存在时为 null。 */
  revision: number | null
}

/** 服务端 SO 批次原子提交结果。 */
export interface NativeBatchResult {
  /** 本批生效的元数据列表。 */
  items: SymbolFileMetadata[]
  /** 新建文件数。 */
  createdCount: number
  /** 替换文件数。 */
  replacedCount: number
  /** 相同内容幂等数。 */
  unchangedCount: number
}
