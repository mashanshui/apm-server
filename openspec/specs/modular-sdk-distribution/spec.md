# 模块化 SDK 分发规格

## Purpose

规定拆分后的 SDK 如何交付给独立 Android 消费者，确保每个模块的发布依赖、混淆规则、原生库及清单声明能够随产物正确解析。以精简和全量消费者的真实产物验证按需接入成立，避免仅在源码工程内编译成功却无法交付。

## Requirements

### Requirement: 所有生产模块可以通过发布坐标消费

九个生产模块（含新增 ANR）MUST 使用统一版本分别发布 Release AAR、sources JAR、POM 和 Gradle module metadata，并声明正确的编译与运行时依赖。完成迁移后 MUST 不再以旧单体产物作为接入前提。

#### Scenario: 独立工程解析本轮发布

- **WHEN** 独立消费者使用本轮唯一版本从 Maven Local 解析 SDK 各模块
- **THEN** 不依赖源码替换、复合构建或旧 nativelib 产物即可编译；所需直接与传递依赖均可由发布元数据解析

#### Scenario: 使用 SDK 的公开配置类型

- **WHEN** 消费者只声明全量 SDK 坐标并使用其公开配置与功能契约
- **THEN** 编译类路径包含所有公开签名需要的类型，无需补充因错误依赖作用域遗漏的内部模块坐标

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

### Requirement: 模块产物携带自身混淆规则

库产物 MUST 向宿主提供其 JNI、网络序列化和本地队列反射所需的 consumer rules。消费者 MUST 无需为整个 SDK 增加宽泛 keep 规则即可使用 Release 混淆版本。

#### Scenario: 精简和全量混淆后运行

- **WHEN** 独立消费者构建并运行 Release 混淆 APK
- **THEN** 已选功能可初始化和关闭，协议 JSON 字段保持稳定，本地队列可写入和恢复，已选 Native 工具的 JNI 调用可用

### Requirement: 宿主保有应用网络策略控制权

发布 AAR MUST 不通过 application 明文流量属性强制覆盖宿主网络策略；权限和服务声明 MUST 随实际能力进入应用，未选能力 MUST 不新增相关服务。

#### Scenario: 宿主显式配置明文策略

- **WHEN** 宿主显式允许或禁止明文流量并合并 SDK 清单
- **THEN** 宿主配置不会被 SDK 的 application 属性覆盖，示例应用仍通过自身显式配置访问其开发地址

### Requirement: 交付文档区分规划与验证事实

模块接入文档 MUST 说明全量和按需依赖、初始化、关闭责任、发布命令及迁移后的测试入口；验证记录 MUST 分别说明主机、设备和服务端执行情况，不能以历史结果替代本次证据。

#### Scenario: 验证环境缺少设备

- **WHEN** 主机检查通过而本轮没有可用的原生能力测试设备
- **THEN** 文档将设备验证标为未执行，相关任务保持未完成，不声称已通过真机或端到端验收

#### Scenario: 迁移后的文档导航

- **WHEN** 使用者从知识库导航、配置指南和算法指南查阅新模块
- **THEN** 配置指南和算法指南可从知识库新路径访问，导航与源码链接指向迁移后的实际文件，且不再指导依赖旧单体产物或旧文档目录

### Requirement: Crash AAR 完整交付自有原生采集产物
Crash Release AAR MUST 携带自身 JNI 库、dumper、许可证与所需 consumer rules，覆盖 arm64-v8a、armeabi-v7a、x86、x86_64，不把其他功能的 arm64 限制扩散到 Crash 精简消费者。消费者通过发布坐标接入 MUST 不需要外部源码检出、本 SDK 的 CMake/NDK 配置或其他功能模块；文档 MUST 明确宿主原生库解压/打包要求。

产物 MUST 在 API 21 下限及当前目标系统的可执行路径、架构、链接和页大小规则下验证；不得依赖从应用可写目录执行临时复制的 dumper。未满足支持条件时 MUST 按 Native 初始化降级契约处理，不影响 JVM。已有宿主网络策略及其他模块的按需分发约束 MUST 保持。

#### Scenario: 独立 Crash 消费者
- **WHEN** 独立工程从 Maven Local 解析本轮 Crash 产物并构建 Debug/Release APK
- **THEN** 依赖、JNI/dumper 和混淆保留规则完整，不引入 Rhea、KOOM、ShadowHook 或 Native 工具，消费者不配置本 SDK 的原生编译

#### Scenario: 安装后执行
- **WHEN** 受支持系统安装符合文档打包约定的 APK 并触发真实 Native Crash
- **THEN** dumper 可从受控安装目录运行，报告可恢复；不能只凭 APK 内存在文件宣称运行验收通过

#### Scenario: 验证边界
- **WHEN** 某 ABI、最低 API 或真机本轮未运行
- **THEN** 交付资料明确区分产物检查、模拟器运行和真机证据，不用已有 JVM 或历史 xCrash 样例替代

### Requirement: ANR 产物独立交付采集依赖
ANR Release AAR MUST 携带首期 arm64-v8a JNI、来源许可证与 consumer rules，发布元数据 MUST 完整声明自身运行依赖。仅 ANR 消费者不得因 SDK 引入 Matrix、xHook、Rhea、KOOM、Crash、Metrics、Native 工具或网络传输模块，不要求外部源码检出和本 SDK 的 NDK/CMake 配置；minSdk 21 消费者可解析并按平台状态降级。

#### Scenario: ANR 消费者编译基线
- **WHEN** 宿主选择 ANR 或包含 ANR 的全量 SDK
- **THEN** 宿主使用 compileSdk 36 的工程可编译，使用 Kotlin 1.9 的消费者仍可编译，且 targetSdk、minSdk 不因 SDK 强制升级

#### Scenario: 独立 ANR 消费者
- **WHEN** 独立工程从 Maven Local 解析本轮 ANR 坐标并构建 Debug/Release 混淆 APK
- **THEN** 编译、JNI 绑定、报告字段和读取接口完整，依赖图不包含未选择业务能力，不靠宽泛 App keep 规则补救

#### Scenario: 不支持平台加载
- **WHEN** minSdk 21 消费者在低于采集下限或没有 ANR JNI 的 ABI 上运行
- **THEN** 应用仍可启动、读取旧报告并返回不支持状态，不把首期 arm64 采集限制扩散到其他模块

### Requirement: 多原生能力共存的最终产物可核验
全量或 ANR 与其他原生能力组合的最终依赖图及 APK MUST 使用一致且可解释的共享原生库版本，不得以随机保留同名文件掩盖不兼容。新增 ANR 后仅 Crash/仅 Metrics MUST 仍不携带新增 hook 依赖或 ANR SO。产物存在、运行通过和设备覆盖 MUST 分别留证。

#### Scenario: ANR 与 Jank 共存
- **WHEN** 同时选择 ANR、Jank 及 Native 工具并构建运行支持的 arm64 APK
- **THEN** 共享库版本一致、无重复打包错误，ANR 和现有能力均可初始化、工作和关闭

#### Scenario: 既有精简分发回归
- **WHEN** 检查仅 Crash 和仅 Metrics 的依赖、APK 和清单
- **THEN** 不出现由 ANR 新增的类、hook 依赖、SO 或服务声明

#### Scenario: 验证矩阵缺项
- **WHEN** 某系统版本、信号来源或物理设备未执行
- **THEN** 明确记录未验证，相关验收任务保持未完成，不用静态产物或手动信号替代真实系统 ANR 证据
