# issue-tracking Specification

## Purpose

为应用成员提供按正式问题归组隔离的处理状态跟踪能力，支持在问题详情中维护处理状态、负责人、备注和结构化修复版本锚点，并保留完整的只追加变更历史，为版本对比筛选与修复后再现核验奠定一致的数据契约。

## Requirements

### Requirement: 按正式问题归组隔离跟踪记录

系统 MUST 以 `(appId, module, fingerprintVersion, fingerprint)` 唯一标识一条问题跟踪记录，且首版仅接受正式归组的 JVM Crash（`module=jvm`、`fingerprintVersion=resolved-v1`）与可靠主线程 ANR（`module=anr`、`fingerprintVersion=anr-v1`），其中 `fingerprint` MUST 为 64 位小写十六进制字符串。不同应用或不同模块的相同指纹 MUST 相互隔离，同一正式问题下的多次上报共享同一条跟踪记录。

#### Scenario: 跨上报共享同一状态
- **WHEN** 已授权成员为某正式 JVM Crash 或正式 ANR 问题设置状态、负责人、修复版本和备注，随后查看该问题下的另一条上报或重新加载页面
- **THEN** 页面展示相同的当前处理状态、负责人、修复版本、备注与变更历史

#### Scenario: 跨应用同指纹隔离
- **WHEN** 应用 A 与应用 B 存在相同 `module`、`fingerprintVersion` 和 `fingerprint` 的正式问题，成员修改应用 A 的处理状态
- **THEN** 应用 B 中同指纹问题的处理状态、负责人、修复版本、备注与变更历史保持不变

#### Scenario: 拒绝非正式归组写入
- **WHEN** 调用方对临时归组（`tmp-v1`、`anr-tmp-v1`）、Native 归组（`native-tmp-v1`）、单事件组（`anr-single-v1`）或非法格式指纹提交跟踪读取或写入请求
- **THEN** 服务端返回 `400` 校验错误且不持久化任何记录

### Requirement: 维护处理状态、负责人、备注与修复版本锚点

系统 MUST 支持四种处理状态：`OPEN`（待处理）、`IN_PROGRESS`（处理中）、`RESOLVED`（已解决）与 `IGNORED`（已忽略），未创建记录的正式问题在读取时默认表现为 `OPEN`、无负责人、无备注且无修复版本。状态 MUST 支持在四态间任意流转；在非 `RESOLVED` 状态下也允许填写预计修复版本信息，但解决时间 `resolvedAt` MUST 仅在状态为 `RESOLVED` 时由服务端自动维护，离开 `RESOLVED` 时清空。

#### Scenario: 设置处理中并预填预计修复版本
- **WHEN** 有权限成员将待处理问题更新为 `IN_PROGRESS`，指派应用内活跃可写成员，并填写备注与 `fixedAppVersion`、`fixedVersionCode`
- **THEN** 系统保存状态、负责人、备注与预计修复版本，`resolvedAt` 保持为空

#### Scenario: 标记已解决并记录修复锚点
- **WHEN** 有权限成员将问题更新为 `RESOLVED`，填写 `fixedAppVersion`、`fixedVersionCode` 与可选 `fixedBuildId`
- **THEN** 系统保存状态与修复锚点，并由服务端自动写入 `resolvedAt`

#### Scenario: 标记已解决时不填修复版本码
- **WHEN** 有权限成员将问题更新为 `RESOLVED` 且未填写 `fixedVersionCode` 与 `fixedBuildId`
- **THEN** 系统允许保存状态并写入 `resolvedAt`，`fixedVersionCode` 与 `fixedBuildId` 保持为空

#### Scenario: 从已解决重开
- **WHEN** 有权限成员将处于 `RESOLVED` 的问题更新回 `OPEN` 或 `IN_PROGRESS`
- **THEN** 系统更新当前状态并清空当前记录的 `resolvedAt`，原解决记录保留在变更历史中

### Requirement: 字段校验与修复锚点一致性

系统 MUST 对提交的字段执行严格校验：填了 `fixedBuildId` 时 MUST 同时提供正整数 `fixedVersionCode`；`fixedAppVersion`（≤128 字符）与 `fixedBuildId`（≤256 字符）不得包含控制字符或首尾空白；`fixedVersionCode` 必须为正整数；`note` 去除首尾空白后最长 2000 字符且不得包含非法控制字符，空白按清空处理。负责人 `assigneeUserId` 若非空，MUST 为当前应用内 `ACTIVE` 且具备写权限角色的成员。

#### Scenario: 仅填修复构建标识缺少版本码
- **WHEN** 调用方提交了非空 `fixedBuildId` 但未提供 `fixedVersionCode`（或 `fixedVersionCode <= 0`）
- **THEN** 服务端返回 `400` 校验错误，不修改已有跟踪记录

#### Scenario: 指派跨应用或不可用负责人
- **WHEN** 调用方提交的 `assigneeUserId` 不属于当前应用、`status` 为禁用或角色为 `VIEWER`
- **THEN** 服务端返回 `400` 校验错误且不泄露其他应用成员是否存在

