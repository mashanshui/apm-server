# SDK 测试配置真实链路核验

2026-12-12（北京时间）。使用 Edge、本地 Spring Boot 与隔离 PostgreSQL 16、Pixel 6 Android 15 API 35 arm64 模拟器。SDK 配置由 PostgreSQL 持久化，遥测使用隔离后端的内存存储。验收使用示例 Debug APK 和独立测试应用。

## 请求与冷启动

| 时间 | 操作 | 结果 |
|---|---|---|
| 10:55:04 | 发布前设备冷启动 | v0 缓存，启动参数来自宿主 |
| 10:55:22 | 点击「测试配置」 | 42 个控件与预设一致，网页无 API 请求；管理端快照不变，客户端带 ETag 0 返回 304 |
| 10:55:22 | 点击「保存并发布」 | 网页发送 1 次 PUT 并返回 200，版本从 v0 增至 v1。请求、响应、PostgreSQL JSONB 和客户端 GET 都与预设一致 |
| 10:55:59 | 发布后第 1 次冷启动 | 启动时 42 项与宿主基线一致；OkHttp 带 ETag 0 获得 200 和 ETag 1，SDK 将 42 项写入 v1 缓存 |
| 10:56:01 | 发布后第 2 次冷启动 | 初始化时应用 v1，42 项与预设完全一致；后台请求带 ETag 1 返回 304，缓存文件内容保持不变 |
| 10:57:00–10:57:16 | 网页恢复默认，再冷启动两次 | DELETE 返回 v2。拉取 v2 的进程仍沿用 v1。下一个进程启动时全部回落宿主配置，后台请求命中 304 |
| 停止隔离后端后 | 冷启动 | SDK 初始化成功，远程拉取失败，v2 缓存与中断前逐字节一致 |

设备值通过调试器读取真实 APK 中 SDK 即将交给组件的启动配置。读取后恢复执行，实际网络请求和缓存写入由 SDK 自身完成。发布时原进程仍运行，设备缓存保持 v0。模拟器未连接真实业务环境。

## 逐项对照

| 字段 | 宿主基线 | 拉取 v1 的启动 | 服务端与设备 v1 缓存 | 下一次启动生效 |
|---|---:|---:|---:|---:|
| `crash.enabled` | true | true | true | true |
| `crash.nativeEnabled` | true | true | true | true |
| `crash.uploadIntervalMillis` | 30000 | 30000 | 3000 | 3000 |
| `crash.batchSize` | 20 | 20 | 20 | 20 |
| `anr.enabled` | true | true | true | true |
| `anr.uploadEnabled` | true | true | true | true |
| `anr.sampleRate` | 1.0 | 1.0 | 1 | 1.0 |
| `anr.uploadIntervalMillis` | 30000 | 30000 | 3000 | 3000 |
| `jank.enabled` | true | true | true | true |
| `jank.sampleRate` | 1.0 | 1.0 | 1 | 1.0 |
| `jank.foregroundOnly` | true | true | true | true |
| `jank.enableSyncSampling` | false | false | true | true |
| `jank.enableAsyncSampling` | true | true | true | true |
| `jank.enableJniHook` | true | true | false | false |
| `jank.enableObjectAllocation` | true | true | false | false |
| `jank.enableWakeup` | true | true | false | false |
| `jank.enableRusage` | true | true | false | false |
| `jank.enableStackCaptureStats` | true | true | false | false |
| `jank.minSampleIntervalMillis` | 10 | 10 | 5 | 5 |
| `jank.asyncSampleIntervalMillis` | 50 | 50 | 10 | 10 |
| `jank.uploadIntervalMillis` | 30000 | 30000 | 3000 | 3000 |
| `fps.enabled` | true | true | true | true |
| `fps.sampleRate` | 1.0 | 1.0 | 1 | 1.0 |
| `fps.snapshotIntervalMillis` | 5000 | 5000 | 1000 | 1000 |
| `fps.uploadIntervalMillis` | 30000 | 30000 | 3000 | 3000 |
| `fps.batchSize` | 20 | 20 | 20 | 20 |
| `memory.enabled` | true | true | true | true |
| `memory.sampleRate` | 1.0 | 1.0 | 1 | 1.0 |
| `memory.foregroundSamplingIntervalMillis` | 10000 | 10000 | 1000 | 1000 |
| `memory.backgroundSamplingIntervalMillis` | 30000 | 30000 | 5000 | 5000 |
| `memory.uploadIntervalMillis` | 30000 | 30000 | 3000 | 3000 |
| `memory.batchSize` | 20 | 20 | 20 | 20 |
| `memoryLeak.enabled` | true | true | true | true |
| `memoryLeak.sampleRate` | 1.0 | 1.0 | 1 | 1.0 |
| `memoryLeak.enableHprofDumpAnalysis` | true | true | true | true |
| `memoryLeak.heapThreshold` | 0.9 | 0.9 | 0.75 | 0.75 |
| `memoryLeak.threadThreshold` | 50 | 50 | 40 | 40 |
| `memoryLeak.fdThreshold` | 300 | 300 | 150 | 150 |
| `memoryLeak.maxOverThresholdCount` | 1 | 1 | 1 | 1 |
| `memoryLeak.analysisMaxTimesPerVersion` | 3 | 3 | 3 | 3 |
| `memoryLeak.analysisPeriodPerVersionMillis` | 1296000000 | 1296000000 | 3600000 | 3600000 |
| `memoryLeak.loopIntervalMillis` | 5000 | 5000 | 1000 | 1000 |

KOOM 实际注册堆占比 0.75、线程阈值 40、FD 阈值 150。示例进程的 FD 数达到 160 时触发堆分析，分析进程初始化 SDK 后产生一次额外的条件请求，服务端返回 304。

## 范围

本次端到端使用独立测试应用，验证配置发布、缓存和启动参数；真实业务应用、物理真机、Release SDK 及生产容量未纳入本次验收。Crash 和 ANR 等各模块触发到遥测入库仍按各自的专项证据判断。

返回[验收资料](README.md)，接入步骤见 [SDK 远程配置接入](../client-integration/sdk-remote-config.md)。
