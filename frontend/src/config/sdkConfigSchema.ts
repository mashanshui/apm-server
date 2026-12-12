import type { SdkConfigSectionKey, SdkRemoteConfigPayload } from '../types/sdkConfig'

/** 单个 SDK 配置项的元数据，同时驱动表单渲染、前端校验与问号悬浮框说明。 */
export interface SdkConfigFieldMeta {
  /** 所属模块键。 */
  section: SdkConfigSectionKey
  /** 模块内字段名。 */
  field: string
  /** 唯一全路径键（例如 jank.asyncSampleIntervalMillis）。 */
  path: string
  /** 中文标签。 */
  label: string
  /** 控件类型。 */
  type: 'boolean' | 'number'
  /** 数值单位说明（如 ms、KB、次）。 */
  unit?: string
  /** 默认值。 */
  defaultValue: boolean | number
  /** 是否允许留空以跟随客户端本地配置。 */
  autoDefault?: boolean
  /** 允许最小值（仅数值型）。 */
  min?: number
  /** 允许最大值（仅数值型）。 */
  max?: number
  /** 步长（仅数值型）。 */
  step?: number
  /** 是否要求整数（仅数值型）。 */
  integer?: boolean
  /** 参数作用说明。 */
  description: string
  /** 建议取值范围与调优提示。 */
  recommendedRange: string
  /** 允许范围展示文本。 */
  allowedRangeText: string
  /** 默认值展示文本。 */
  defaultValueText: string
}

/** 单个配置模块分组定义。 */
export interface SdkConfigSectionMeta {
  /** 模块键。 */
  key: SdkConfigSectionKey
  /** 分组中文标题。 */
  title: string
  /** 分组简短说明。 */
  subtitle: string
  /** 该模块下的全部配置项。 */
  fields: SdkConfigFieldMeta[]
}

/** 构造布尔类型配置项元数据。 */
function boolField(
  section: SdkConfigSectionKey,
  field: string,
  label: string,
  defaultValue: boolean,
  description: string,
  recommendedRange: string,
): SdkConfigFieldMeta {
  return {
    section,
    field,
    path: `${section}.${field}`,
    label,
    type: 'boolean',
    defaultValue,
    description,
    recommendedRange,
    allowedRangeText: '开启 / 关闭',
    defaultValueText: defaultValue ? '开启' : '关闭',
  }
}

/** 构造数值类型配置项元数据。 */
function numberField(
  section: SdkConfigSectionKey,
  field: string,
  label: string,
  defaultValue: number,
  min: number,
  max: number,
  step: number,
  integer: boolean,
  unit: string | undefined,
  description: string,
  recommendedRange: string,
  autoDefault = false,
): SdkConfigFieldMeta {
  /** 带空格的展示单位后缀。 */
  const unitSuffix = unit ? ` ${unit}` : ''
  return {
    section,
    field,
    path: `${section}.${field}`,
    label,
    type: 'number',
    unit,
    defaultValue,
    autoDefault,
    min,
    max,
    step,
    integer,
    description,
    recommendedRange,
    allowedRangeText: `${autoDefault ? '留空或 ' : ''}${min} ~ ${max}${unitSuffix}`,
    defaultValueText: `${defaultValue}${unitSuffix}`,
  }
}