#### Scenario: 清空负责人与备注
- **WHEN** 有权限成员提交 `assigneeUserId = null` 与空白 `note`
- **THEN** 系统将当前负责人和备注清空为 `null` 并记录此次变更

### Requirement: 角色授权与跨应用访问隔离

系统 MUST 基于服务端登录会话与应用成员关系校验全部成员查询与问题跟踪接口。所有应用成员（`OWNER`、`ADMIN`、`DEVELOPER`、`VIEWER`）均可查看应用成员列表、问题当前跟踪状态及变更历史；仅 `OWNER`、`ADMIN`、`DEVELOPER` 可修改跟踪状态。非应用成员访问任何接口 MUST 返回 `404`；`VIEWER` 提交修改请求 MUST 返回 `403`。响应 MUST 禁止缓存。

#### Scenario: 查看应用成员列表
- **WHEN** 应用的任意有效成员请求应用成员列表
- **THEN** 系统返回当前应用内成员列表（含用户标识、显示名称、角色及是否可被指派），不包含其他应用成员，响应头禁止缓存

#### Scenario: Viewer 尝试修改跟踪状态
- **WHEN** 应用 `VIEWER` 绕过前端限制直接提交问题跟踪更新请求
- **THEN** 服务端返回 `403` 且跟踪状态与变更历史保持不变

#### Scenario: 非成员访问其他应用问题跟踪
- **WHEN** 已登录用户请求其无成员关系的应用的成员列表或问题跟踪接口
- **THEN** 服务端返回 `404` 且不泄露目标应用或问题记录是否存在

### Requirement: 乐观锁并发保护、幂等更新与只追加变更审计

系统 MUST 通过递增版本号 `version` 保护并发写入：更新请求须携带 `expectedVersion`，若与服务端当前版本不一致 MUST 返回 `409` 冲突错误。规范化后与当前状态完全一致的重复提交 MUST 幂等返回当前记录，不递增版本号也不追加重复审计。每次实际创建或变更 MUST 在同一事务中追加只读审计记录，包含操作人、操作时间与变更前后快照；读取接口返回有界数量的最新变更记录与总数。

#### Scenario: 并发修改触发冲突
- **WHEN** 两名成员基于相同 `version = 1` 分别提交不同修改，第一名成员成功后第二名成员提交
- **THEN** 第二名成员的请求返回 `409` 冲突错误，第一名成员的更新不被覆盖

#### Scenario: 重复提交相同内容幂等处理
- **WHEN** 有权限成员提交与当前已保存状态、负责人、修复版本和备注完全一致的更新请求
- **THEN** 服务端返回当前记录，不改变 `version` 与 `updatedAt`，也不产生新的审计记录

#### Scenario: 追溯状态与负责人变更历史
- **WHEN** 问题依次经历指派负责人、进入处理中、标记已解决三次有效变更，成员随后查询该问题跟踪状态
- **THEN** 响应按时间倒序返回全部三次变更的操作人、时间及变更前后字段值

### Requirement: Crash 与 ANR 问题详情页集成问题处理面板

Web 控制台 MUST 在 Crash 问题详情页与 ANR 问题详情页展示共享的问题处理面板。对正式归组的 JVM Crash 与可靠主线程 ANR，面板 MUST 展示当前状态、负责人、修复版本锚点、备注及变更历史，允许有写权限角色编辑保存，并支持一键带入当前样本的版本名、版本码与构建标识。对 `VIEWER` 显示只读视图；对临时组、Native 组或单事件组显示不支持跨版本跟踪的明确说明，不发起写入。切换应用、切换问题或会话失效时 MUST 清理旧状态并忽略迟到响应。

#### Scenario: 在详情页编辑并重载保留
- **WHEN** 应用 `DEVELOPER` 打开正式 JVM Crash 或正式 ANR 详情，设置状态为「已解决」、选择负责人、带入修复版本并填写备注后保存，再刷新页面或切换左侧另一条同组上报
- **THEN** 保存成功后立即刷新当前状态与变更历史，重载及切换同组上报后仍展示相同的已保存内容

#### Scenario: 未填修复版本码的界面提示
- **WHEN** 有权限成员在表单中选择「已解决」且未填写修复版本码
- **THEN** 面板显示明确提示说明未填版本码时后续修复核验将保持待核实，仍允许提交保存

#### Scenario: 查看临时组或 Native 崩溃详情
- **WHEN** 成员打开未还原 JVM Crash、Native Crash 或临时/单事件 ANR 详情
- **THEN** 面板明确提示当前归组暂不支持问题跟踪，不展示可编辑表单

#### Scenario: 切换应用或会话失效时清理状态
- **WHEN** 成员在查看或编辑问题处理面板期间切换应用或登录会话失效，此前在途的跟踪请求随后返回
- **THEN** 页面立即清除旧问题状态、未提交表单和成员列表，迟到响应不得覆盖新视图

### Requirement: 基于修复锚点与事件时间构建实时判定修复后再现

