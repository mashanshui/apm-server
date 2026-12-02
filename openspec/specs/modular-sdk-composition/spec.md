# 模块化 SDK 组合规格

## Purpose

规定性能 SDK 全量接入与按需接入的行为边界，使消费者可以独立选择 Crash、指标、Jank 或泄漏能力，并获得一致的运行身份、生命周期与上传行为。通过可验证的缺省、失败和关闭场景，防止模块拆分引入隐式依赖或资源泄漏。

## Requirements

### Requirement: 消费者能够显式选择监控能力

SDK MUST 提供全量默认接入与显式组件装配两种方式；精简接入 MUST 不依赖全量聚合入口。运行时禁用功能 MUST 与构建时不引入功能分别定义。

#### Scenario: 仅接入 Crash

- **WHEN** 消费者只声明基础设施和 Crash 产物并注册 Crash 能力
- **THEN** 消费者能够编译、初始化和关闭 Crash，且不需要 Rhea、KOOM、ShadowHook 或自有 Native 工具的类与原生产物

#### Scenario: 仅接入指标

- **WHEN** 消费者只声明基础设施和 Metrics 产物并配置 FPS 或内存采样
- **THEN** 指标采集能够按配置启动，不要求引入 Crash、Jank、Leak、Native 工具或全量聚合产物

#### Scenario: 使用全量默认入口

- **WHEN** 消费者引入全量 SDK 并以应用实例和 App Key 初始化
- **THEN** 系统按各功能默认配置进行装配，启用 Leak 时由 SDK 接入 KOOM 检测和报告上传，独立 Looper 监听、线程池、绑核与 GC 工具不会被隐式启动

### Requirement: 公共监控接口不泄漏采集引擎类型

SDK MUST 为初始化状态、Jank 事件、导出返回值和回调提供自身契约，消费者通过这些监控接口 MUST 不需要导入 Rhea 或 KOOM 类型。

#### Scenario: 消费者使用 Jank 导出

- **WHEN** 消费者使用 SDK 自有事件和回调调用 Jank 导出操作
- **THEN** 事件元数据被完整传递到采集引擎，导出状态和回调被映射为 SDK 自有类型

#### Scenario: 当前设备不支持 Jank

- **WHEN** 采集引擎因设备或进程条件不能启动 Jank
- **THEN** SDK 返回可区分的不支持或非主进程状态，其他符合启动条件的监控功能继续工作

### Requirement: 按需和全量接入共享身份语义

同一进程运行时的各功能 MUST 使用一致的匿名设备 ID、sessionId、processId 和共享应用元数据；身份获取 MUST 不要求启用 Crash。主进程和子进程的身份关系 MUST 保持现有服务端契约。

#### Scenario: 精简指标与全量监控使用同一身份来源

- **WHEN** 分别以精简和全量方式启动监控并读取各自同一进程内的事件
- **THEN** 每次运行内所有已启用功能共享该进程身份，设备 ID 使用既有持久化来源，Metrics 的设备 ID 不因未配置 Crash 而缺失

#### Scenario: 不同进程分别启动

- **WHEN** 主进程和子进程分别构造监控上下文
- **THEN** 主进程 sessionId 与 processId 复用同一进程实例 UUID，子进程按现有契约独立生成自身身份，不复用主进程的 processId

### Requirement: 初始化和资源释放具备明确所有权

SDK MUST 在启动前校验配置和重复功能；相同初始化请求 MUST 复用已有实例，不同配置或组件集合 MUST 报告冲突。初始化失败 MUST 清理本次已创建资源，关闭 MUST 幂等且不释放宿主或其他实例拥有的资源。

#### Scenario: 重复和冲突初始化

- **WHEN** 消费者对已初始化运行时再次提交相同配置与组件集合，或提交不同集合
- **THEN** 相同请求返回已有实例且不重复创建监听和线程；不同请求报告明确冲突且保持原实例可用

#### Scenario: 注册重复功能

- **WHEN** 同一次装配包含两个相同功能标识的组件
- **THEN** SDK 在启动任何组件之前拒绝该请求

#### Scenario: 后续组件启动失败

- **WHEN** 已有组件成功启动而后续组件在部分初始化后抛出异常
- **THEN** 失败组件清理自己的部分资源，已成功组件按逆序关闭，SDK 自建共享传输资源最后关闭，错误保留失败阶段信息

#### Scenario: 多次关闭并存在外部资源

- **WHEN** 运行时借用了外部资源或已存在的采集会话，并被连续关闭多次
- **THEN** 本次拥有的组件和共享资源最多释放一次，借用资源和外部会话不被关闭

### Requirement: 泄漏分析进程可以独立完成必要准备

已注册 Leak 能力的 APM SDK MUST 在分析子进程通过 KOOM 完成必要的公共配置。分析子进程 MUST 不重复启动主进程采样与 Activity 检测，也不创建 APM Leak 上传队列。未注册 Leak 的运行时 MUST 不加载 KOOM。

