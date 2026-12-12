/** Crash 模块远程配置（不包含 sampleRate）。 */
export interface CrashRemoteConfig {
  enabled: boolean
  nativeEnabled: boolean
  uploadIntervalMillis: number
  batchSize: number
}

/** ANR 模块远程配置。 */
export interface AnrRemoteConfig {
  enabled: boolean
  uploadEnabled: boolean
  sampleRate: number
  uploadIntervalMillis: number
}

/** Jank 卡顿模块远程配置。 */
export interface JankRemoteConfig {
  enabled: boolean
  sampleRate: number
  foregroundOnly: boolean
  enableSyncSampling: boolean
  enableAsyncSampling: boolean
  minSampleIntervalMillis: number
  asyncSampleIntervalMillis: number
  enableJniHook: boolean
  enableObjectAllocation: boolean
  enableWakeup: boolean
  enableRusage: boolean
  enableStackCaptureStats: boolean
  uploadIntervalMillis: number
}

/** FPS 模块远程配置。 */
export interface FpsRemoteConfig {
  enabled: boolean
  sampleRate: number
  snapshotIntervalMillis: number
  uploadIntervalMillis: number
  batchSize: number
}

/** 内存运行峰值模块远程配置。 */
export interface MemoryRemoteConfig {
  enabled: boolean
  sampleRate: number
  foregroundSamplingIntervalMillis: number
  backgroundSamplingIntervalMillis: number
  uploadIntervalMillis: number
  batchSize: number
}

/** 内存泄漏（KOOM）模块远程配置。 */
export interface MemoryLeakRemoteConfig {
  enabled: boolean
  sampleRate: number
  enableHprofDumpAnalysis: boolean
  /** 不设置时跟随客户端本地配置。 */
  heapThreshold?: number | null
  /** 不设置时跟随客户端本地配置。 */
  threadThreshold?: number | null
  fdThreshold: number
  maxOverThresholdCount: number
  analysisMaxTimesPerVersion: number
  analysisPeriodPerVersionMillis: number
  loopIntervalMillis: number
}

/** 六个客户端模块的完整远程配置载荷。 */
export interface SdkRemoteConfigPayload {
  crash: CrashRemoteConfig
  anr: AnrRemoteConfig
  jank: JankRemoteConfig
  fps: FpsRemoteConfig
  memory: MemoryRemoteConfig
  memoryLeak: MemoryLeakRemoteConfig
}

/** 控制台查询或更新 SDK 配置的响应结构。 */
export interface AppSdkConfigView {
  appId: string
  version: number
  customized: boolean
  config: SdkRemoteConfigPayload
  updatedBy: string | null
  updatedAt: string | null
  canEdit: boolean
}

/** SDK 配置模块键名。 */
export type SdkConfigSectionKey = keyof SdkRemoteConfigPayload
