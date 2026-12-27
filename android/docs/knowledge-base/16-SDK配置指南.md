# Performance SDK 配置指南

[返回导航](README.md)

本文介绍拆分后 `performance-sdk` 的统一初始化方式、默认配置和自定义配置。公开配置位于
`com.shanshui.performance` 包中，App Key 始终作为初始化参数传入，不放在
`PerformanceConfig` 内。

项目架构和调用链见[知识库导航](README.md)。本文记录客户端当前配置；
Crash 默认使用服务端要求的 schema v2 和 `packageName` 字段，详见
[服务端协议](09-服务端对接与数据协议.md)；上报 `packageName` 始终来自 Application 安装包名，`CrashConfig.applicationPackage` 仅用于异常堆栈与线程诊断的应用帧识别。

示例应用和独立消费者的构建签名使用本机 `performance.signing.*` 属性或未跟踪的 `.signing/signing.properties`，四个字段及证书保留方式见[本地签名](11-构建测试与本地发布.md#当前工程入口与本地签名)。这些构建参数不属于 SDK 运行配置，不进入 `PerformanceConfig`。

## 快速定位

- [最小初始化](#1-最小初始化) · [示例应用凭据](#11-为示例应用注入-app-key) · [自定义配置](#2-配置结构)
- [服务](#31-serviceconfig) · [Crash](#32-crashconfig) · [Jank](#33-jankconfig) · [FPS](#34-fpsconfig) · [内存峰值](#35-memoryconfig) · [内存泄漏](#36-memoryleakconfig) · [ANR](#37-anrconfig) · [健康观测](#38-健康观测healthenabled)
- [远程覆盖与设备采样](#远程配置与设备采样) · [初始化异常](#5-初始化结果和异常) · [运行时控制](#6-运行时控制) · [Looper](#looper-独立配置)

## 1. 最小初始化

> 统一初始化入口位于 `performance-sdk`，精简接入可直接依赖对应功能模块。

在应用的 `Application.onCreate()` 中传入当前 `Application` 和 App Key：

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()

        PerformanceSdk.initialize(
            application = this,
            appKey = BuildConfig.PERFORMANCE_APP_KEY,
        )
    }
}
```

不传第三个参数且没有有效远程覆盖时，Crash、线上卡顿（Jank）、FPS、主进程内存指标以及 Activity 泄漏检测使用本文的默认值。

### 1.1 为示例应用注入 App Key

示例应用从服务端对应包名的应用设置页获取 App Key，使用 `performance.appKey` 生成
`BuildConfig.PERFORMANCE_APP_KEY`。可在 `android/.performance.local.properties` 中配置：

```properties
performance.appKey=<应用的完整 App Key>
```

该文件不纳入版本控制，应限制本机访问权限；`android/local.properties` 仍只保存 SDK 路径。
命令行、环境变量或 Gradle 用户属性指定的 `performance.appKey` 优先于该文件。未配置时使用公开占位值
`local-demo-app-key`，构建会给出警告，使用它上报会收到 HTTP 401。修改凭据后需要重新构建并覆盖安装 APK。
示例 App 的 Release `buildId` 由符号上传插件自动注入 Manifest 并由 SDK 读取（无需手动传参）；真实凭据值不得写入文档或日志。

不要把真实 App Key 提交到源码、版本控制或文档中。SDK 只在运行期将 App Key 放到
请求认证头中，不会将它写入持久队列，也不会在网络日志中输出明文。

通过 BuildConfig 注入意味着 APK 内会包含上报 Key，它可被逆向取得，不能充当用户密码。日志、URL、事件和持久诊断资料的验收边界见[客户端接入公共规则](../../../docs/client-integration/README.md#应用-key-与隐私)。

## 2. 配置结构

需要覆盖默认值时，使用 `PerformanceSdk.initialize(application, appKey, config)`：

```kotlin
val performance = PerformanceSdk.initialize(
    application = this,
    appKey = BuildConfig.PERFORMANCE_APP_KEY,
    config = PerformanceConfig(
        service = ServiceConfig(
            baseUrl = "https://apm.example.com",
            environment = "release",
            channel = "official",
            connectTimeoutMillis = 3_000L,
            readTimeoutMillis = 3_000L,
            writeTimeoutMillis = 3_000L,
            enableNetworkLogging = false,
        ),
        crash = CrashConfig(
            batchSize = 20,
            maxBatchBytes = 512 * 1024,
            uploadIntervalMillis = 30_000L,
        ),
        jank = JankConfig(
            minSampleIntervalMillis = 10L,
            mappingId = "mapping-release-2026",
        ),
        fps = FpsConfig(
            logLevel = FpsLogLevel.SUMMARY,
        ),
        // 此处演示自定义低频采样，默认周期见下方 MemoryConfig 表。
        memory = MemoryConfig(
            foregroundSamplingIntervalMillis = 60_000L,
            backgroundSamplingIntervalMillis = 5L * 60L * 1_000L,
            uploadIntervalMillis = 30_000L,
        ),
        memoryLeak = MemoryLeakConfig(
            enabled = true,
        ),
    ),
)
```

每个子配置都是可选的；只填写需要调整的字段即可，其余字段仍使用默认值。

## 3. 默认配置

### 3.1 `ServiceConfig`

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `baseUrl` | `http://10.0.2.2:8080` | 服务端根地址，只允许 HTTP/HTTPS，不能带查询参数或片段 |
| `environment` | `debug` | 环境标识，非空且最长 64 个字符 |
| `channel` | `official` | 发布渠道，非空且最长 128 个字符 |
| `schemaVersion` | `2` | Crash 请求协议版本，必须为正数 |
| `connectTimeoutMillis` | `3000` | 连接超时，必须为正数 |
| `readTimeoutMillis` | `3000` | 读取超时，必须为正数 |
| `writeTimeoutMillis` | `3000` | 写入超时，必须为正数 |
| `enableNetworkLogging` | `false` | 是否启用网络日志；启用时 App Key 仍会脱敏 |
| `buildId` | `null`（优先读取 Manifest `com.shanshui.performance.BUILD_ID`，缺失或非法时回退 `versionName-versionCode`） | 所有模块共享的构建标识，显式传入时优先级最高，须非空且最长 256 个字符 |
| `remoteConfigEnabled` | `true` | 聚合入口是否读取远程配置缓存并在启动后拉取 |

### 3.2 `CrashConfig`

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 是否启用 Crash 捕获和上传 |
| `nativeEnabled` | `true` | 是否启用新 Native 信号监听；关闭后仍恢复已提交的 Native 暂存 |
| `appVersion` | 从 Application 版本名解析 | Crash 事件中的版本名，覆盖时须非空且最长 512 个字符 |
| `versionCode` | 从 Application 解析 | 允许覆盖为非负整数 |
| `buildId` | 使用公共派生 `buildId` | 仅覆盖 Crash 自身构建标识，非空且最长 256 个字符 |
| `applicationPackage` | 从 Application 包名解析 | 仅用于判断异常堆栈与线程诊断中的应用帧；不改变上传事件的 `packageName` |
| `batchSize` | `20` | 每批最多事件数，范围 `1..50` |
| `maxBatchBytes` | `512 KiB` | 单批请求大小，范围 `16 KiB..1 MiB` |
| `uploadIntervalMillis` | `30000` | 周期上传间隔，必须为正数 |

`enabled=true` 时同时启用受限 Crash 诊断采集，目前没有单独的线程、logcat 或内存分区开关。单事件在冻结前还受 240 KiB 目标与各分区预算约束，并须装入实际 `maxBatchBytes`；开启成本、失败状态和时间边界见 [Crash 专题](03-Crash采集与上报.md)。

Native 开启时宿主需启用原生库解压，例如 `packaging { jniLibs.useLegacyPackaging = true }`；不满足安装路径或执行条件时 Native 初始化失败，JVM Crash 不受影响。`enabled=false` 关闭整个 Crash 组件；仅关闭 Native 新监听应使用 `CrashConfig(nativeEnabled = false)`。

> `applicationPackage` 仅影响异常堆栈与线程诊断中的 `applicationFrame` 标记，上报给服务端的 `packageName` 始终来自 Application 安装包名（如 debug 构建使用 `applicationIdSuffix` 时，可放心将 `applicationPackage` 设为业务代码主包名，不会触发 `PACKAGE_NAME_MISMATCH`）。

例如关闭 Crash，或为构建系统提供共享 `buildId` 与 Crash 覆盖参数：

```kotlin
val config = PerformanceConfig(
    service = ServiceConfig(
        buildId = "my-product-2026.09.0-900",
    ),
    crash = CrashConfig(
        enabled = false,
        appVersion = "2026.09.0",
        versionCode = 900,
    ),
)
```

`performance-core` 按“**显式 `ServiceConfig.buildId` > Manifest `<meta-data android:name="com.shanshui.performance.BUILD_ID" />` > `versionName-versionCode`**”的优先级解析公共 `buildId`，供 Crash、ANR、Jank、FPS、内存、内存泄漏 report 与健康观测共用（`CrashConfig.buildId` 仅覆盖 Crash 自身，`JankConfig.buildId` 仅覆盖 Jank 自身；Manifest 中的空白、首尾空白、控制字符或超长值会被安全忽略并回退）。
示例应用的 `app` 模块已接入 `com.shanshui.performance.symbol-upload` 插件，在 Release 等启用变体的 `MERGED_MANIFEST` 阶段自动注入格式为 `versionName-versionCode-UTC时间戳-8位随机十六进制` 的独立 `BUILD_ID` 并自动上传符号，`App.onCreate` 不再手工传递 `ServiceConfig.buildId`。APK 打包后可从 `app/build/outputs/build-info/<变体名>/build-info.json` 核对同次构建的 `buildId`，插件配置与归档方式见[符号接入文档](../../../docs/client-integration/symbol-mapping.md#构建期自动上传gradle-插件)与[构建说明](11-构建测试与本地发布.md#打包时导出-buildid)。

### 3.3 `JankConfig`

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 是否启用 Rhea 线上采集 |
| `sampleRate` | `1.0` | 聚合入口设备采样率，范围 `0.0..1.0` |
| `bufferSizeBytes` | `5 MiB` | 采样缓冲区，范围 `1..16 MiB` |
| `minSampleIntervalMillis` | `10` | 最小采样间隔，不能小于 `5 ms` |
| `diskQuotaBytes` | `20 MiB` | 卡顿产物磁盘额度，必须为正数 |
| `artifactTtlMillis` | `3 天` | 卡顿产物保留时间，必须为正数 |
| `maxArtifactBytes` | `10 MiB` | 单个 ZIP 上限，不能超过磁盘额度，最大 `64 MiB` |
| `foregroundOnly` | `true` | 是否只在前台采集 |
| `enableJniHook` | `false` | 是否启用 JNI Hook |
| `enableObjectAllocation` | `false` | 是否启用对象分配采样 |
| `enableWakeup` | `false` | 是否启用唤醒采样 |
| `enableRusage` | `false` | 是否启用资源使用统计 |
| `enableStackCaptureStats` | `false` | 是否启用堆栈采集统计 |
| `enableSyncSampling` | `true` | 同步 Hook 与手工抓栈开关 |
| `enableAsyncSampling` | `false` | 后台异步主线程采样开关 |
| `asyncSampleIntervalMillis` | `50` | 范围 10～60000ms；开启异步时不得小于最小采样间隔 |
| `mappingId` | 空字符串 | 传给 Rhea 的符号映射 ID，最长 128 个字符；当前服务端按 buildId 查找 mapping |
| `buildId` | 使用公共派生 buildId | Jank 单独覆盖的构建标识，最长 256 个字符 |
| `uploadIntervalMillis` | `30000` | ZIP 队列周期上传间隔，必须为正数 |

例如降低采样间隔并打开堆栈采集统计：

```kotlin
val config = PerformanceConfig(
    jank = JankConfig(
        minSampleIntervalMillis = 5L,
        enableStackCaptureStats = true,
        mappingId = "mapping-release-2026",
    ),
)
```

`mappingId` 默认为空，不会自动猜测符号映射。该字段会传给 Rhea，但所核对的 apm-server
使用认证应用和 `buildId` 查找 mapping，客户端也不发送 `X-Mapping-Id`；不能把填写 mappingId
等同于服务端已完成映射选择。当前对接方式见[协议对照](09-服务端对接与数据协议.md)。

异步初始化可能返回 `JankInitStatus.INITIALIZING`，这不是失败。Reporter 可先就绪，来源是否正在采集应查询
`JankDiagnostics.getSyncSamplingStatus()` 和 `getAsyncSamplingStatus()`，分别返回
`DISABLED/INITIALIZING/RUNNING/PAUSED/UNSUPPORTED/FAILED/STOPPED`。
示例固定纯异步参数，SDK 自身默认值不变，操作方式见 [Jank 演示](10-示例应用与调试路径.md#jank-演示)。

### 3.4 `FpsConfig`

FPS 由顶层 `PerformanceConfig.fps.enabled` 独立控制，不依赖 Jank 是否可用，并同时控制 `frame-metrics-v1` 前台渲染挂起汇总（`foreground_suspension_summary`）的采集与上传。SDK 自动监听页面生命周期，在 API 24 及以上的主进程硬件加速 Window 中采集 FrameMetrics。静止期间没有 FrameMetrics 回调，不会生成零帧或低 FPS 记录；同一运行中的相同场景按 `scene + algorithmVersion + refreshRateHz` 合并，服务端接收 `frame_scene_summary` 与 `foreground_suspension_summary` v2。

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 是否启用 FPS 与 `frame-metrics-v1` 前台渲染挂起采集和上传 |
| `sampleRate` | `1.0` | 聚合入口设备采样率，范围 `0.0..1.0` |
| `logLevel` | `OFF` | `OFF`、`SUMMARY` 或 `VERBOSE` |
| `snapshotIntervalMillis` | `5000` | 当前运行快照落盘间隔 |
| `uploadIntervalMillis` | `30000` | 封存 FPS/挂起事件上传间隔 |
| `batchSize` | `20` | 单批最多事件数，范围 `1..50` |
| `maxBatchBytes` | `512 KiB` | 单批 JSON 大小，范围 `16 KiB..1 MiB` |
| `queueDiskQuotaBytes` | `20 MiB` | FPS/挂起封存队列上限，不能小于单批大小 |
| `eventTtlMillis` | `7 天` | FPS/挂起事件保留时间 |

日志等级与页面场景覆盖示例：

```kotlin
val config = PerformanceConfig(
    fps = FpsConfig(logLevel = FpsLogLevel.VERBOSE),
)

// 页面运行期间可覆盖 FPS 场景名；传 null 恢复默认 Activity 完整类名。
PerformanceSdk.current()?.setFpsScene(this, "checkout")
PerformanceSdk.current()?.setFpsScene(this, null)
```

`SUMMARY` 的摘要字段包括场景、刷新率、有效刷新帧数、活跃渲染时长、原始 FPS、归一化
FPS、平均/最大帧耗时和回调丢失计数。回调丢失计数仅用于诊断，不会被当作 UI 掉帧补入
FPS 计算。`VERBOSE` 会打印原始帧耗时、帧预算、有效耗时及首绘/无效数据/迟到回调的
过滤原因；日志不会输出 App Key、匿名设备标识或完整事件正文。

完整的 `fps-v1` 与 `frame-metrics-v1` 公式、静止区间处理、刷新率切桶规则和典型日志见
[FPS 算法说明](17-FPS算法说明.md)。

### 3.5 `MemoryConfig`

内存指标独立于 Crash、Jank 和 FPS 开关，只在主进程运行。初始化时立即采集一次；Activity
进入前台或确认进入后台时也立即采集一次，随后按对应周期执行。采集和磁盘操作在 SDK 后台线程，
不会放到主线程。事件使用服务端 `memory_peak_summary` v2，PSS 使用 `Debug.getPss()`，VSS 读取
`/proc/self/status` 的 `VmSize`，Java 堆使用 `Runtime.totalMemory() - Runtime.freeMemory()`。

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 是否启用主进程内存采集和上传 |
| `sampleRate` | `1.0` | 聚合入口设备采样率，范围 `0.0..1.0` |
| `foregroundSamplingIntervalMillis` | `10000` | 前台周期，必须为正数 |
| `backgroundSamplingIntervalMillis` | `30000` | 后台周期，必须为正数 |
| `uploadIntervalMillis` | `30000` | 历史上传检查及当前轮脏快照检查点周期，必须为正数 |
| `batchSize` | `20` | 单批最多事件数，范围 `1..50` |
| `maxBatchBytes` | `512 KiB` | 单批 JSON 大小，范围 `16 KiB..1 MiB` |
| `queueDiskQuotaBytes` | `20 MiB` | current、封存事件和失败隔离文件共用额度，保护唯一 current |
| `eventTtlMillis` | `90 天` | 历史按原 lastSampledAt 计算，恰好边界过期；活动 current 不因历史 TTL 删除 |
| `maxAttempts` | `10` | 网络或服务端可重试失败的最大次数，范围 `1..100` |

三项分别累计观测最大值，相等保留首次上下文，至少一项有效才保存当前轮；缺失不写零。首个有效快照固定原事件 ID、身份、版本/buildId。本轮只写 current，新进程启动先封存到 events 才补报；同进程 SDK 重建不封存。服务端 accepted/duplicate 确认后才删除历史。网络/408/429/5xx 退避、永久错误与重试上限隔离保持不变。自定义客户端 TTL 不改变服务端独立 90 天接收窗口。可靠存储详见[内存专题](13-内存指标采集与上传.md)，10/30 秒默认来自同设备候选实验，完整路径、功耗及观测边界见[设备实验](20-设备验证与采样实验.md#运行期内存峰值验证)。

### 3.6 `MemoryLeakConfig`

Activity 泄漏与 `MemoryConfig` 的 PSS/VSS/Java heap 指标采集相互独立，不使用指标事件或队列。检测和上传只在 Leak 开启、主进程及 KOOM 支持的 API/版本条件下启动。

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 是否装配 KOOM Activity 检测、压力监控和报告上传 |
| `sampleRate` | `1.0` | 聚合入口设备采样率，范围 `0.0..1.0` |
| `enableHprofDumpAnalysis` | `true` | 是否允许执行 HPROF 转储和分析 |
| `heapThreshold` | `0.9` | 堆占比阈值，范围 `0.5..0.98` |
| `threadThreshold` | `50` | 线程数阈值，范围 `10..2000` |
| `fdThreshold` | `300` | 文件描述符数量阈值，范围 `50..4096` |
| `maxOverThresholdCount` | `1` | 连续超限触发次数，范围 `1..20` |
| `analysisMaxTimesPerVersion` | `3` | 单版本分析次数上限，范围 `1..100` |
| `analysisPeriodPerVersionMillis` | `1296000000`（15 天） | 分析周期，范围 `3600000..2147483647` 毫秒 |
| `loopIntervalMillis` | `5000` | 压力监测轮询周期，范围 `1000..300000` 毫秒 |

宿主显式将堆占比或线程阈值传为 `null` 时，由 KOOM 选取设备默认值。远程将该字段留空时先沿用宿主值。轮询周期作用于内存压力路径，Activity 泄漏重检仍走 KOOM 自身节奏。

旧版 APM 的 Activity 前后台重检间隔、次数、首次延迟和调试器开关已移除。重检默认值由 KOOM 管理，应用通过 APM 无法直接配置；默认策略、分析子进程准备和关闭语义见[泄漏专题](14-Activity内存泄漏检测与OOM触发.md)。

### 3.7 `AnrConfig`

`PerformanceConfig.anr` 控制 Matrix 系统信号 ANR 采集与独立上报，状态由 `PerformanceSdk.anrInitResult` 提供。独立接入示例见 [ANR 接入](../../../docs/client-integration/anr-local-collection.md)。

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `false` | 是否在受支持的主进程（API 23+、arm64-v8a）启用 ANR 采集；显式开启即可仅本地采集 |
| `uploadEnabled` | `false` | 是否通过共享会话上报已登记的 `SIGNAL_ANR`，须与 `enabled=true` 同时开启 |
| `sampleRate` | `1.0` | 聚合入口设备采样率，范围 `0.0..1.0` |
| `uploadIntervalMillis` | `30000` | 后台上传检查间隔（毫秒），必须为正数；不改变系统 ANR 判定规则 |
| `maxReportCount` | `20` | 最多保留的已完成本地报告数，范围 `1..200` |
| `maxStorageBytes` | `20 MiB` | 已完成报告正文总字节数上限，必须为正数 |
| `maxReportAgeMillis` | `7 天` | 已完成报告的最长保留时间（毫秒），必须为正数 |

### 3.8 健康观测（`healthEnabled`）

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `PerformanceConfig.healthEnabled` | `false` | 是否在主进程启用独立的 `HealthReporter` 前台与启动观测；仅宿主可显式开启，不受远程开关直接控制 |

开启后，`HealthReporter` 仅在主进程（`sessionId == processId`）启动，按启动和上海自然日可见去重，上报 `health_observation` v2 记录 JVM/Native/ANR 监控生效状态。授权撤回时可调用 `PerformanceSdk.revokeHealth()` 停止观测、取消在途请求并异步清空本地 `apm-health` 队列。授权与撤权口径见[前台观测接入](../../../docs/client-integration/README.md#前台活跃与监控覆盖)，持久化策略见[独立观测](08-网络通信与持久化队列.md#独立观测)。

## 远程配置与设备采样

聚合 SDK 启动时同步读取并校验本地缓存，以远程有效字段覆盖宿主传入值，其余字段保留宿主值或 SDK 默认值。缓存按规范化的服务地址与 App Key 隔离，位于 `noBackupFilesDir/performance-sdk/remote-config/`，文件名由来源指纹组成。配置仍处于默认态、缓存无效或 `remoteConfigEnabled=false` 时，由宿主配置决定启动参数。

SDK 组件启动后在后台拉取一次新快照。匹配 ETag 的 304 保留本地文件，200 通过校验后原子写入，下一次冷启动合并生效。校验或网络失败保留旧有效缓存。支持的远程字段及默认值见 [SDK 远程配置 API](../../../docs/api/sdk-remote-config-api.md)，发布验收步骤见[客户端接入](../../../docs/client-integration/sdk-remote-config.md)。

ANR、Jank、FPS、内存峰值和内存泄漏使用持久化的 `anonymousDeviceId` 与模块名确定采样命中，同一设备和模块在采样率不变时保持结果，提高采样率只扩大覆盖。未命中时跳过该模块的新采集，历史队列仍按各模块的上传规则补传，ANR 仍受 `uploadEnabled` 控制。Crash 不参与采样，应用显式关停模块与采样未命中的语义不同。

## 4. 元数据和跨模块共享规则

SDK 初始化时会自动解析并复用以下信息：

- Crash、ANR、Jank、FPS、内存、内存泄漏 report 与健康观测默认从同一 Application 获取元数据，复用 `ServiceConfig.buildId`（未设置时为默认派生 `versionName-versionCode`）、环境和渠道。
- SDK 首次初始化时为当前 Android 进程生成规范小写 UUID v4 `sessionId`/`processId`：主进程的
  `processId` 与 `sessionId` 相同，子进程独立生成；Crash、ANR、Jank、FPS、内存、健康观测和泄漏 report metadata
  复用这组身份，队列重试不重新生成。
- `CrashConfig` 可覆盖 Crash 自身事件元数据，`JankConfig.buildId` 可单独覆盖 Jank 的 `buildId`；FPS、内存、ANR、健康观测和内存泄漏 report 使用 Application 元数据和共享 `ServiceConfig.buildId`（或默认派生值）。
- 匿名设备 ID 持久化保存，各采集模块复用同一个 ID；仅启用 `memoryLeak` 时也会加载该 ID。
- 各上报模块共用网络会话、超时参数和 App Key 认证信息；Crash、ANR、FPS、内存与健康观测批次请求发送 `X-Schema-Version: 2`，内存泄漏 report 使用 multipart。
- Jank 的 `mappingId` 不参与自动推导，默认保持为空。

`PerformanceSdk.sessionId` 和 `PerformanceSdk.processId` 是只读属性，供示例或业务构造 `JankEvent`
时复用；事件字段契约以[服务端协议对照](09-服务端对接与数据协议.md)为准。

## 5. 初始化结果和异常

### 5.1 返回同一实例

同一进程中，使用相同 trim 后 App Key 和相等的 PerformanceConfig 重复初始化时，SDK 返回原实例。
配置比较使用数据类相等，不是再次规范化后比较：

```kotlin
val first = PerformanceSdk.initialize(this, appKey)
val second = PerformanceSdk.initialize(this, appKey)
check(first === second)
```

不同 App Key 或不同配置重复初始化会抛出 `IllegalStateException`。App Key 比较使用内部
指纹，不会在异常消息中记录原文。调用 `close()` 后可以重新初始化。

### 5.2 失败阶段与异常处理

空白 App Key 以及各配置数据类构造时的参数越界会直接抛出 `IllegalArgumentException`。

`PerformanceInitializationStage` 定义 7 个阶段枚举值（原 `FPS`/`MEMORY` 已合并为 `METRICS`），供 `PerformanceInitializationException` 区分初始化阶段：

- `VALIDATION`：配置或限制校验阶段。
- `METADATA`：Application 元数据解析失败（`PerformanceSdk.initialize` 包装抛出并释放已建会话）。
- `NETWORK`：共享网络会话创建失败（`PerformanceSdk.initialize` 包装抛出）。
- `CRASH`：Crash 组件阶段。
- `JANK`：Jank 组件阶段。
- `METRICS`：Metrics（FPS 与内存峰值）组件阶段。
- `MEMORY_LEAK`：Activity 泄漏检测与 KOOM 联动阶段。

组件 `prepare`/`start` 阶段如发生未捕获异常，`PerformanceRuntime` 会按已启动逆序调用 `close()` 回滚资源，并原样向上抛出该异常，不留下半初始化状态。ANR 组件和 `HealthReporter` 启动异常由 `PerformanceSdk` 捕获并记录后降级，不会导致整个 SDK 初始化失败（ANR 可通过 `anrInitResult` 观察到 `FAILED`）。

### 5.3 Jank 降级与失败状态

`JankComponent.start` 将 Rhea 返回状态映射为 `JankInitStatus` 并保存在 `PerformanceSdk.jankInitResult` 中，不会因 `UNSUPPORTED_DEVICE`、`NOT_MAIN_PROCESS` 或 `FAILED`（含 `INVALID_CONFIG`、`NATIVE_INIT_FAILED`、`MODE_CONFLICT` 等非就绪错误）而使整个 SDK 初始化失败：

- `PerformanceSdk.isJankAvailable` 为 `false`。
- Crash 及其他已启用组件继续正常运行。
- `jankInitResult` 保留映射后的状态（如 `UNSUPPORTED_DEVICE`、`NOT_MAIN_PROCESS`、`FAILED`）、`reporterReady` 及脱敏 `errorCode`，便于排查。

## 6. 运行时控制

```kotlin
val sdk = PerformanceSdk.current() ?: return

// 查看 Jank 初始化结果与可用性。
val jankStatus = sdk.jankInitResult
if (sdk.isJankAvailable) {
    sdk.flushAsync()
}

// FPS 仅在 API 24+、主进程和硬件加速窗口可用时采集；可按页面覆盖场景名。
if (sdk.isFpsAvailable) {
    sdk.setFpsScene(activity, "checkout")
    sdk.flushAsync()
}

// 内存指标只在主进程可用时采样；可手动触发后台上传检查。
if (sdk.isMemoryAvailable) {
    sdk.flushAsync()
}

// 导出并加入持久 ZIP 上传队列。
val result = sdk.exportAndEnqueue(event) { exportResult ->
    // 回调运行在 Rhea 导出线程；需要更新 UI 时请切回主线程。
    Log.d("Performance", "queued=${exportResult.queued}")
}

// 若用户撤回前台健康观测授权，立即停止并异步清理本地待发观测。
sdk.revokeHealth()

// 不再需要 SDK 时关闭；关闭后可以重新初始化。
sdk.close()
```

全量入口 `PerformanceSdk` 提供 `flushAsync()`、`revokeHealth()`、`jankInitResult`、`anr`、`anrInitResult`、`setFpsScene(...)`、`exportAndEnqueue(...)` 与 `close()`，不直接暴露 `flush()` 或 `pending*Count()`；如需读取单模块待上传数量，请通过对应独立模块的运行句柄（如 `CrashHandle.pendingEventCount()`、`JankHandle.pendingArtifactCount()`、`MetricsHandle.pendingFpsEventCount()` / `pendingMemoryEventCount()`）查询。

`flushAsync()` 异步触发所有已启动组件（含健康观测、Crash、ANR、Jank 与 Metrics）的后台刷新，不阻塞调用线程，也不跳过队列重试时间。Crash、Jank 和 FPS 封存队列会在启动、支持的网络恢复回调和周期调度时继续处理；当前没有接入 WorkManager。

FPS 的 flush 只保存 Store 已合并数据的快照并上传封存队列，不主动结算 Helper 当前桶，
也不封存当前会话。页面暂停时只结算到 Store；SDK close 或下次初始化恢复时才封存。
close 在专用后台线程执行 FPS 持久化，但调用线程会等待完成，且不承诺完成网络上传。
详细时序见[FPS 专题](05-FPS采集与场景汇总.md)。

## 7. 配置建议

1. 开发环境可以保留默认地址和 `debug` 环境；测试/生产环境应显式覆盖 `baseUrl`、`environment`
   和 `channel`。
2. 先调整 Crash 的批量大小和上传间隔，再根据设备存储空间调整 Jank 磁盘额度。
3. 打开对象分配、JNI Hook 或堆栈统计会增加采集开销，建议仅在确有诊断需求时启用。
4. 启用网络日志只用于排查请求问题，生产环境通常保持关闭。
5. App Key 通过本地构建属性或安全的 CI 注入，不要写入公开仓库。

## Looper 独立配置

`LooperMonitor` 不由 `PerformanceSdk` 自动启动或关闭。使用 `LooperMonitor.sMainMonitor` 或
`LooperMonitor.of(looper)` 获取共享实例，再注册监听；Activity 销毁时只注销自己的监听。

| RecordingConfig 字段 | 默认值 | 含义与限制 |
| --- | --- | --- |
| historyEnabled | false | 保存已完成消息逐条历史 |
| denseEnabled | false | 保存近期消息并累计完成消息数、执行耗时；独立于历史开关 |
| historyCapacity | 200 | 已完成历史容量，必须大于 0 |
| recentCapacity | 5000 | 近期列表容量，必须大于 0；累计计数不受淘汰影响 |

```kotlin
val monitor = LooperMonitor.sMainMonitor
monitor.configureRecording(
    LooperMonitor.RecordingConfig(historyEnabled = true, denseEnabled = true),
)
val listener = object : LooperMonitor.LooperListener {
    override fun onMessageBegin(log: String, beginNs: Long) {
        // 仅执行轻量操作；时间基准是 elapsedRealtimeNanos。
    }
    override fun onMessageEnd(log: String, beginNs: Long, endNs: Long) {
        val durationNs = endNs - beginNs
        // 消费本条消息耗时，不在此执行阻塞 I/O。
    }
}
monitor.register(listener)
val history = monitor.historySnapshot(includeCurrent = false)
val recent = monitor.recentSnapshot()
monitor.clearRecentMessages()
// 页面退出时注销；只有整个共享监控功能退出时才调用 monitor.close()。
monitor.unregister(listener)
```

实际改变配置会清空两类记录，从下一条完整消息生效。历史快照默认可附带执行中消息；
近期清空前已开始的消息不计入新统计周期。状态、回调配对与反射降级详见
[Looper 专题](06-Looper消息监控与超时回溯.md)。
