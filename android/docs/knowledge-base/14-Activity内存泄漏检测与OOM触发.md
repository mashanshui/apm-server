# Activity 内存泄漏检测与 OOM 触发

[返回导航](README.md)

## 状态与范围

`performance-leak` 负责装配 KOOM、绑定成功报告回调及管理独立的报告队列。Activity 生命周期监听、弱引用重检、内存压力检测和堆分析由独立仓库中的 KOOM 实现；APM 公开配置不暴露 KOOM 类型。本链路不生成运行期内存峰值事件，也不使用指标队列。

## 配置与接入

全量 SDK 的 `PerformanceConfig.memoryLeak` 默认启用，独立接入使用 `LeakComponent` 和 `MemoryLeakConfig`。APM 接收 HPROF 分析开关与七个压力监控参数，默认沿用原先 APM 的堆、线程、FD 阈值及轮询和分析配置。参数与边界见 [SDK 配置指南](16-SDK配置指南.md#36-memoryleakconfig)。原 `foregroundScanIntervalMillis`、`backgroundScanIntervalMillis`、`maxRecheckCount`、`gcDelayMillis` 和 `skipWhenDebuggerConnected` 参数已移除，迁移时应删除这些调用参数。

APM 启用 Leak 时在内部开启 KOOM 的 Activity 检测，使用 KOOM 默认值：首次检查延迟 2 秒，前台重检间隔 60 秒、后台 20 分钟，最多 10 次，连接调试器时延期。独立接入 KOOM 时 Activity 检测默认关闭。Activity 重检策略仍由 KOOM 管理，与 APM 暴露的内存压力轮询间隔独立。

## 初始化与检测

主进程满足 Android API 21..36 和 KOOM 版本条件且 Leak 开启时，APM 创建报告上传器，初始化 KOOM 的公共配置和监控配置，绑定本次成功报告回调，并启动本组件拥有的 KOOM 会话。原有 OOM 采样循环以 5 秒延迟启动。KOOM 的 Activity 监听在生命周期回调中只记录弱引用，后台执行 GC 和有界重检；弱引用清除后移除候选，持续滞留时申请转储。调试器跳过时只延期，不累计重检次数。

KOOM 的 Activity 和内存压力路径及手动请求共享进程级新转储入口；检查分析开关和磁盘条件后，获准请求消耗一次额度并固定原因及报告接收方。Activity 路径使用 `runningInfo.dumpReason=activity_retained`。关闭或重建监控不会重置已消耗的进程额度；恢复旧 HPROF 不消耗新转储额度。

KOOM 的 `HeapAnalysisService` 在 `:heap_analysis` 独立进程执行。已注册 Leak 的 APM 入口在该进程只准备 KOOM `CommonConfig`，不创建主进程监控、报告回调或 APM 上传队列，即使 Leak 关闭也保留必要准备。

## 关闭、回滚与报告上传

APM 关闭时先关闭本次 KOOM 句柄，解除绑定并停止自己拥有的监控，再关闭本次报告上传器；初始化失败只清理本次持有资源。被解除绑定的在途分析不会把结果交给后续注册的新接收方。尚未确认的报告保留在磁盘，后续初始化恢复。

KOOM 分析成功后将完整 JSON 交给本次 APM 接收方，APM 补齐共享运行身份并先落盘，再在后台通过 `POST /ingest/v1/memory-reports` 上传 `metadata` 和 `report` 两个 JSON part；当前 SDK 不上传 HPROF。report 成功入队后删除原始 JSON，失败时保留原文件；HPROF 由本地回调按原策略清理。只有 HTTP 200、响应 eventId 一致且状态为 `accepted` 或 `duplicate` 才删除队列项。客户端步骤和服务端契约分别见[客户端接入](../../../docs/client-integration/memory-leak-reports.md)和[内存报告 API](../../../docs/api/memory-leak-reports-api.md)。

## 验证与限制

迁移验收在 Pixel_6、Android 15/API 35、arm64 模拟器上覆盖正常销毁、故意滞留及受控线程压力；Activity 路径使用仅限 Debug 验收的短间隔，Release 混淆消费者使用线程压力。隔离本机 HTTP 服务使用真实 KOOM 报告验证 `accepted`、确认丢失后重启恢复、原 eventId 重试及 `duplicate` 清理，不代表生产服务或 ClickHouse 验收。

验收使用的 KOOM `2.2.5-activity-fix-local` 和 APM `1.0.0-activity-fix-local` 是 Maven Local 版本；当前构建声明 KOOM `2.2.5`，本机该版本的 Java Leak AAR 和源码包与前述修复版本的对应文件校验值一致。远程发布与该坐标下全链路设备验收没有据此确认。默认 10 次重检时序、实体设备和更多 API/ROM 仍待验证。测试地图及证据边界见[构建测试](20-设备验证与采样实验.md#设备与跨端证据入口)。

源码入口：[LeakComponent](../../performance-leak/src/main/java/com/shanshui/performance/memory/leak/LeakComponent.kt)、[MemoryLeakConfig](../../performance-leak/src/main/java/com/shanshui/performance/memory/leak/MemoryLeakConfig.kt)、[OOMMonitorInitTask](../../performance-leak/src/main/java/com/shanshui/performance/memory/oom/OOMMonitorInitTask.kt)、[MemoryLeakReportReporter](../../performance-leak/src/main/java/com/shanshui/performance/memory/leak/MemoryLeakReportReporter.kt)。
