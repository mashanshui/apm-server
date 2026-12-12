# android-sdk-remote-config Specification

## Purpose

提供 Android SDK 的远程配置本地缓存合并、KOOM 监控阈值配置化、基于持久化设备标识的确定性模块采样以及后台异步拉取更新能力，使客户端在不阻塞冷启动的前提下安全应用服务端下发的运行参数。

## Requirements

### Requirement: KOOM 内存泄漏监控阈值配置化
SDK SHALL 将 KOOM 监控阈值与分析控制参数暴露到 `MemoryLeakConfig`，并由初始化流程传递给 KOOM 监控引擎。默认参数 MUST 保持 APM 原有行为。

#### Scenario: 使用自定义阈值初始化 KOOM 监控
- **WHEN** 宿主代码或远程配置向 `MemoryLeakConfig` 提供合法的 `heapThreshold`、`threadThreshold`、`fdThreshold`、`maxOverThresholdCount`、`analysisMaxTimesPerVersion`、`analysisPeriodPerVersionMillis`、`loopIntervalMillis` 与 `enableHprofDumpAnalysis`
- **THEN** Leak 模块在初始化时将这些参数完整应用到 KOOM 监控配置中

#### Scenario: 构造越界的 MemoryLeakConfig
- **WHEN** 构造 `MemoryLeakConfig` 时传入超出合法范围的阈值（例如 `heapThreshold` 不在 `0.5f..0.98f`、`loopIntervalMillis` 不在 `1_000L..300_000L` 、`analysisPeriodPerVersionMillis` 超过 `2_147_483_647L` 或 `sampleRate` 不在 `0.0..1.0`）
- **THEN** 构造函数 MUST 抛出 `IllegalArgumentException` 拒绝非法配置

### Requirement: 五模块确定性设备采样
SDK SHALL 为 `ANR`、`Jank`、`FPS`、`Memory`、`MemoryLeak` 五个模块支持 `[0.0, 1.0]` 范围的 `sampleRate` 参数，并基于持久化 `anonymousDeviceId` 与模块名进行确定性采样判定；`Crash` 模块 MUST 不受采样率过滤。

#### Scenario: 同一设备在采样率不变时判定稳定
- **WHEN** 同一设备使用相同的 `anonymousDeviceId` 与模块 `sampleRate` 多次冷启动初始化 SDK
- **THEN** 该模块每次启动的采样命中结果完全一致

#### Scenario: 提高采样率时满足单调扩量
- **WHEN** 某设备在 `sampleRate = 0.2` 时已命中某模块，后续服务端将该模块 `sampleRate` 调高为 `0.5`
- **THEN** 该设备在下次冷启动时依然命中该模块

#### Scenario: 未命中采样仅关闭本次新采集
- **WHEN** 某模块开启但当前设备未命中其 `sampleRate`（或 `sampleRate = 0.0`）
- **THEN** 本次进程不启动该模块的新数据采集，但 Crash、ANR、Jank、FPS、内存峰值与内存泄漏报告的既有持久化队列仍按各自上传策略补传

### Requirement: 冷启动零阻塞合并与优先级
SDK 在 `initialize()` 时 MUST 同步读取本地缓存的远程配置并与宿主传入的 `PerformanceConfig` 合并，按“远程配置 > 宿主本地配置 > SDK 默认值”的优先级生成最终生效配置，不得在初始化线程发起阻塞网络请求。缓存及缓存协商 MUST 按规范化服务地址与 App Key 隔离。

#### Scenario: 本地存在有效远程配置缓存
- **WHEN** 应用冷启动调用 `PerformanceSdk.initialize()` 且本地缓存存在有效且 `customized = true` 的远程配置
- **THEN** SDK 在不发网络请求的前提下完成合并，以远程配置中的字段覆盖宿主本地配置，并按合并后的配置启动各模块

#### Scenario: 服务端恢复默认或无远程缓存
- **WHEN** 本地无缓存，或缓存记录的服务端配置处于 `customized = false` 默认态
- **THEN** SDK 完全使用宿主传入的 `PerformanceConfig`（及其默认值）启动各模块

#### Scenario: 切换远程配置来源
- **WHEN** 宿主更换服务地址或 App Key，且当前来源尚无缓存
- **THEN** SDK 使用宿主配置启动，首次后台拉取不携带其他来源的 ETag，即使两个来源的服务端版本号相同

#### Scenario: 宿主显式关闭远程配置能力
- **WHEN** 宿主在 `ServiceConfig` 中设置 `remoteConfigEnabled = false`
- **THEN** SDK 忽略本地远程配置缓存且不发起后台拉取，完全使用宿主本地配置

### Requirement: 后台异步拉取、安全校验与下次启动生效
当 `remoteConfigEnabled = true` 时，SDK 在初始化完成后 SHALL 在后台线程异步请求 `GET /ingest/v1/sdk-config`（携带 `X-App-Key`、`X-Package-Name` 与本地缓存版本号对应的 `If-None-Match`），仅在全字段校验通过后原子写入本地缓存，且不修改当前进程已启动组件的配置。

#### Scenario: 拉取到新版本合法配置并落盘
- **WHEN** 后台拉取返回 HTTP 200 且配置载荷通过全部模块的参数范围与联动校验
- **THEN** SDK 通过原子写文件方式更新本地缓存与版本号，本次运行中的组件配置保持不变，下次冷启动时生效

#### Scenario: 服务端返回 304 Not Modified
- **WHEN** 后台拉取携带的 `If-None-Match` 与服务端当前版本号一致并收到 HTTP 304
- **THEN** SDK 保留现有本地缓存不变，不重写缓存文件

#### Scenario: 网络失败或返回非法配置载荷
- **WHEN** 后台拉取发生超时、网络错误、非 200/304 状态码，或返回的 JSON 存在越界/非法字段
- **THEN** SDK 记录告警日志并丢弃本次响应，保留原有本地缓存不受损坏，且不向宿主抛出未捕获异常
