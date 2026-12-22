# SDK 初始化与生命周期

[返回导航](README.md)

初始化由 [PerformanceSdk](../../performance-sdk/src/main/java/com/shanshui/performance/PerformanceSdk.kt) 编排，共享会话由 Transport 提供，组件准备、启动和逆序关闭见 [PerformanceRuntime](../../performance-core/src/main/java/com/shanshui/performance/core/PerformanceComponent.kt)。

## 入口与目的

`PerformanceSdk` 把 Crash、ANR、Jank、FPS、主进程内存指标，以及 Activity 泄漏检测和 KOOM OOM 触发的启动、配置和资源关闭集中管理。应用在 `Application.onCreate()` 中显式调用；本库自身 Manifest 没有自动初始化 Provider。这里的“自动初始化”是指调用 `PerformanceSdk.initialize` 后，SDK 按配置装配 KOOM 及报告接收方，应用不需要直接调用内部初始化任务。

~~~kotlin
// appKey 由应用自己的配置来源提供；完整字段见配置指南。
val sdk = PerformanceSdk.initialize(application, appKey, PerformanceConfig())
~~~

参数清单和默认值统一维护在 [配置指南](16-SDK配置指南.md)。`service` 管网络与公共维度，`crash` 管异常事件，`anr` 分别控制信号采集与上传，`jank` 管 Rhea 和 ZIP，顶层 `fps` 管 FPS，`memory` 管主进程内存采样和上传，`memoryLeak` 控制 KOOM 监控装配及 report 上传；两条内存链路互不复用事件队列。

## 初始化调用链

~~~text
PerformanceSdk.initialize
  → trim App Key，拒绝空白
  → 持有 instance 锁，检查是否已有相同配置实例
  → 按宿主 ServiceConfig 创建 TransportSession
  → 创建共享事件上下文，解析应用元数据、安装身份和进程身份
  → 若开启远程配置，读取当前来源的有效缓存并与宿主参数合并
  → 按匿名设备 ID 和模块执行采样，得到本次生效配置
  → prepare 阶段优先准备 Leak，处理 KOOM 分析进程与监控会话
  → start 阶段按 Transport、Leak、Crash、Jank、Metrics、ANR、远程配置顺序启动
  → 若为主进程且 healthEnabled=true，启动独立 HealthReporter（失败仅降级）
  → 保存 SDK 实例
~~~