系统 MUST 仅对处于 `RESOLVED` 的正式归组问题执行修复核验；`OPEN`、`IN_PROGRESS` 与 `IGNORED` 返回 `NOT_APPLICABLE`。核验 MUST 结合 `fixedVersionCode`、`fixedBuildId`、`resolvedAt` 与同应用内已发布的正式归组事件，按优先级输出 `REOCCURRED`、`NEEDS_VERIFICATION` 或 `NO_REOCCURRENCE`，并严格按应用隔离。旧构建（`versionCode < fixedVersionCode`）延迟补传 MUST 被忽略，不触发提示。

#### Scenario: 旧构建离线补传不触发提示
- **WHEN** 某正式问题在版本 A（`fixedVersionCode = 200`）标为 `RESOLVED`，随后收到 `versionCode = 190` 的离线补传正式事件
- **THEN** 人工处理状态保持 `RESOLVED`，核验结果为 `NO_REOCCURRENCE`，不触发再现或待核实提示

#### Scenario: 更高版本码在解决后再次命中触发再现
- **WHEN** 已解决正式问题（`fixedVersionCode = 200`）在 `resolvedAt` 之后收到版本 B（`versionCode = 210`）的相同正式指纹事件
- **THEN** 核验结果为 `REOCCURRED`，返回命中原因 `HIGHER_VERSION_CODE`、命中次数、受影响设备数及代表命中样本，另一应用的同指纹问题不受影响

#### Scenario: 同版本码指定构建与未指定构建区分
- **WHEN** 已解决正式问题在 `fixedVersionCode = 200` 且指定 `fixedBuildId = b2` 时，收到 `resolvedAt` 之后的 `versionCode = 200` 事件
- **THEN** `buildId = b2` 判定为 `REOCCURRED`（`MATCHED_FIX_BUILD`），不同 `buildId` 判定为 `NEEDS_VERIFICATION`（`DIFFERENT_BUILD_SAME_VERSION_CODE`）；未指定 `fixedBuildId` 时 `resolvedAt` 之后的同版本码事件判定为 `REOCCURRED`（`MATCHED_FIX_VERSION_CODE`），早于 `resolvedAt` 的同版本码事件忽略

#### Scenario: 缺少修复版本码或时间构建证据不足保持待核实
- **WHEN** 已解决正式问题未填写 `fixedVersionCode`，或收到 `versionCode <= 0` 的事件，或收到 `versionCode >= fixedVersionCode` 但 `occurredAt < resolvedAt` 的匹配事件
- **THEN** 核验结果保持 `NEEDS_VERIFICATION` 并返回明确原因及可用代表样本，不宣称未见再现，不自动更改人工处理状态

### Requirement: 问题详情接口返回近 30 天修复核验与降级语义

问题跟踪读写接口（`GET` / `PUT`）MUST 在返回当前跟踪状态的同时附带 `fixVerification`。对处于 `RESOLVED` 的正式问题，详情核验 MUST 覆盖近 30 天内当前应用所有版本的已发布正式事件，并标明核验时间窗及代表样本信息。当分析存储不可用或未启用时，`fixVerification` MUST 显式返回 `UNAVAILABLE` 且不阻塞人工处理状态的读取与保存。

#### Scenario: 详情读取与保存后返回最新修复核验
- **WHEN** 成员打开或刚保存一个处于 `RESOLVED` 的正式问题，近 30 天内更高版本已命中该正式指纹
- **THEN** 响应同时返回人工状态 `RESOLVED` 与 `fixVerification.status = REOCCURRED`、核验窗口和可打开的命中样本身份

#### Scenario: 分析存储不可用时降级展示
- **WHEN** 成员在分析存储暂不可用时查看或更新某正式问题的跟踪状态
- **THEN** 人工处理状态读写仍正常成功，响应中 `fixVerification.status = UNAVAILABLE`，不误报为 `NO_REOCCURRENCE`

### Requirement: 问题详情面板展示再现提示、样本入口与手动确认重开

Web 问题处理面板 MUST 将人工处理状态与修复核验结论分开展示。对 `REOCCURRED` 或 `NEEDS_VERIFICATION`，面板 MUST 展示核验原因、命中统计、核验时间窗及直达命中样本的入口；对有写权限成员 MUST 提供「确认重开」快捷操作，触发显式状态更新为 `OPEN`（保留负责人与备注、清空 `resolvedAt` 并写入变更审计，受乐观锁保护），不自动重开。只读角色仅可查看提示与打开样本。

#### Scenario: 负责人从再现提示打开样本并确认重开
- **WHEN** 有写权限成员打开已解决但 `REOCCURRED` 的正式问题详情，先查看提示信息，随后点击「确认重开」
- **THEN** 面板提供直达命中样本的链接；点击「确认重开」后将状态更新为 `OPEN`、清空 `resolvedAt`、追加审计记录并更新核验为不适用

#### Scenario: 只读成员查看再现提示
- **WHEN** 应用 `VIEWER` 打开已解决但 `REOCCURRED` 或 `NEEDS_VERIFICATION` 的正式问题详情
- **THEN** 面板展示核验状态、原因和命中样本入口，不展示「确认重开」等修改操作
