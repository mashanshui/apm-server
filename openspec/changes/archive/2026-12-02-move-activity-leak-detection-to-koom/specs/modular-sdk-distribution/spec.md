# SDK 分发规格增量

## MODIFIED Requirements

### Requirement: 精简分发不会带入未选能力

仅 Crash 和仅 Metrics 的发布依赖图及应用产物 MUST 不包含由 SDK 引入的 Rhea、KOOM、ShadowHook 或自有 Native 工具。精简接入 MUST 不要求配置本 SDK 的 CMake/NDK 或 arm64 构建限制。独立 Leak 组件和全量 APM SDK MUST 能从发布元数据传递解析 KOOM 及其运行依赖，APM 的公开 API 使用 SDK 自有类型。

#### Scenario: 检查精简消费者

- **WHEN** 分别检查仅 Crash 和仅 Metrics 消费者的编译类路径、运行时类路径、任务图、APK 与合并清单
- **THEN** 均无未选择重型能力的依赖、原生构建任务、SO 或分析服务声明

#### Scenario: 检查包含原生能力的消费者

- **WHEN** 消费者选择 Jank、Leak 或 Native 工具，并构建支持的 arm64 产物
- **THEN** 所选能力所需原生依赖完整，打包后的共享 SO 无重复冲突，现有 JNI 绑定和加载名称有效

#### Scenario: 检查独立 Leak 和全量 SDK 消费者

- **WHEN** 消费者只通过 APM 发布坐标引入独立 Leak 或全量 SDK
- **THEN** APM 传递解析 KOOM，应用通过 APM SDK 自有 API 即可启用 Leak

#### Scenario: 检查含 Leak 的混淆产物

- **WHEN** 含 APM Leak 的应用构建支持平台的混淆 APK
- **THEN** KOOM 的分析服务、所需原生库和混淆规则随发布依赖生效，分析成功的报告可由 APM 内部回调接收