#### Scenario: 分析进程启动应用

- **WHEN** 全量或含 Leak 的 APM 接入方式进入 KOOM 分析子进程
- **THEN** 分析服务所需公共配置已就绪，即使 Leak 关闭也不会因缺少公共配置而失败，且不重复注册主进程检测器或创建上传队列

#### Scenario: 精简消费者启动

- **WHEN** 仅 Crash 或仅 Metrics 消费者初始化
- **THEN** 系统不会触发 KOOM 类加载、分析进程准备或泄漏回调注册

### Requirement: 拆分保持采集上传的可观察行为

各功能 MUST 保持现有默认采集口径、事件字段、认证头、端点、逻辑请求格式、持久化恢复、响应分类与重试删除语义。APM 的 Leak 开关 MUST 控制本次 KOOM 装配，Activity 重检参数由 KOOM 管理。SDK MUST 在内存泄漏 multipart 中仅上传 `metadata` 和 `report` 两个 JSON part。全量与按需接入的 SDK 自建网络会话 MUST 按事件批次传输契约，对 JSON 批次统一使用 gzip 内容编码，该编码 MUST 不改变逻辑 JSON 或扩展至 Jank ZIP、内存泄漏 multipart。模块化 MUST 不引入功能之间的自动启停关系。

#### Scenario: 恢复待上传数据

- **WHEN** 同一版本消费者重启且存在未确认上传的 Crash、Jank、FPS、Memory 或 Leak 队列项，或升级时存在迁移前已经持久化的 Leak 队列项
- **THEN** 对应功能按既有规则恢复和重试，确认前不因模块迁移改变的删除规则丢失数据

#### Scenario: 按各链路处理服务端结果

- **WHEN** 服务端分别返回成功、可重试、永久失败或无效业务响应
- **THEN** 对应功能维持原有分类和队列处理结果，不用一套统一判定覆盖各链路的差异

#### Scenario: 泄漏检测与消息历史配置

- **WHEN** KOOM 的 Activity 路径满足堆转储条件，或消费者使用默认 Looper 配置
- **THEN** KOOM 在生命周期/UI 线程之外触发堆转储，报告成功交付后 APM 仅排队上传报告 JSON 及元数据；Looper 历史及密集记录仍默认关闭、显式开启

#### Scenario: 全量与按需接入共享 gzip 行为

- **WHEN** 消费者使用全量、仅 Crash 或仅 Metrics 接入，并通过 SDK 自建网络会话发送 JSON 批次
- **THEN** 各组合均使用同一 gzip 传输契约，不要求引入未选择的业务模块，也不改变原始事件、认证、响应或持久化规则

### Requirement: Native 采集归 Crash 模块独立管理
Crash 能力 MUST 提供 nativeEnabled 开关，默认 true，并受现有 enabled 总开关约束。nativeEnabled=false MUST 保留 JVM 采集及已存在 Native 记录恢复；enabled=false MUST 不注册本次 Crash handler。Native 不支持或初始化失败 MUST 明确记录安全原因并保持 JVM 功能和其他模块可用。

Native 监控 MUST 只依赖 Crash 自有产物和既有基础设施，不得要求引入 Jank、Leak、Native 工具或其重型引擎，不得因本功能启动额外的 Java/ANR handler。

#### Scenario: 默认 Crash 接入
- **WHEN** 在受支持设备使用默认 Crash 配置初始化
- **THEN** JVM 与 Native 监控均启用，不隐式启用其他监控能力

#### Scenario: 关闭 Native 后补传
- **WHEN** nativeEnabled=false 且存在之前保存的 Native 报告
- **THEN** 不注册 Native 信号处理器，JVM 与旧 Native 报告恢复上传继续可用

#### Scenario: 初始化降级
- **WHEN** Native 产物不可加载或系统条件不支持
- **THEN** 应用和 JVM 监控继续运行，安全日志可区分失败原因，不宣称 Native 已启动

### Requirement: Native 初始化和关闭不覆盖其他持有者
重复初始化 MUST 不重复注册 handler、创建 dumper 资源或生成多个上传器。初始化中途失败 MUST 回收本次资源；关闭 MUST 幂等，只释放自己持有的资源和信号处理权，不覆盖后来安装的第三方 handler。重新初始化 MUST 不破坏已有队列及原事件身份。

#### Scenario: 重复初始化和关闭
- **WHEN** 同配置重复初始化后连续关闭两次
- **THEN** 最多保留一套活动采集资源，资源仅释放一次，旧队列不删除

#### Scenario: 第三方后来注册
- **WHEN** SDK 启动后另一组件注册了信号处理器，再关闭 SDK
- **THEN** 不把后来注册的处理器覆盖回 SDK 之前的版本

