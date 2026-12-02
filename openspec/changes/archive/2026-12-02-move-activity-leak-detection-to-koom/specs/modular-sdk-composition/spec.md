# SDK 组合规格增量

## ADDED Requirements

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

## MODIFIED Requirements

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