/** 全部 6 个模块共 42 个 SDK 远程配置项的集中式元数据定义。 */
export const SDK_CONFIG_SECTIONS: SdkConfigSectionMeta[] = [
  {
    key: 'crash',
    title: 'Crash 崩溃采集',
    subtitle: '控制 JVM / Native 致命崩溃捕获与上报节奏（Crash 不做采样过滤）',
    fields: [
      boolField('crash', 'enabled', '启用 Crash 捕获', true, '控制是否注册客户端 Crash 捕获器并收集未捕获异常。', '线上建议始终开启，仅排查严重兼容故障时临时关闭'),
      boolField('crash', 'nativeEnabled', '启用 Native 信号捕获', true, '控制是否安装 Native 致命信号处理器；关闭后仍可补传此前已落盘的 Native 崩溃事件。', '默认开启，特定机型/ROM 出现信号兼容问题时可单独熔断'),
      numberField('crash', 'uploadIntervalMillis', '上报检查间隔', 30000, 1000, 3600000, 1000, true, 'ms', '后台队列轮询检查并批量上传崩溃事件的时间间隔。', '建议 15000 ~ 60000 ms，服务端写入洪峰时可适当拉长'),
      numberField('crash', 'batchSize', '单批事件上限', 20, 1, 50, 1, true, '条', '单次 HTTP 批次上传最多打包的崩溃事件条数。', '建议 10 ~ 30 条'),
    ],
  },
  {
    key: 'anr',
    title: 'ANR 监控',
    subtitle: '控制 Signal ANR 采集、上传独立开关与设备灰度采样率',
    fields: [
      boolField('anr', 'enabled', '启用 ANR 采集', false, '控制是否在受支持的主进程开启 Signal ANR 监听与诊断冻结。', '建议先配合低采样率灰度验证后再全量开启'),
      boolField('anr', 'uploadEnabled', '启用 ANR 上传', false, '独立控制是否将本地已采集的 ANR 报告上传至服务端，便于洪峰时单独停传止血。', '采集验证稳定后开启；服务端抗压时可单独关闭'),
      numberField('anr', 'sampleRate', '设备采样率', 1.0, 0.0, 1.0, 0.05, false, undefined, '按持久化设备标识进行确定性采样，决定命中开启本次 ANR 采集的设备比例。', '灰度期建议 0.05 ~ 0.20，稳定后可提升至 1.0'),
      numberField('anr', 'uploadIntervalMillis', '上报检查间隔', 30000, 1000, 3600000, 1000, true, 'ms', '后台上传检查本地已完成 ANR 报告的周期。', '建议 30000 ~ 120000 ms'),
    ],
  },
  {
    key: 'jank',
    title: 'Jank 卡顿堆栈采集',
    subtitle: '控制 Rhea 线上卡顿抓取、异步主线程采样及高级诊断钩子',
    fields: [
      boolField('jank', 'enabled', '启用卡顿采集', true, '控制是否启动 Rhea 线上卡顿堆栈采集与产物导出。', '常规建议开启并配合采样率控量'),
      numberField('jank', 'sampleRate', '设备采样率', 1.0, 0.0, 1.0, 0.05, false, undefined, '按持久化设备标识决定启用卡顿采集的设备比例。', '生产环境建议 0.10 ~ 0.50，大流量应用可降至 0.05'),
      boolField('jank', 'foregroundOnly', '仅前台采集', true, '开启后仅在应用处于前台时采集卡顿堆栈，降低后台耗电与无效数据。', '建议保持开启'),
      boolField('jank', 'enableSyncSampling', '启用同步抓栈', true, '控制是否启用同步 Hook 与主线程卡顿触发抓栈。', '常规建议开启'),
      boolField('jank', 'enableAsyncSampling', '启用异步主线程采样', false, '开启后台定时对主线程执行异步堆栈采样，可补齐无同步钩子覆盖的卡顿细节，但开销较高。', '平时建议关闭，排查疑难卡顿时配合低采样率按需开启'),
      numberField('jank', 'minSampleIntervalMillis', '最小采样间隔', 10, 5, 60000, 5, true, 'ms', '两次堆栈采样的最小允许时间间隔，过小会显著增加 CPU 开销。', '建议 10 ~ 50 ms'),
      numberField('jank', 'asyncSampleIntervalMillis', '异步采样间隔', 50, 10, 60000, 5, true, 'ms', '后台异步主线程采样的轮询周期；启用异步采样时必须大于等于最小采样间隔。', '建议 30 ~ 100 ms'),
      boolField('jank', 'enableJniHook', '启用 JNI Hook', false, '采集 JNI 调用耗时细节，用于定位原生调用导致的卡顿，会增加一定运行开销。', '平时关闭，仅专项排查 JNI 耗时时开启'),
      boolField('jank', 'enableObjectAllocation', '启用对象分配采集', false, '追踪高频对象分配堆栈，用于排查 GC 与内存抖动引发的卡顿。', '平时关闭，仅专项排查高频分配时开启'),
      boolField('jank', 'enableWakeup', '启用线程唤醒采集', false, '记录线程唤醒链路信息，辅助分析跨线程阻塞原因。', '平时关闭，仅排查线程等待/唤醒问题时开启'),
      boolField('jank', 'enableRusage', '启用 rusage 统计', false, '采集线程 CPU 时间与系统资源使用统计。', '平时关闭，仅需要详细线程 CPU/IO 统计时开启'),
      boolField('jank', 'enableStackCaptureStats', '启用抓栈统计', false, '输出堆栈采集本身的耗时与统计信息，用于评估采样开销。', '平时关闭，仅诊断抓栈性能开销时开启'),
      numberField('jank', 'uploadIntervalMillis', 'ZIP 上报间隔', 30000, 1000, 3600000, 1000, true, 'ms', '后台扫描并上传 `.rheajank.zip` 卡顿产物的时间间隔。', '建议 30000 ~ 120000 ms'),
    ],
  },
  {
    key: 'fps',
    title: 'FPS 帧率与挂起统计',
    subtitle: '控制场景帧率汇总采样粒度与批量上报节奏',
    fields: [
      boolField('fps', 'enabled', '启用 FPS 监控', true, '控制是否采集页面场景帧率与前台挂起汇总指标。', '常规建议开启'),
      numberField('fps', 'sampleRate', '设备采样率', 1.0, 0.0, 1.0, 0.05, false, undefined, '按持久化设备标识决定启用 FPS 统计的设备比例。', '生产环境建议 0.20 ~ 1.0'),
      numberField('fps', 'snapshotIntervalMillis', '快照汇总间隔', 5000, 1000, 300000, 1000, true, 'ms', '每隔多长时间聚合生成一次帧率快照。', '建议 5000 ~ 15000 ms'),
      numberField('fps', 'uploadIntervalMillis', '上报检查间隔', 30000, 1000, 3600000, 1000, true, 'ms', '后台批量上传 FPS 汇总事件的时间间隔。', '建议 30000 ~ 120000 ms'),
      numberField('fps', 'batchSize', '单批事件上限', 20, 1, 50, 1, true, '条', '单次 HTTP 批次上传最多打包的 FPS 事件条数。', '建议 10 ~ 30 条'),
    ],
  },
  {
    key: 'memory',
    title: '内存运行峰值采集',
    subtitle: '控制 PSS / VSS / Java 堆运行期观测峰值的采样频率与上报节奏',
    fields: [
      boolField('memory', 'enabled', '启用内存峰值采集', true, '控制是否周期观测并记录进程 PSS、VSS 与 Java 堆运行峰值。', '常规建议开启'),
      numberField('memory', 'sampleRate', '设备采样率', 1.0, 0.0, 1.0, 0.05, false, undefined, '按持久化设备标识决定启用内存峰值观测的设备比例。', '生产环境建议 0.20 ~ 1.0'),
      numberField('memory', 'foregroundSamplingIntervalMillis', '前台采样间隔', 10000, 1000, 300000, 1000, true, 'ms', '应用位于前台时采样内存指标的时间间隔。', '建议 10000 ~ 30000 ms'),
      numberField('memory', 'backgroundSamplingIntervalMillis', '后台采样间隔', 30000, 5000, 600000, 5000, true, 'ms', '应用切到后台后降低频率采样内存指标的时间间隔。', '建议 30000 ~ 120000 ms'),
      numberField('memory', 'uploadIntervalMillis', '上报与检查点间隔', 30000, 1000, 3600000, 1000, true, 'ms', '历史内存峰值上报检查以及当前轮脏快照落盘周期。', '建议 30000 ~ 120000 ms'),
      numberField('memory', 'batchSize', '单批事件上限', 20, 1, 50, 1, true, '条', '单次 HTTP 批次上传最多打包的内存峰值事件条数。', '建议 10 ~ 30 条'),
    ],
  },
  {
    key: 'memoryLeak',
    title: '内存泄漏检测（KOOM）',
    subtitle: '控制 KOOM Activity 泄漏检测、设备采样及各项 OOM 触发阈值',
    fields: [
      boolField('memoryLeak', 'enabled', '启用泄漏检测', true, '控制是否启动 KOOM 内存泄漏监控循环；线上出现性能投诉时可一键远程熔断。', '建议配合低采样率开启，异常时立即关闭'),
      numberField('memoryLeak', 'sampleRate', '设备采样率', 1.0, 0.0, 1.0, 0.05, false, undefined, '按持久化设备标识决定启用 KOOM 泄漏监控的设备比例。', '生产环境强烈建议 0.05 ~ 0.20，避免全量触发堆分析'),
      boolField('memoryLeak', 'enableHprofDumpAnalysis', '启用 HPROF 堆分析', true, '超过内存阈值时是否执行子进程 HPROF 裁剪分析并生成引用链报告。', '常规开启；仅想保留监测不下发堆分析时可关闭'),
      numberField('memoryLeak', 'heapThreshold', 'Java 堆占比阈值', 0.9, 0.5, 0.98, 0.01, false, undefined, '进程堆内存占比超过此阈值时计入堆异常；留空时沿用客户端本地配置。', '建议 0.80 ~ 0.90，过低易频繁触发 dump', true),
      numberField('memoryLeak', 'threadThreshold', '线程数阈值', 50, 10, 2000, 1, true, '个', '进程线程数超过此阈值时计入线程异常；留空时沿用客户端本地配置。', '建议按应用线程基线调整', true),
      numberField('memoryLeak', 'fdThreshold', 'FD 文件句柄阈值', 300, 50, 4096, 10, true, '个', '进程打开文件描述符数量达到该阈值时触发 FD 泄漏检查。', '建议 300 ~ 800，按应用句柄基线调整'),
      numberField('memoryLeak', 'maxOverThresholdCount', '连续超阈触发次数', 1, 1, 20, 1, true, '次', '连续多少次轮询均超过阈值后才真正触发 HPROF 分析，用于过滤瞬时尖峰。', '建议 1 ~ 3 次'),
      numberField('memoryLeak', 'analysisMaxTimesPerVersion', '单版本最大分析次数', 3, 1, 100, 1, true, '次', '同一应用版本在单个统计周期内最多允许执行堆分析的次数上限。', '建议 1 ~ 5 次，避免反复打扰用户'),
      numberField('memoryLeak', 'analysisPeriodPerVersionMillis', '单版本分析周期', 1296000000, 3600000, 2147483647, 1, true, 'ms', '配合单版本最大分析次数使用的时间窗口长度（默认 15 天 = 1296000000 ms）。', '建议 7 天（604800000 ms）~ 15 天（1296000000 ms）'),
      numberField('memoryLeak', 'loopIntervalMillis', '监控轮询间隔', 5000, 1000, 300000, 1000, true, 'ms', 'KOOM 检查内存、线程和 FD 等指标的周期，过短会增加后台唤醒频率。', '建议 5000 ~ 15000 ms'),
    ],
  },
]