Leak 在准备阶段已创建的句柄不会重复创建。Metrics 分别管理 FPS（含 `frame-metrics-v1` 前台渲染挂起）和内存峰值。ANR 组件与 `HealthReporter` 启动异常会记录失败并降级，不阻断整体 SDK 初始化，ANR 可通过 `anrInitResult` 查看结果。远程配置由 `RemoteConfigStore`/`RemoteConfigMerger`/`RemoteConfigFetcher` 协同完成：当 `service.remoteConfigEnabled=true` 时，初始化同步读取按来源隔离的有效本地缓存并与宿主参数合并，组件启动后在后台异步拉取一次新快照（304 保留、200 校验后原子落盘），供下一次冷启动合并生效。模块采样与待上传任务的关系见[远程配置与设备采样](16-SDK配置指南.md#远程配置与设备采样)。

匿名设备 ID 由 Crash 目录下的 `anonymous-device-id` 文件保存，即使仅启用 Jank 或 `memoryLeak` 也复用这一实现。应用元数据包含包名、版本名和 versionCode，公共 `buildId` 优先取 `ServiceConfig.buildId`，未指定时默认派生为 `versionName-versionCode`。Crash 配置可以覆盖其事件元数据，Jank 另有 `buildId` 覆盖；ANR、FPS、内存、健康观测和内存泄漏 report 使用 Application 元数据和公共 `buildId`。

SDK 在本进程第一次初始化时生成并缓存一个 `RuntimeIdentity`。主进程的 `processId` 与本次进程启动的
`sessionId` 相同；子进程各自生成独立的 `sessionId`/`processId`。Crash、ANR、FPS、`memory_peak_summary`、
`health_observation`、内存泄漏 report metadata 和 Rhea Jank ZIP 都复用当前进程的 `processId`，事件重试不重新生成；
`JankEvent` 的 `sessionId` 由调用方传入（建议复用 `PerformanceSdk.sessionId`）。Activity 泄漏检测本身
不单独生成事件，但其 report metadata 使用同一身份。

## Activity 泄漏检测与 KOOM 初始化

`memoryLeak.enabled=true` 且满足主进程、Android API 21..36 和 KOOM 版本条件时，`LeakComponent` 创建 `MemoryLeakReportReporter`，由 `OOMMonitorInitTask` 准备 KOOM 配置、绑定本次成功报告接收方并启动独占监控会话。原有 OOM 采样循环延迟 5 秒启动，Activity 生命周期监听及重检由 KOOM 管理。`memoryLeak` 不改变 PSS/VSS/Java heap 采样配置。

KOOM 分析服务位于 `:heap_analysis`。该进程通过已注册 Leak 的 SDK 入口只准备 KOOM `CommonConfig`，不注册监控配置或报告回调，也不启动检测和创建 APM 报告队列。Leak 关闭时仍准备公共配置，但不会启动检测或报告接收方。

KOOM 在后台按弱引用、前后台间隔和调试器策略重检，Activity 与原有 OOM 压力路径共用进程级新转储额度。获准的 Activity 请求以 `activity_retained` 标记原因；分析成功后回调绑定到本次接收方，APM 将完整 JSON 和共享身份持久化，再异步上传。关闭会先解除本次 KOOM 会话，再关闭报告上传器；旧会话的迟到结果不会转交新会话，未确认的队列项留待下次恢复。检测策略与验证范围见[泄漏专题](14-Activity内存泄漏检测与OOM触发.md)。

## 幂等、降级与异常

- 相同 trim 后 App Key 指纹、相等的 `PerformanceConfig` 返回同一实例。配置比较采用数据类相等，不保证“字符串规范化后相同”的不同配置对象也被接受。
- 不同配置或 Key 重复初始化抛出 `IllegalStateException`，不会热更新现有实例。
- 空白 Key 与各配置数据类构造时的参数校验失败直接抛出 `IllegalArgumentException`。
- `PerformanceInitializationException.stage` 枚举包含 7 个值：`VALIDATION/METADATA/NETWORK/CRASH/JANK/METRICS/MEMORY_LEAK`；`PerformanceSdk.initialize` 当前将共享传输会话与元数据解析失败分别包装为 `NETWORK` 和 `METADATA` 阶段异常抛出。
- Rhea/Jank 的 `UNSUPPORTED_DEVICE`、`NOT_MAIN_PROCESS` 及 `FAILED`（含配置无效或原生初始化失败）均由 `JankComponent` 映射并保存在 `jankInitResult` 中，不会导致整个 SDK 初始化失败，已启用的 Crash 及其他组件保持运行。
- `isJankAvailable` 代表 Jank Reporter 就绪；纯异步初始化可返回 `INITIALIZING`，不代表已开始采样，需通过 `JankDiagnostics` 查询两项来源状态；`isFpsAvailable` 代表 FPS Reporter 的开关与进程条件，不代表某个 Window 已开始产生有效帧。
- `isMemoryAvailable` 代表主进程内存 Reporter 已创建；内存采样不依赖 Jank/FPS 开关，子进程不会创建 Reporter。
- `isMemoryLeakAvailable` 代表本次 KOOM 监控会话及报告上传器已创建；不满足主进程、API 或 KOOM 版本条件时返回 `false`。
- FPS 由 Metrics 根据有效 FPS 配置和进程条件启动，Rhea 可用性与 FPS 就绪状态分别判断。
- 独立健康观测（`healthEnabled=true` 且为主进程）由 `HealthReporter` 运行，初始化失败仅记录警告并降级，不影响其他模块。

组件 `prepare`/`start` 阶段发生未捕获异常时，`PerformanceRuntime` 按已启动逆序调用 `close()` 尽量清理本次已创建资源，并原样抛出该异常（ANR 与 `HealthReporter` 内部已捕获并降级）。Leak 初始化失败时释放本次新建的报告上传器；未取得的 KOOM 会话不由本组件关闭。

## 运行时操作

| API | 当前语义 |
| --- | --- |
| `current()` | 返回本进程当前实例，未初始化为 null |
| `flushAsync()` | 请求后台刷新（含健康观测、Crash、ANR、Jank 与 Metrics）；不等待上传完成，不跳过重试时间 |
| `anrInitResult` / `anr` | ANR 初始化状态及可用句柄，上传条件见[冻结与上传](18-ANR客户端采集与本地报告.md#冻结与上传) |
| `jankInitResult` / `isJankAvailable` | Jank 初始化结果（含 `status`/`reporterReady`/`errorCode`）及是否可采集导出 |
| `isFpsAvailable` | FPS 与前台挂起采集是否可用 |
| `isMemoryAvailable` | 内存 Reporter 是否可用 |
| `isMemoryLeakAvailable` | 本次 KOOM 监控会话和 report 上传器是否已创建 |
| `revokeHealth()` | 撤回健康观测授权：停止监听、取消在途请求并异步清除 `apm-health` 下全部目标持久化数据 |
| `sessionId` | 当前进程本次应用启动实例的只读 UUID v4；供 `JankEvent` 等调用方复用 |
| `processId` | 当前 Android 进程的只读 UUID v4；主进程等于 `sessionId`，子进程独立 |
| `setFpsScene(activity, scene)` | 设置场景，null 恢复 Activity 类名；非主线程调用会转发 |
| `exportAndEnqueue(event, callback)` | 请求 Rhea 导出并入队；回调的 queued 不代表服务端确认 |
| `close()` | 停止健康观测（保留待传文件）、按逆序关闭全部组件与共享会话；之后可重新初始化 |

> 全量入口 `PerformanceSdk` 不直接暴露 `flush()` 或各队列 `pending*Count()`；待上传计数查询位于各独立模块句柄（`CrashHandle.pendingEventCount()`、`JankHandle.pendingArtifactCount()`、`MetricsHandle.pendingFpsEventCount()` / `pendingMemoryEventCount()`）。

## 关闭与取舍

Crash 初始化先恢复 JVM 与 Native 未完成记录，再安排上传；`nativeEnabled=false` 仍恢复旧 Native 暂存。启用时预创建 Native 文件和工作者，安装失败保留 JVM 能力；关闭时只恢复仍由本模块持有的信号处理器。备用信号栈只覆盖安装线程，详见 [Crash 专题](03-Crash采集与上报.md#native-信号与原始现场)。

`close` 使用原子标志保证重复调用无副作用，与初始化共用锁。先停止 `HealthReporter`（保留未确认观测文件；如需撤权清空请调用 `revokeHealth()`），再通过 `PerformanceRuntimeRegistry.close()` 按启动逆序关闭远程配置、ANR、Metrics、Jank、Crash、Leak（先解除本次 KOOM 绑定并停止本次监控，再关闭报告上传器），最后释放共享网络。KOOM 的进程级新转储额度不会因关闭而重置。

组件启动失败时，`PerformanceRuntime.closeStarted()` 按组件逆序尽量释放本次已经创建的资源。FPS 关闭时把磁盘工作提交给专用线程，但会通过 `task.get()` 等待，因此调用线程仍可能等待持久化完成。泄漏 report 仍在生成后保存到独立队列。内存指标则只累计本轮峰值：新高立即保存 current，无新高按周期提交脏检查点，close 取消本实例任务并把最后检查点排到共享采样线程，不封存或上传当前轮。同进程重建须排在旧采样及最终检查点之后恢复原 eventId、身份和元数据；新进程才先可靠封存旧轮。内存 close 不在调用线程读写快照，但整个 SDK close 仍可能等待其他组件。关闭不承诺上传完成，不删除未确认历史任务；边界见[内存专题](13-内存指标采集与上传.md)。Crash close 恢复旧异常 handler 的前提是当前 handler 仍是自己安装的实例。

## 源码与验证依据

- [PerformanceSdk.initialize/rollback/close](../../performance-sdk/src/main/java/com/shanshui/performance/PerformanceSdk.kt)
- [组件运行时](../../performance-core/src/main/java/com/shanshui/performance/core/PerformanceComponent.kt)
- [RuntimeIdentity](../../performance-core/src/main/java/com/shanshui/performance/identity/RuntimeIdentity.kt)
- [LeakComponent](../../performance-leak/src/main/java/com/shanshui/performance/memory/leak/LeakComponent.kt)
- [MemoryLeakReportReporter](../../performance-leak/src/main/java/com/shanshui/performance/memory/leak/MemoryLeakReportReporter.kt)
- [OOMMonitorInitTask](../../performance-leak/src/main/java/com/shanshui/performance/memory/oom/OOMMonitorInitTask.kt)
- [HealthReporter](../../performance-sdk/src/main/java/com/shanshui/performance/HealthReporter.kt) 与远程配置 [RemoteConfigStore](../../performance-sdk/src/main/java/com/shanshui/performance/remoteconfig/RemoteConfigStore.kt) / [RemoteConfigMerger](../../performance-sdk/src/main/java/com/shanshui/performance/remoteconfig/RemoteConfigMerger.kt) / [RemoteConfigFetcher](../../performance-sdk/src/main/java/com/shanshui/performance/remoteconfig/RemoteConfigFetcher.kt)
- [配置映射](../../performance-sdk/src/main/java/com/shanshui/performance/PerformanceConfig.kt)
- [ApplicationMetadataTest](../../performance-core/src/test/java/com/shanshui/performance/ApplicationMetadataTest.kt)、[PerformanceConfigTest](../../performance-sdk/src/test/java/com/shanshui/performance/PerformanceConfigTest.kt)、[PerformanceSdkIntegrationTest](../../performance-sdk/src/test/java/com/shanshui/performance/PerformanceSdkIntegrationTest.kt)、[HealthReporterTest](../../performance-sdk/src/test/java/com/shanshui/performance/HealthReporterTest.kt)、[RuntimeIdentityTest](../../performance-core/src/test/java/com/shanshui/performance/identity/RuntimeIdentityTest.kt)

以上测试覆盖纯值、配置、远程合并与组件边界；迁移后的 KOOM 设备、混淆消费者和隔离 HTTP 联调证据及限制见[设备验证](20-设备验证与采样实验.md#设备与跨端证据入口)。

## 卡顿导出诊断补充

`exportAndEnqueue` 保留 `BUSY`、`DISABLED`、无效/超前时间范围和空窗口等拒绝原因；页面仅对 `BUSY` 重试。
`JankExportResult` 区分 `SUCCESS/PARTIAL/EMPTY/FAILED`，携带记录数、被覆盖记录数、入队前的 ZIP 大小及路径。
空记录、空文件及失败不会进入上传队列，`queued` 仅表示入队，原文件可能随后被上传线程删除。
异步配置、默认值和校验见 [配置指南](16-SDK配置指南.md#33-jankconfig)。
