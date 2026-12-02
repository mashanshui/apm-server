# APM 接入与上传验证

## JVM 构建与进程边界

- 初次验证使用 KOOM 本地坐标 `io.github.mashanshui:koom-java-leak:2.2.5-activity-local`；核验问题修复后切换至 `2.2.5-activity-fix-local`。
- 运行 `bash android/gradlew -p android :performance-leak:testDebugUnitTest :performance-sdk:testDebugUnitTest --offline --console=plain`，共 26 项通过、0 失败、0 跳过。
- Leak 边界测试覆盖启用时绑定本次 reporter、关闭及重复关闭、初始化失败回滚、禁用和 `:heap_analysis` 进程仅准备公共配置，以及普通子进程不创建报告队列。边界测试使用替身，不证明真实 KOOM 设备链路。
- APM 已移除自身 Activity 弱引用检测及重检参数；KOOM 会话在主进程由 Leak 组件启用，分析子进程不创建上传队列。

## 成功回调与资源归属

- JVM 回调测试将包含中文与嵌套引用链的完整 JSON 写入真实持久队列，重建队列后按字节比较报告并核对事件、会话及进程身份；写入失败时原始 KOOM 文件仍保留。
- KOOM 回调固定持有创建时的 reporter；APM 迟到回调测试以及 KOOM 的绑定竞争和关闭测试共同覆盖重建后结果不串入新会话。
- Pixel_6/API 35 上直接执行 `AnalysisFailureInstrumentedTest`，1 项通过：向 KOOM `AnalysisReceiver` 发送失败结果后没有调用 APM 报告接收方。设备安装使用 `--bypass-low-target-sdk-block` 运行仅供测试的库测试 APK。
- Leak 关闭顺序为先关闭本次 KOOM 会话，再关闭本次 reporter；初始化失败只回滚新建 reporter，不停止其他会话。

## 示例与独立分析进程

- 示例正常配置通过 `PerformanceSdk` 和 APM 自有 `MemoryLeakConfig(enabled = true)` 启用 Leak。`KoomArtifactInstrumentedTest` 更新为验证真实 Activity 泄漏报告、引用链以及入队记录中的共享 sessionId、processId 和 eventId。
- 在 Pixel_6、Android 15/API 35、arm64 模拟器执行隔离 Debug 测试，1 项通过。命令使用 `-Pperformance.testBuildType=debug -Pperformance.leakAcceptance=true -Pperformance.baseUrl=http://127.0.0.1:1` 和合成 App Key；专用包名为 `.leaktest`。
- 验收构建在主进程通过仅存在于 Debug 变体的内部接线预置 KOOM 短间隔，再由 APM SDK 绑定并启动监控；不是 KOOM 默认重检时序的验证。测试确认 `dumpReason=activity_retained`、测试 Activity 的 GC Root 引用链和完整报告进入 APM 队列。
- 进程日志分别确认主进程启动 Activity 监听及 KOOM 会话并接收成功报告；`:heap_analysis` 进程跳过短间隔测试接线，仅完成 KOOM 公共配置，Leak 可用状态为 false，未出现监听或会话启动日志。此前的 JVM 边界测试同时覆盖分析进程不创建 reporter。
- 首次设备测试因测试框架关闭 Activity 后切到其空白页面，KOOM 等待宿主恢复前台而超时；调整为在关闭泄漏页面后重新启动示例前台页面，重新执行通过。

## 迁移前队列与请求契约

- 固定样本使用迁移前的 `record.json` 与 `report.json` 持久化格式；队列实现本身未因迁移改写。测试恢复样本中的 eventId、sessionId、processId 和已有重试次数。
- MockWebServer 接收真实 Retrofit 请求：首次返回 503 和 `Retry-After`，重建队列后再次请求仍使用原身份，收到 `duplicate` 后删除队列项。请求包含 `X-App-Key`，multipart 仅有 `metadata` 和 `report` 两个 JSON part，报告正文保持原样且没有 HPROF 或 gzip。
- 既有队列和上传器测试继续覆盖 `accepted`、`duplicate`、可重试失败及永久错误隔离；固定样本为合成数据，不代表真实设备历史队列。