### Requirement: ANR 可独立装配且不依赖网络凭据

SDK MUST 支持仅 ANR 和全量显式启用 ANR 两种方式。本地采集无需 App Key、服务地址、传输会话或其他业务模块。全量默认 ANR 关闭，仅 Crash 或仅 Metrics 不得因该能力新增原生 hook 依赖或启动 ANR。公开接口 MUST 使用 SDK 自有类型。ANR 上传 MUST 独立显式启用，并使用有效配置的传输会话。

#### Scenario: 无网络的独立 ANR 接入

- **WHEN** 宿主只选择基础设施和 ANR 并提供共享上下文
- **THEN** 可以初始化、采集、读取报告和关闭，无需构造网络配置或引入 Crash/Jank/Leak/Metrics/Native 工具

#### Scenario: 全量默认与显式启用

- **WHEN** 分别使用全量默认配置和显式开启 ANR 的配置
- **THEN** 前者不安装 ANR handler 或启动其监控线程，后者按平台状态启动，其他功能原有默认行为保持

#### Scenario: 既有精简接入

- **WHEN** 消费者仅选择 Crash 或 Metrics
- **THEN** 不因 ANR 新增 hook 框架、ANR 类与原生产物，且不会注册 ANR 信号监听

#### Scenario: 仅接入 ANR 并上传

- **WHEN** 宿主独立装配 ANR 并显式启用上传，提供可用的 ANR 传输配置
- **THEN** ANR 可采集、恢复和上传，无需启用或引入 Crash 等其他业务能力

#### Scenario: 全量刷新与传输所有权

- **WHEN** 全量入口启用了 ANR 上传，调用共享刷新并随后关闭 SDK
- **THEN** ANR 参与共享刷新，组件只释放自己持有的资源。借用的网络会话仍归原持有者，独立采集和已保存报告可按原生命周期处理

#### Scenario: 临时不可上传或目标配置变更

- **WHEN** 网络不可用、配置未就绪，或重启后使用了不同服务地址或应用凭据
- **THEN** 采集可独立运行，原目标的待上传事件保留原身份，不发送到新目标

### Requirement: ANR 共享身份且独立拥有生命周期
同次运行的 ANR MUST 复用公共设备标识、sessionId、processId 与应用元数据，不要求启用 Crash。相同配置重复初始化 MUST 复用，不同配置须报告冲突。ANR 失败 MUST 明确降级，其他功能继续；全量关闭 MUST 按 Matrix 原有语义关闭自身 ANR 资源并保留报告，不终止外部持有资源。原实现无法保证的重新启动或信号所有权不得伪称成功。

#### Scenario: 共同身份与恢复
- **WHEN** ANR 与其他组件共同运行并在下次启动读取旧报告
- **THEN** 当前运行的组件身份一致，旧报告仍保留原运行身份，不被新上下文覆盖

#### Scenario: ANR 启动失败
- **WHEN** ANR 原生库加载或 hook 安装失败
- **THEN** ANR 返回失败或局部降级状态，按原实现处理已有资源，已启用的 Crash、Jank 和指标保持可用

#### Scenario: 重复初始化与全量关闭
- **WHEN** 重复提交相同或冲突 ANR 配置，随后关闭全量运行时
- **THEN** 相同请求不重复安装，冲突请求不改变活动会话；关闭按 Matrix 原有逻辑执行，报告保留可读，并如实反映重复启停的实际状态

#### Scenario: 借用外部组件
- **WHEN** 全量入口借用了外部已启动的采集资源
- **THEN** SDK 不销毁借用的外部组件；Matrix 原有信号处理器恢复行为按实际结果记录

### Requirement: APM 装配 KOOM 并接收已分析成功的内存泄漏报告

全量和独立 Leak 组件 MUST 在 SDK 内部初始化 KOOM、注册分析结果回调并管理本次拥有的监控和回调绑定。检测和分析 MUST 由 KOOM 执行。APM MUST 在收到分析成功的完整 JSON 后补齐共享运行身份并持久化入队。

#### Scenario: 独立 Leak 或全量接入

- **WHEN** 应用通过全量或独立入口启用 Leak，且位于受支持的主进程
- **THEN** APM 初始化 KOOM 并注册回调，使用 APM 运行时共享的事件身份将成功报告原样入队并异步上传

#### Scenario: 禁用或分析未成功

- **WHEN** Leak 禁用，或已启动的 KOOM 堆分析返回失败
- **THEN** 禁用时不启动检测或注册成功回调，分析失败时无成功报告进入 APM 上传队列

#### Scenario: 关闭和重新初始化

- **WHEN** APM 关闭或回滚后重新初始化，而此前的分析结果随后返回
- **THEN** APM 只释放自己拥有的 KOOM 监控和回调绑定以及上传资源，旧结果不会进入新会话，已入队报告仍可恢复
