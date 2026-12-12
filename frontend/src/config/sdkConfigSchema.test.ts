import { describe, expect, it } from 'vitest'
import {
  createDefaultSdkConfig,
  createTestSdkConfig,
  SDK_CONFIG_SECTIONS,
  validateSdkConfig,
} from './sdkConfigSchema'

describe('sdkConfigSchema', () => {
  it('defines all 6 sections and 42 fields with help metadata and no crash sampleRate', () => {
    expect(SDK_CONFIG_SECTIONS).toHaveLength(6)
    const allFields = SDK_CONFIG_SECTIONS.flatMap((section) => section.fields)
    expect(allFields).toHaveLength(42)
    expect(allFields.some((item) => item.path === 'crash.sampleRate')).toBe(false)
    expect(allFields.some((item) => item.path === 'memoryLeak.vssSizeThreshold')).toBe(false)
    for (const field of allFields) {
      expect(field.description.trim().length).toBeGreaterThan(0)
      expect(field.recommendedRange.trim().length).toBeGreaterThan(0)
      expect(field.allowedRangeText.trim().length).toBeGreaterThan(0)
    }
  })

  it('validates default config without errors', () => {
    const defaults = createDefaultSdkConfig()
    expect(validateSdkConfig(defaults)).toEqual({})
  })

  it('generates the 42 approved test parameters and passes existing validation', () => {
    /** 待校验的完整测试预设。 */
    const config = createTestSdkConfig()
    expect(config).toEqual({
      crash: {
        enabled: true,
        nativeEnabled: true,
        uploadIntervalMillis: 3_000,
        batchSize: 20,
      },
      anr: {
        enabled: true,
        uploadEnabled: true,
        sampleRate: 1,
        uploadIntervalMillis: 3_000,
      },
      jank: {
        enabled: true,
        sampleRate: 1,
        foregroundOnly: true,
        enableSyncSampling: true,
        enableAsyncSampling: true,
        minSampleIntervalMillis: 5,
        asyncSampleIntervalMillis: 10,
        enableJniHook: false,
        enableObjectAllocation: false,
        enableWakeup: false,
        enableRusage: false,
        enableStackCaptureStats: false,
        uploadIntervalMillis: 3_000,
      },
      fps: {
        enabled: true,
        sampleRate: 1,
        snapshotIntervalMillis: 1_000,
        uploadIntervalMillis: 3_000,
        batchSize: 20,
      },
      memory: {
        enabled: true,
        sampleRate: 1,
        foregroundSamplingIntervalMillis: 1_000,
        backgroundSamplingIntervalMillis: 5_000,
        uploadIntervalMillis: 3_000,
        batchSize: 20,
      },
      memoryLeak: {
        enabled: true,
        sampleRate: 1,
        enableHprofDumpAnalysis: true,
        heapThreshold: 0.75,
        threadThreshold: 40,
        fdThreshold: 150,
        maxOverThresholdCount: 1,
        analysisMaxTimesPerVersion: 3,
        analysisPeriodPerVersionMillis: 3_600_000,
        loopIntervalMillis: 1_000,
      },
    })
    expect(Object.values(config).flatMap((section) => Object.keys(section))).toHaveLength(42)
    expect(validateSdkConfig(config)).toEqual({})
  })

  it('creates fresh test drafts without changing the default config', () => {
    /** 模拟填入预设后用户修改当前草稿。 */
    const draft = createTestSdkConfig()
    draft.crash.uploadIntervalMillis = 9_000
    expect(createTestSdkConfig().crash.uploadIntervalMillis).toBe(3_000)
    expect(createDefaultSdkConfig().crash.uploadIntervalMillis).toBe(30_000)
  })

  it('preserves the original APM defaults for KOOM', () => {
    /** 前端默认视图与服务端及 Android SDK 对齐。 */
    const leak = createDefaultSdkConfig().memoryLeak
    expect(leak.heapThreshold).toBe(0.9)
    expect(leak.threadThreshold).toBe(50)
    expect(leak.fdThreshold).toBe(300)
    expect(leak.maxOverThresholdCount).toBe(1)
    expect(leak.analysisMaxTimesPerVersion).toBe(3)
    expect(leak.analysisPeriodPerVersionMillis).toBe(1296000000)
    expect(leak.loopIntervalMillis).toBe(5000)
    expect(leak.enableHprofDumpAnalysis).toBe(true)
  })

  it('detects out-of-range fields and jank async interval relation violation', () => {
    const config = createDefaultSdkConfig()
    config.crash.batchSize = 99
    config.anr.sampleRate = 1.2
    config.memoryLeak.heapThreshold = 0.4
    config.jank.enableAsyncSampling = true
    config.jank.minSampleIntervalMillis = 100
    config.jank.asyncSampleIntervalMillis = 50

    const errors = validateSdkConfig(config)
    expect(errors['crash.batchSize']).toBeDefined()
    expect(errors['anr.sampleRate']).toBeDefined()
    expect(errors['memoryLeak.heapThreshold']).toBeDefined()
    expect(errors['jank.asyncSampleIntervalMillis']).toContain('最小采样间隔')
  })

  /** 表单接受 KOOM 毫秒参数的上界，并阻止超出引擎实际支持范围的值。 */
  it('validates the KOOM analysis period at the exact Int boundary', () => {
    /** 与服务端和 Android 使用相同默认值的表单数据。 */
    const config = createDefaultSdkConfig()
    config.memoryLeak.analysisPeriodPerVersionMillis = 2147483647
    expect(validateSdkConfig(config)).toEqual({})
    config.memoryLeak.analysisPeriodPerVersionMillis += 1
    expect(validateSdkConfig(config)['memoryLeak.analysisPeriodPerVersionMillis']).toContain('2147483647')
  })
})