## 发布坐标与消费者隔离

- 使用 `-Pperformance.version=1.0.0-activity-local` 将本次九个 APM 模块发布到 Maven Local；`performance-leak` 的 POM 将 `io.github.mashanshui:koom-java-leak:2.2.5-activity-local` 声明为运行时依赖。两个版本均为本地验证版本，未发布到远程仓库。
- 基于发布坐标分别构建独立 Leak、全量 SDK、仅 Crash 和仅 Metrics 的 Release APK，四种消费者均构建成功；编译和运行时依赖图均无解析失败。独立 Leak 与全量 SDK 的运行时依赖图包含新 KOOM；仅 Crash 和仅 Metrics 的两种依赖图均不包含 KOOM、Rhea、ShadowHook 或 Native Tools。
- 检查四个 APK 合并清单：独立 Leak 和全量 SDK 均包含 KOOM 的 `:heap_analysis` 服务，仅 Crash 和仅 Metrics 均不包含。arm64 APK 中，独立 Leak 含 KOOM 转储、分析所需 SO；仅 Crash 只含 Crash 自身 SO，Metrics 不含 SO。
- 新增独立 Leak 消费探针只声明 `performance-leak` 坐标并使用 APM 自有类型。

## 发布坐标的混淆 APK

- 独立 Leak 消费者通过 `com.shanshui.nativelib:performance-leak:1.0.0-activity-local` 构建 Release APK，R8 混淆开启，设备测试断言目标应用不可调试。APK 合并清单含 `:heap_analysis`；arm64 包含 KOOM fast-dump、strip-dump、xhook、Kwai 基础库和 C++ 运行库。
- Pixel_6/API 35/arm64 上执行 `MinifiedLeakConsumerTest`，1 项通过。测试线程触发原有线程压力阈值，KOOM 在独立进程分析，成功回调将真实 JSON 和 metadata 写入 APM 队列；测试解析报告各集合并验证事件 ID、包名及进程身份。
- R8 mapping 显示 KOOM 的报告交付和会话句柄类已重命名；APM 的 `KoomReportReceiver` 依照 SDK 发布的消费者规则保留。真实入队证明这条混淆后的绑定链路有效。
- 使用 `javap -public` 核对发布 AAR：`MemoryLeakConfig`、`LeakComponent.start`、`PerformanceConfig.getMemoryLeak` 和 `PerformanceSdk.initialize` 的公开配置及调用入口使用 APM 自有类型。
- 初次运行仪器测试时，AndroidX 运行器所需 Kotlin 类被目标 APK 的 R8 裁剪；仅在该验证消费者的规则中保留 Kotlin 标准库后重新构建并通过。没有为验证额外保留 KOOM 类；该规则不是 SDK 发布规则。

## 模拟器三种触发路径

- 在 Pixel_6、Android 15/API 35、arm64 模拟器分别运行三项仪器测试，均为 1 项通过；这些是设备模拟器结果，不是 JVM 替身结果或真机结果。
- 正常销毁：由生命周期回调保存弱引用并通过引用队列确认回收，KOOM 日志为 `collected=1, leaked=0`，观察窗口内没有新的报告或 HPROF。首次探针通过反复读取弱引用观察状态时造成测试自身保留，改用引用队列后通过。
- 故意泄漏：示例按按钮建立 Activity 静态强引用，KOOM 报告原因为 `activity_retained`，测试断言 GC Root 引用链包含 `TestMemoryLeakActivity`。主进程 PID 20631 请求 dump 并接收回调，分析进程 PID 20693 独立完成分析；在清理前观察到 HPROF 为 45,710,446 字节。
- 原有压力：发布坐标 Release 消费者用 64 个测试线程触发 `reason_thread_oom`，主进程 PID 20886 接收报告，PID 20989 完成独立分析；观察到 HPROF 为 45,305,114 字节，报告含 2 条 GC 引用链。此路径验证原有线程压力触发，不代表正式设备上的内存压力分布。
- 示例的 Activity 验收使用仅限 Debug 的短间隔配置；压力验收使用混淆后的 Release 制品。两种报告在各自回调后均进入 APM 本地持久队列；HPROF 仅在本地分析后清理。