/** 生成与后端和 Android SDK 完全一致的默认配置对象。 */
export function createDefaultSdkConfig(): SdkRemoteConfigPayload {
  return {
    crash: {
      enabled: true,
      nativeEnabled: true,
      uploadIntervalMillis: 30000,
      batchSize: 20,
    },
    anr: {
      enabled: false,
      uploadEnabled: false,
      sampleRate: 1.0,
      uploadIntervalMillis: 30000,
    },
    jank: {
      enabled: true,
      sampleRate: 1.0,
      foregroundOnly: true,
      enableSyncSampling: true,
      enableAsyncSampling: false,
      minSampleIntervalMillis: 10,
      asyncSampleIntervalMillis: 50,
      enableJniHook: false,
      enableObjectAllocation: false,
      enableWakeup: false,
      enableRusage: false,
      enableStackCaptureStats: false,
      uploadIntervalMillis: 30000,
    },
    fps: {
      enabled: true,
      sampleRate: 1.0,
      snapshotIntervalMillis: 5000,
      uploadIntervalMillis: 30000,
      batchSize: 20,
    },
    memory: {
      enabled: true,
      sampleRate: 1.0,
      foregroundSamplingIntervalMillis: 10000,
      backgroundSamplingIntervalMillis: 30000,
      uploadIntervalMillis: 30000,
      batchSize: 20,
    },
    memoryLeak: {
      enabled: true,
      sampleRate: 1.0,
      enableHprofDumpAnalysis: true,
      heapThreshold: 0.9,
      threadThreshold: 50,
      fdThreshold: 300,
      maxOverThresholdCount: 1,
      analysisMaxTimesPerVersion: 3,
      analysisPeriodPerVersionMillis: 1296000000,
      loopIntervalMillis: 5000,
    },
  }
}

