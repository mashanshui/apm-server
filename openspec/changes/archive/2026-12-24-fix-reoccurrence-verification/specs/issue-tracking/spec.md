# Spec Delta

## ADDED Requirements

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
