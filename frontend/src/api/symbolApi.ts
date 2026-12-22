import type {
  JvmSymbolicationProgress,
  NativeBatchResult,
  NativeExpected,
  NativeSymbolicationProgress,
  SymbolFileMetadata,
  SymbolFilePage,
  SymbolVersionPage,
  SymbolVersionProgress,
  SymbolVersionSummary,
} from '../types/symbol'
import { ApiError, pathSegment, requestJson } from './http'

/** 判断值是否为非负安全整数。 */
function isNonNegativeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}

/** 校验 JVM 版本进度结构。 */
function validJvmProgress(value: unknown): value is JvmSymbolicationProgress {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false
  const record = value as Record<string, unknown>
  return ['queued', 'running', 'waiting_mapping', 'retry_wait', 'idle'].includes(String(record.state))
    && isNonNegativeInt(record.succeededCount)
    && isNonNegativeInt(record.failedCount)
}

/** 校验 Native 版本进度结构，禁止把发布次数解释为事件数。 */
function validNativeProgress(value: unknown): value is NativeSymbolicationProgress {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false
  const record = value as Record<string, unknown>
  return record.crashKind === 'native'
    && ['queued', 'running', 'waiting_symbols', 'retry_wait', 'idle'].includes(String(record.state))
    && isNonNegativeInt(record.publishedCount)
    && isNonNegativeInt(record.failedUnitCount)
}

/** 校验按版本统一返回的 JVM + Native 双进度响应。 */
function validVersionProgress(value: unknown): value is SymbolVersionProgress {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false
  const record = value as Record<string, unknown>
  return typeof record.appVersion === 'string'
    && record.appVersion.length > 0
    && validJvmProgress(record.jvm)
    && validNativeProgress(record.native)
}

/** 校验单条版本覆盖汇总结构。 */
function validVersionSummary(value: unknown): value is SymbolVersionSummary {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false
  const record = value as Record<string, unknown>
  return typeof record.appVersion === 'string'
    && typeof record.hasDefaultMapping === 'boolean'
    && isNonNegativeInt(record.buildMappingCount)
    && isNonNegativeInt(record.mappingCount)
    && isNonNegativeInt(record.nativeSoCount)
    && Array.isArray(record.nativeAbis)
    && record.nativeAbis.every(item => typeof item === 'string')
    && typeof record.latestUpdatedAt === 'string'
}

/** 校验版本聚合分页响应结构。 */
function validVersionPage(value: unknown): value is SymbolVersionPage {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false
  const record = value as Record<string, unknown>
  return typeof record.appId === 'string'
    && Array.isArray(record.items)
    && record.items.every(validVersionSummary)
    && isNonNegativeInt(record.legacyUnversionedCount)
    && (record.nextCursor === null || typeof record.nextCursor === 'string')
}

/** 符号表网页管理 API。 */
export const symbolApi = {
  /** 查询当前应用按版本聚合的符号表总览分页。 */
  async listVersions(
    appId: string,
    options: { appVersion?: string; type?: string; abi?: string; cursor?: string; limit?: number } = {},
    signal?: AbortSignal,
  ): Promise<SymbolVersionPage> {
    const params = new URLSearchParams()
    for (const key of ['appVersion', 'type', 'abi', 'cursor'] as const) {
      if (options[key]) params.set(key, options[key])
    }
    if (options.limit) params.set('limit', String(options.limit))
    const suffix = params.toString() ? `?${params.toString()}` : ''
    const result = await requestJson<unknown>(`/api/v1/apps/${pathSegment(appId)}/symbol-versions${suffix}`, { signal })
    if (!validVersionPage(result)) {
      throw new ApiError({ status: 502, code: 'PROTOCOL_INVALID', message: '符号版本列表响应格式不受支持。' })
    }
    return result
  },

  /** 按应用版本一次查询 JVM 与 Native 后台符号化进展，不扫描遥测。 */
  async versionProgress(appId: string, appVersion: string, signal?: AbortSignal): Promise<SymbolVersionProgress> {
    const params = new URLSearchParams({ appVersion })
    const result = await requestJson<unknown>(
      `/api/v1/apps/${pathSegment(appId)}/symbol-versions/progress?${params.toString()}`,
      { signal },
    )
    if (!validVersionProgress(result)) {
      throw new ApiError({ status: 502, code: 'PROTOCOL_INVALID', message: '符号进度响应格式不受支持。' })
    }
    return result
  },

  /** 删除时锁定用户确认的 revision。 */
  remove(appId: string, symbolId: string, expectedRevision: number, signal?: AbortSignal) {
    return requestJson<void>(
      `/api/v1/apps/${pathSegment(appId)}/symbols/${pathSegment(symbolId)}?expectedRevision=${expectedRevision}`,
      { method: 'DELETE', signal },
    )
  },

  /** 查询当前应用的符号文件明细分页，支持单版本及旧无版本筛选。 */
  list(
    appId: string,
    options: {
      type?: string
      appVersion?: string
      mappingScope?: string
      buildId?: string
      abi?: string
      elfBuildId?: string
      unversioned?: boolean
      cursor?: string
      limit?: number
    } = {},
    signal?: AbortSignal,
  ) {
    const params = new URLSearchParams()
    for (const key of ['type', 'appVersion', 'mappingScope', 'abi', 'elfBuildId'] as const) {
      if (options[key]) params.set(key, options[key])
    }
    if (options.buildId) params.set('buildId', options.buildId)
    if (options.unversioned) params.set('unversioned', 'true')
    if (options.cursor) params.set('cursor', options.cursor)
    if (options.limit) params.set('limit', String(options.limit))
    const suffix = params.toString() ? `?${params.toString()}` : ''
    return requestJson<SymbolFilePage>(`/api/v1/apps/${pathSegment(appId)}/symbols${suffix}`, { signal })
  },

  /** 首次上传单份 mapping。 */
  upload(appId: string, appVersion: string, buildId: string | null, file: File, signal?: AbortSignal) {
    const form = new FormData()
    form.append('appVersion', appVersion)
    if (buildId?.trim()) form.append('buildId', buildId)
    form.append('file', file)
    return requestJson<SymbolFileMetadata>(`/api/v1/apps/${pathSegment(appId)}/symbols`, {
      method: 'POST',
      body: form,
      signal,
    })
  },

  /** SO 批次只携带版本和模块目标，确认必须覆盖全部候选。 */
  uploadNative(
    appId: string,
    appVersion: string,
    file: File,
    target: { abi?: string; elfBuildId?: string },
    expectedEntries?: NativeExpected[],
    signal?: AbortSignal,
  ) {
    const form = new FormData()
    form.append('appVersion', appVersion)
    form.append('file', file)
    if (target.abi && target.elfBuildId) {
      form.append('targetAbi', target.abi)
      form.append('targetElfBuildId', target.elfBuildId)
    }
    if (expectedEntries) form.append('expectedEntries', JSON.stringify(expectedEntries))
    return requestJson<NativeBatchResult>(`/api/v1/apps/${pathSegment(appId)}/symbols/native-batches`, {
      method: 'POST',
      body: form,
      signal,
    })
  },

  /** 管理员确认替换当前 mapping。 */
  replace(appId: string, symbolId: string, expectedRevision: number, file: File, signal?: AbortSignal) {
    const form = new FormData()
    form.append('expectedRevision', String(expectedRevision))
    form.append('file', file)
    return requestJson<SymbolFileMetadata>(
      `/api/v1/apps/${pathSegment(appId)}/symbols/${pathSegment(symbolId)}`,
      { method: 'PUT', body: form, signal },
    )
  },
}