## 真实报告、HTTP 接收和重启恢复

- 运行 `APM_KOOM_DEVICE_VERIFY=true bash backend/gradlew -p backend test --tests com.shanshui.apmserver.MemoryLeakDeviceHttpTests --offline --console=plain`，1 项通过。测试启动仅监听本机随机端口的 Spring Boot HTTP 服务，使用 H2 和内存报告仓库；未操作已有服务或业务数据库。测试 App Key 仅通过标准输入和构建环境传递。
- Pixel_6 模拟器的真实 Activity 泄漏经 KOOM 本地转储与独立进程分析、APM 回调和持久队列后上传。服务端成功解析 `activity_retained` 和测试 Activity 的 GC Root 引用链；本次报告 JSON 为 3,042 字节。
- 本机故障代理核对 App Key、JSON 内容和 multipart：请求恰好包含 `metadata` 与 `report`，没有 HPROF 部件。隔离后端首次返回 `accepted` 且附件状态为 `absent`；代理随后向 SDK 注入 503 和 `Retry-After`，模拟确认丢失。
- 测试强制结束示例进程后读取未确认队列，确认重试次数已持久化且报告正文与首次上传逐字节一致；新进程以不同进程身份恢复队列，第二次上传仍使用原始 eventId 和完全相同的两个部件。隔离后端返回 `duplicate`，SDK 收到确认后删除原队列项。
- 首次执行联合验收时，设备侧重启恢复通过，但主机侧检查命令的 shell 参数未正确传递导致测试失败；改用 `run-as ls` 检查队列后完整重跑通过。验证脚本只输出脱敏摘要，不保存原始报告或临时凭据。

## 验证边界

Activity 检测使用 Debug 短间隔；Release 测试使用受控线程压力。尚未在实体设备、KOOM 默认 Activity 重检时序、生产部署服务或 ClickHouse 持久存储上进行本次端到端验收。KOOM 和 APM 验证制品仅发布到本机 Maven Local，尚未远程发布。

## 核验问题修复回归

- 新增真实 Android 进程测试：已有 KOOM 宿主持有公共配置和监控会话时，APM 启动被拒绝但宿主日志配置、原会话及公共生命周期注册保持不变；普通回调绑定也不能接管该会话。随后模拟 `sdkVersionMatch=false`，确认 APM 判定不可用，KOOM 不启动监控、不受理转储且不消费进程额度。隔离模拟器上 1 项通过。
- 正常销毁设备测试除确认 Activity 已回收和没有报告外，还通过仅存在于 Debug 的探针直接断言没有受理堆转储，并检查没有新增 HPROF；隔离模拟器上 1 项通过。
- 使用修复版 KOOM 构建后，Leak 和 SDK 的 JVM 测试共 27 项通过；重新运行隔离后端 HTTP 联合测试 1 项通过，真实 Activity 报告先后获得 `accepted` 和 `duplicate`，重启补传沿用原事件身份，确认后队列清理。
- APM 模块以 `1.0.0-activity-fix-local` 发布到 Maven Local；其 Leak POM 传递依赖 KOOM `2.2.5-activity-fix-local`。基于该 APM 坐标重新构建混淆 Release 消费者并在隔离模拟器完成真实线程压力分析，1 项通过；HPROF 为 44,941,156 字节，报告含 2 条引用链。
- 本轮设备结果均来自独立创建、完成后清理的 Android 15/API 35/arm64 模拟器；没有改动用户原有运行中的模拟器或业务服务。两套修复制品仍仅存在于本机 Maven Local。
