# build-symbol-upload Specification

## Purpose

为 Android 应用提供构建期符号表自动关联与上传能力，通过独立可发布的 Gradle 插件自动对齐构建标识并上传 R8 mapping 与原生 SO 调试符号包，减少人工操作与构建标识错配风险。

## Requirements

### Requirement: 独立 Gradle 插件接入与配置边界
系统 MUST 提供独立可发布的 Android Gradle 插件，供宿主 Android 应用工程通过构建配置接入。插件 MUST 仅要求配置现有 `appKey`（及可选服务地址与开关），MUST NOT 要求重复提供 `appId`、`packageName` 或额外管理密钥，且 MUST NOT 将 `appKey` 输出至构建日志或异常文本。

#### Scenario: 最小配置接入插件
- **WHEN** 宿主 Android 应用应用该插件并配置合法 `appKey`（及可选 `baseUrl`）
- **THEN** 插件完成变体注册并可从构建变体自动读取 `packageName` 与 `appVersion`，无需额外填写 `appId` 或人工拼接构建标识

#### Scenario: 日志脱敏保护
- **WHEN** 构建上传任务执行成功、发生认证失败或发生网络错误
- **THEN** 构建输出与错误提示仅包含安全状态、错误码和排查指引，不包含完整或部分 `appKey`

### Requirement: 变体默认启用与显式任务挂载
插件 MUST 默认仅对非 Debug 变体启用构建标识注入与符号自动上传，Debug 变体默认关闭以保持日常开发构建与增量缓存不受影响。插件 MUST 为每个启用变体注册独立上传任务，并默认将其自动挂载在对应 APK 与 AAB 打包任务之后；同时 MUST 支持通过插件配置或 Gradle 属性关闭自动上传或显式为指定变体启用。

#### Scenario: Release 打包自动触发上传
- **WHEN** 开发者执行启用变体的 APK 或 AAB 打包任务且未关闭自动上传
- **THEN** 打包产出符号文件后自动执行该变体的符号上传任务

#### Scenario: Debug 构建默认跳过
- **WHEN** 开发者执行默认配置的 Debug 打包任务
- **THEN** 插件既不向 Debug 产物注入随机 `buildId`，也不发起符号表网络上传

#### Scenario: 离线或按需跳过自动上传
- **WHEN** 开发者通过插件开关或 Gradle 属性关闭自动上传并执行 Release 打包
- **THEN** 打包正常完成且跳过上传；后续仍可单独执行该变体的显式上传任务完成补传

### Requirement: 构建标识自动生成与 SDK 运行时对齐
对于启用插件的变体，插件 MUST 生成稳定且符合事件协议长度与字符约束的 `buildId` 并注入最终打包产物，同时在上传该变体 mapping 时使用同一个 `buildId`。Android SDK 在构造共享事件上下文时 MUST 按“显式配置的 `buildId` > 构建注入的 `buildId` > 默认版本回退值”的优先级解析构建标识。

#### Scenario: 同版本两次 Release 构建独立归属
- **WHEN** 同一应用在同一 `versionName` 和 `versionCode` 下执行两次启用插件的 Release 打包，且宿主代码未手动传入 `ServiceConfig.buildId`
- **THEN** 两次打包各自生成并注入不同的 `buildId`，运行时上报事件与自动上传的构建专用 mapping 精确匹配各自构建，互不冲突

#### Scenario: 单独重跑上传任务保持一致
- **WHEN** Release 打包完成后，开发者在不重新编译的前提下单独执行该变体的显式上传任务
- **THEN** 上传任务复用本次构建已生成的同一个 `buildId`，不生成与 APK 内不一致的新标识

#### Scenario: 宿主显式指定构建标识优先
- **WHEN** 宿主应用在 SDK 初始化代码中显式传入非空 `ServiceConfig.buildId`
- **THEN** 运行时事件上报优先使用宿主显式传入的值；若未传入则使用插件注入值，未应用插件时沿用原有默认回退值

### Requirement: 原生符号级别按变体隔离
插件 MUST 仅为已启用且开启原生符号上传的变体提供默认符号级别。宿主在 `defaultConfig`、当前变体所属的任一 `productFlavor` 或 `buildType` 显式设置 `ndk.debugSymbolLevel` 时，插件 MUST 尊重 AGP 合并后的级别。均未配置时，APK 和 AAB 的构建上传 MUST 默认使用 `FULL` 级别的可用符号。插件 MUST NOT 为未启用变体额外开启符号提取或上传。

#### Scenario: 渠道之间独立选择原生符号
- **WHEN** 同一构建类型下，包含带调试信息 SO 的 free、mini、paid 三个渠道分别指定 `NONE`、指定 `SYMBOL_TABLE`、未指定级别，其他层未配置
- **THEN** free 跳过 SO 上传且不复用旧 ZIP，mini 仅上传 `.so.sym`，paid 默认上传 `.so.dbg`，各自补传沿用本次打包结果

