# KOOM 前置交付核验

## 检测与调度

- 核验对象：独立 KOOM 工作区 `koom-java-leak` 的本次工作树源码；该工作区原有发布相关未提交修改保留。
- JVM：`JAVA_HOME=<JDK 11> ./gradlew :koom-java-leak:testSharedCppDebugUnitTest --offline --console=plain`，9 项通过、0 失败。其中 4 项验证弱引用正常回收、持续存活、调试器延期、前后台间隔和清理；5 项验证转储竞争、报告接收方与关闭时序。
- 模拟器：Pixel_6、Android 15/API 35、arm64。先构建 `:koom-java-leak:assembleSharedCppDebugAndroidTest`，再用 `adb shell am instrument` 直接运行检测器及分析结果接收器测试，6 项通过、0 失败。
- 设备测试覆盖真实 Activity 的启动和销毁、监听关闭后重新创建、后台工作线程、调试器延期、前后台重调度和取消尚未开始的扫描。其中部分调度事件由测试直接注入，正常回收通过 JVM 可控弱引用验证。
- 原 Gradle 设备运行器发生 Protobuf 类冲突并中止，输出为 0 项；该次结果不计入通过数量。上述 6 项来自直接 instrumentation 运行。

## 转储竞争与报告绑定

- 原有 OOM 阈值、超过阈值次数及按版本分析次数和时间窗口的配置保持原值；OOM 采样仍在满足原条件后申请转储。
- JVM 并发测试同时提交 `oom` 与 `activity_retained`，仅一个申请被受理，并保留获准申请的原因；禁用分析和磁盘不足不消费额度。
- JVM 会话测试证明旧绑定关闭后，其已受理任务不会交给随后注册的接收方；新任务快照可交付给新绑定。
- Android instrumentation 以 `RESULT_CODE_FAIL` 驱动真实 `AnalysisReceiver`，只进入失败回调，不调用成功回调。

## 本地制品与独立分析

- 本地坐标：`io.github.mashanshui:koom-java-leak:2.2.5-activity-local`，以及同版本的 monitor-base、fast-dump、shark、xhook 和 kwai-android-base。只发布到 Maven Local，未发布远程仓库。
- KOOM 独立消费探针通过该本地坐标构建 Java Shared Debug APK；POM 包含分析所需传递依赖。APK 合并清单包含 `:heap_analysis` 服务，arm64 包含 `libkoom-fast-dump.so`、`libkoom-strip-dump.so` 和 `libxhook_lib.so`；AAR 包含 HeapReport 和 JNI 保留规则。
- KOOM 示例在 Pixel_6/API 35/arm64 独立运行真实泄漏测试，1 项通过：成功产生非空 HPROF，独立分析进程交付 JSON，`dumpReason` 为 `activity_retained`，运行时内存字段非零，`gcPaths` 包含该 Activity 的 GC Root 引用链。测试同时验证已持有会话不可被接管，旧句柄重复关闭不会停止新会话。
- 独立接入说明位于 KOOM 仓库的 `docs/Activity泄漏检测接入.md`。初次断言曾误查 `leakObjects`；该报告的 Activity 引用链实际位于 `gcPaths`，修正断言后重新运行通过。

## 验证边界

上述真实分析来自 KOOM 示例源码构建；本地发布坐标的独立消费者已完成构建及制品检查，尚未单独用该坐标在设备执行堆分析。APM 报告队列和 HTTP 上传由后续任务验证。

## 核验问题修复回归

- 修复版 KOOM 及其所需依赖发布到 Maven Local 的独立版本 `2.2.5-activity-fix-local`；原 `2.2.5-activity-local` 留作之前验收记录，未覆盖或远程发布。
- `DumpRequestCoordinatorTest` 新增独占会话后普通回调入口不得接管的测试，并验证会话关闭后允许新接收方绑定。修复后的 KOOM JVM 测试共 10 项通过。
- Pixel_6 等效配置的隔离 Android 15/API 35/arm64 模拟器上，独立 KOOM 默认关闭 Activity 检测；测试销毁页面后直接确认监听器未创建且未受理转储，再通过 64 个测试线程触发原有 `reason_thread_oom` 路径，获得 46,886,093 字节的真实 HPROF 和分析报告。
- 同一隔离模拟器重新运行 KOOM 监听及分析失败测试 6 项、独立 Activity 泄漏分析测试 1 项，均通过；独立 Activity 测试确认实际分析报告包含 `activity_retained` 和目标引用链。
