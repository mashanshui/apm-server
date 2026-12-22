# SDK 模块化拆分说明

[返回导航](README.md)

2026-09-22 起，`nativelib` 不再是 Gradle 生产模块。原单体实现按职责拆分，加入 ANR 后当前共有九个 Android Library。旧目录已删除，配置指南和 FPS 算法说明迁入本知识库。

## 模块边界

| 模块 | 职责 | 主要依赖 |
| --- | --- | --- |
| `performance-core` | 应用元数据、运行身份、匿名设备 ID、共享事件上下文、原子文件、组件生命周期和共享 Looper 监听 | Android、Kotlin |
| `performance-transport` | OkHttp/Retrofit 会话、App-Key 认证、超时和通用网络结果 | `performance-core` |
| `performance-crash` | JVM/Native Crash 配置、原生捕获、事件映射、文件队列和上传 | Core、Transport；自带原生回溯实现 |
| `performance-anr` | Matrix 系统信号采集、私有报告、冻结与可选上传 | Core、Transport、ByteHook、ShadowHook |
| `performance-jank` | Rhea 适配、卡顿事件、ZIP 队列和导出 | Core、Transport、Rhea |
| `performance-metrics` | FPS、PSS/VSS/Java heap、消息工具及指标队列 | Core、Transport |
| `performance-leak` | KOOM 初始化和会话管理、成功 report 队列与上传；检测及分析由 KOOM 实现 | Core、Transport、KOOM |
| `performance-native-tools` | NativeLib、线程/CPU/GC/Hook 工具、CMake 和 `arm64-v8a` JNI | Core、ShadowHook |
| `performance-sdk` | 全量配置、默认初始化、组件编排、共享会话和公开句柄 | 上述业务模块 |

依赖方向保持单向：Core 不依赖业务模块，Transport 不包含业务 DTO/API，Crash、ANR、Jank、Metrics、Leak 和 Native Tools 之间不互相依赖，SDK 只负责组合。SDK 初始化时先创建共享身份和 Transport 会话，再按组件顺序执行准备与启动；关闭时按逆序释放功能并最后关闭 Transport。外部传入的 OkHttp/Retrofit 资源由调用方拥有，SDK 不会误关。

## 接入方式

接入项目建议使用 Kotlin 1.9.25，并检查实际解析的传递依赖未重新引入 Kotlin 2.x。
本地发布更新、构建兼容范围和独立消费者验收见
[Kotlin 降级记录](11-构建测试与本地发布.md#kotlin-兼容与本地依赖)。

发布 group 已统一为 `com.shanshui.nativelib`，主工程和独立消费者需使用同一组新坐标；本次迁移验证见[前缀统一记录](11-构建测试与本地发布.md#命名与发布迁移)。

全量接入使用 `com.shanshui.nativelib:performance-sdk:1.0.0`，示例配置和初始化入口见 [SDK 配置指南](16-SDK配置指南.md) 与 [PerformanceSdk](../../performance-sdk/src/main/java/com/shanshui/performance/PerformanceSdk.kt)。需要精简依赖时可直接使用 `performance-crash`、`performance-metrics`、`performance-jank` 或 `performance-leak`；网络能力通过 `performance-transport` 传入。Native Crash 自带四 ABI 原生库，不要求 `performance-native-tools`；后者只用于独立线程和 Hook 工具。九个模块统一发布 Release AAR、sources JAR、POM 和 Gradle module metadata，版本由 `performance.version` 统一控制，默认 group 为 `com.shanshui.nativelib`。旧 `nativelib.*` 发布属性和单体坐标已移除。

ANR 可独立接入 `performance-anr`；本地采集无需网络配置，上传须单独启用，见 [ANR 接入](../../../docs/client-integration/anr-local-collection.md)。

宿主接入 Native Crash 时需解压原生库，保证 `libapm_crash_dumper.so` 可从安装目录执行；未满足解压和执行条件时 Native 初始化失败。来源与许可证随 Crash AAR 分发，见 [Crash 专题](03-Crash采集与上报.md#native-信号与原始现场)。

在应用模块的 Gradle 依赖中加入：

```kotlin
implementation("com.shanshui.nativelib:performance-sdk:1.0.0")
```

然后在 `Application.onCreate()` 中初始化：

```kotlin
val sdk = PerformanceSdk.initialize(
    application = this,
    appKey = BuildConfig.PERFORMANCE_APP_KEY,
    config = PerformanceConfig(),
)
```

在项目根目录执行 `.\gradlew.bat publishToMavenLocal -Pperformance.version=1.0.0 --no-daemon` 可将全部模块发布到当前用户的 Maven Local；构建与独立消费者验收见[构建测试与本地发布](11-构建测试与本地发布.md)。

## 迁移边界

各 SDK 模块在自身构建及宿主 R8 打包时均完整保留自身类及成员。根构建按每个模块实际字节码生成
精确规则，并通过各 AAR 根目录的 `proguard.txt` 传递；按需只接入单个模块也自动生效。
该策略不依赖聚合层的整包 keep，因此允许示例 App 保持混淆。实现及验证边界见
[App Release 签名构建](11-构建测试与本地发布.md#app-release-签名构建)。

APM 的 `MemoryLeakConfig` 已移除 Activity 重检参数，当前公开的采集与压力监控参数见 [SDK 配置指南](16-SDK配置指南.md#36-memoryleakconfig)，Activity 重检仍由 KOOM 管理。旧 `PerformanceConfig`、`NativeServiceConfig`、全能 `PerformanceComponentFactory` 和旧 `:nativelib` 坐标不再提供兼容转发。请将配置改为 `performance-sdk` 的 `PerformanceConfig`，FPS 配置位于顶层 `fps` 字段；仅接入某项能力时使用对应模块的公开组件和配置。`performance-native-tools` 继续生成 `arm64-v8a` 的 `libnativelib.so`，保留 `NativeLib` 的 JNI 类名、方法名和 `System.loadLibrary("nativelib")` 约定；各 AAR 的 consumer rules 由最终宿主 R8 合并。

## 当前验证范围

原模块化基线包括多模块主机测试、Debug/Release 构建以及 Pixel 4 XL/API 33 上的 9 项 Release 仪器回归和三个独立消费者烟测；当时 Full 消费者关闭 Jank/Leak，不能代替迁移后的引擎验证。历史基线中的旧 `:nativelib` 构建失败见[原记录](../../../openspec/changes/archive/2026-09-23-modularize-performance-sdk/baseline.md)。

迁移验证使用 Maven Local 的独立 APM/KOOM 验证版本。独立 Leak、全量 SDK、仅 Crash 和仅 Metrics 发布坐标消费者的 Release APK、依赖图及清单已核验；Leak 和全量传递解析 KOOM，精简消费者不引入 KOOM。独立 Leak 混淆消费者在 Pixel_6/API 35/arm64 模拟器以受控线程压力完成真实分析和 APM 回调入队。

独立 KOOM 的 Activity 泄漏、APM 示例及隔离 HTTP 服务的验证范围见[设备验证](20-设备验证与采样实验.md#设备与跨端证据入口)。这些本地版本和模拟器结果不证明远程发布、默认 Activity 重检时序、实体设备或生产服务验收。