/** 从默认配置生成独立的高频测试预设，覆盖六个模块的全部表单字段。 */
export function createTestSdkConfig(): SdkRemoteConfigPayload {
  /** 每次填表使用新的配置对象，避免草稿修改影响下次填入。 */
  const config = createDefaultSdkConfig()

  config.crash.uploadIntervalMillis = 3_000

  config.anr.enabled = true
  config.anr.uploadEnabled = true
  config.anr.uploadIntervalMillis = 3_000

  config.jank.enableAsyncSampling = true
  config.jank.minSampleIntervalMillis = 5
  config.jank.asyncSampleIntervalMillis = 10
  config.jank.uploadIntervalMillis = 3_000

  config.fps.snapshotIntervalMillis = 1_000
  config.fps.uploadIntervalMillis = 3_000

  config.memory.foregroundSamplingIntervalMillis = 1_000
  config.memory.backgroundSamplingIntervalMillis = 5_000
  config.memory.uploadIntervalMillis = 3_000

  config.memoryLeak.heapThreshold = 0.75
  config.memoryLeak.threadThreshold = 40
  config.memoryLeak.fdThreshold = 150
  config.memoryLeak.analysisPeriodPerVersionMillis = 3_600_000
  config.memoryLeak.loopIntervalMillis = 1_000

  return config
}