#### Scenario: 仅为指定 Debug 渠道启用上传
- **WHEN** 宿主仅通过 `enabledVariants` 追加启用 `paidDebug`，各渠道均未设置原生符号级别且含调试信息
- **THEN** paidDebug 默认上传完整符号，freeDebug 不额外生成完整符号、注入构建标识或上传，非 Debug 变体仍按默认策略启用

#### Scenario: 显式级别与原生上传开关
- **WHEN** 宿主在默认配置、多个渠道维度或构建类型指定级别，或设置 `uploadNativeSymbols=false`
- **THEN** 显式级别按 AGP 原有优先级生效，关闭原生上传时保留宿主配置并跳过 SO 上传，mapping 仍按独立开关处理

### Requirement: 自动探测并上传 mapping 与原生符号包
上传任务 MUST 按变体和上传开关探测本次打包的 R8 `mapping.txt` 与所选级别的 `native-debug-symbols.zip`。允许上传且存在合法 `mapping.txt` 时 MUST 携带 `packageName`、`appVersion` 和非空 `buildId` 上传；允许上传且存在对应的 `native-debug-symbols.zip` 时 MUST 携带 `packageName` 和 `appVersion` 上传（不附带应用 `buildId`）。任一产物在当前变体未生成时 MUST 明确记录跳过日志而不报错。

#### Scenario: 同时存在混淆映射与原生符号包
- **WHEN** 启用混淆与原生调试符号生成的 Release 变体完成打包并触发上传
- **THEN** 插件先后上传 `mapping.txt`（附带 `buildId`）与 `native-debug-symbols.zip`（不附带 `buildId`），并分别输出上传结果摘要

#### Scenario: 纯 Java 或未混淆变体自动跳过缺失产物
- **WHEN** 目标变体仅生成 `mapping.txt` 而无原生符号包，或未开启代码混淆而仅有原生符号包
- **THEN** 插件仅上传实际存在的产物，对缺失产物打印明确跳过日志，不因缺失可选产物判定失败

### Requirement: 受限构建符号上传服务端契约
服务端 MUST 提供基于 `X-App-Key` 认证的无状态构建符号上传接口，分别接收构建专用 mapping 与原生 SO 符号包，并 MUST 校验请求中的 `packageName` 与 `X-App-Key` 绑定包名完全一致。该入口 MUST 复用既有文件格式校验、ELF 校验、同内容幂等、并发与磁盘预算、后台符号化唤醒及冲突保护机制；mapping 构建上传 MUST 要求非空 `buildId` 且禁止写入版本默认 mapping，SO 构建上传 MUST 禁止传入应用 `buildId` 及覆盖确认参数。

#### Scenario: 合法构建上传首次登记与同内容重试
- **WHEN** 插件携带有效 `X-App-Key`、匹配 `packageName`、合法 `appVersion` 及有效符号文件上传，随后使用相同内容重试
- **THEN** 首次创建返回成功并可靠唤醒对应版本的后台符号化任务；同内容重试返回幂等成功且不增加修订号或重复审计

#### Scenario: 包名不匹配或凭据无效
- **WHEN** 构建上传请求携带无效 `X-App-Key`，或 `packageName` 与绑定包名不一致
- **THEN** 服务端在保存文件前拒绝请求，分别返回不可重试的认证失败或包名不匹配错误，不修改任何应用的符号记录

#### Scenario: 冲突与非法越界参数拒绝
- **WHEN** 构建上传携带与已有同身份记录不同内容的 mapping 或 SO 包，或 mapping 省略 `buildId`，或 SO 请求附带 `buildId` 或覆盖确认参数
- **THEN** 服务端明确拒绝请求（内容不同返回 `409` 冲突，参数违规返回 `400`），不发生静默覆盖或部分写入

### Requirement: 构建上传有界重试与默认非阻断降级
插件遇到 `503`（含 `Retry-After` 提示）或瞬时网络传输故障时 MUST 执行有界次数的自动重试，不无限阻塞构建；遇到 `400`/`401`/`403`/`409`/`413`/`422` 等不可重试错误时 MUST 立即停止重试。最终上传失败时，插件 MUST 根据 `failOnError` 配置决定构建结果：`failOnError` 默认为 `false`（输出醒目失败原因与单独重跑任务提示而不中断打包），配置为 `true` 时 MUST 使构建任务失败。

#### Scenario: 服务端暂忙后重试成功
- **WHEN** 上传请求首次收到带 `Retry-After` 的 `503` 响应，随后服务端恢复可用
- **THEN** 插件按有界退避策略自动重试并在重试成功后正常结束任务

#### Scenario: 最终失败默认不阻断打包
- **WHEN** 上传遇到不可重试错误（如 `409` 冲突或认证失败）或重试耗尽，且未修改默认的 `failOnError = false`
- **THEN** 插件打印包含产物类型、错误分类、排查建议和手动重跑命令的醒目告警日志，打包产物仍正常产出

#### Scenario: 显式开启严格模式阻断构建
- **WHEN** 宿主或 CI 将 `failOnError` 设为 `true`，且上传最终失败
- **THEN** 上传任务抛出构建异常并使当前 Gradle 命令以非零退出码结束