/**
 * 校验表单配置载荷的范围与跨字段联动约束，返回按字段路径索引的中文错误映射。
 */
export function validateSdkConfig(config: SdkRemoteConfigPayload): Record<string, string> {
  const errors: Record<string, string> = {}

  for (const section of SDK_CONFIG_SECTIONS) {
    const sectionValues = config[section.key] as unknown as Record<string, unknown>
    for (const meta of section.fields) {
      const value = sectionValues[meta.field]
      if (meta.type === 'number') {
        if (meta.autoDefault && value == null) continue
        if (typeof value !== 'number' || Number.isNaN(value) || !Number.isFinite(value)) {
          errors[meta.path] = `${meta.label}必须填写有效数字`
          continue
        }
        if (meta.integer && !Number.isInteger(value)) {
          errors[meta.path] = `${meta.label}必须为整数`
          continue
        }
        if (meta.min !== undefined && value < meta.min) {
          errors[meta.path] = `${meta.label}不能小于 ${meta.min}`
          continue
        }
        if (meta.max !== undefined && value > meta.max) {
          errors[meta.path] = `${meta.label}不能大于 ${meta.max}`
        }
      }
    }
  }

  // 联动约束：启用 Jank 异步采样时，异步采样间隔不得小于最小采样间隔。
  if (
    config.jank.enableAsyncSampling
    && !errors['jank.minSampleIntervalMillis']
    && !errors['jank.asyncSampleIntervalMillis']
    && config.jank.asyncSampleIntervalMillis < config.jank.minSampleIntervalMillis
  ) {
    errors['jank.asyncSampleIntervalMillis'] = '启用异步采样时，异步采样间隔不得小于最小采样间隔'
  }

  return errors
}
