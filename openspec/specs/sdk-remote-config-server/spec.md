# sdk-remote-config-server Specification

## Purpose

提供应用级 Android SDK 远程配置的持久化版本管理、严格参数校验、Web 控制台读写接口以及面向客户端的带凭据与缓存协商拉取接口，使服务端能够安全统一下发与更新客户端采集和上报参数。

## Requirements

### Requirement: 应用级远程配置读取与默认态
系统 SHALL 为每个应用维护全局唯一一份 SDK 远程配置；当应用尚未保存自定义配置时，管理端与客户端读取接口 MUST 返回版本号为 `0` 且无覆盖字段的默认态响应，不得报错。

#### Scenario: 读取尚未配置过的应用配置
- **WHEN** 已登录且具备应用查看权限的用户请求 `GET /api/v1/apps/{appId}/sdk-config`
- **THEN** 系统返回 HTTP 200，其中 `version` 为 `0`、`customized` 为 `false`，并返回当前生效的完整参数默认值视图及空更新时间

#### Scenario: 读取已保存自定义配置的应用
- **WHEN** 已登录且具备应用查看权限的用户请求已保存配置的 `GET /api/v1/apps/{appId}/sdk-config`
- **THEN** 系统返回 HTTP 200，包含单调递增的正整数 `version`、`customized` 为 `true`、当前保存的配置内容、最后修改时间与最后修改人标识

### Requirement: 管理端配置更新与权限控制
系统 SHALL 允许具备应用编辑权限（Owner 或 Admin）的已登录用户通过 `PUT /api/v1/apps/{appId}/sdk-config` 更新应用级 SDK 配置；每次保存成功 MUST 将 `version` 单调递增 `1` 并记录审计信息。

#### Scenario: 有编辑权限的用户保存合法配置
- **WHEN** 应用 Owner 或 Admin 提交包含合法 Crash、ANR、Jank、FPS、Memory 与 MemoryLeak 参数的配置到 `PUT /api/v1/apps/{appId}/sdk-config`
- **THEN** 系统持久化新配置、将 `version` 加 1，并返回 HTTP 200 与更新后的配置快照

#### Scenario: 只读成员尝试修改配置
- **WHEN** 仅具备只读权限的应用成员调用 `PUT /api/v1/apps/{appId}/sdk-config` 或 `DELETE /api/v1/apps/{appId}/sdk-config`
- **THEN** 系统拒绝写入并返回 HTTP 403，且原有配置与版本号保持不变

#### Scenario: 恢复默认配置
- **WHEN** 具备应用编辑权限的用户调用 `DELETE /api/v1/apps/{appId}/sdk-config` 恢复默认
- **THEN** 系统清空自定义覆盖、递增 `version`（确保客户端下次拉取感知变更并返回空覆盖以回落本地配置），并返回 HTTP 200

### Requirement: 严格参数范围与联动校验
系统在保存 SDK 配置时 MUST 校验全部参数的类型、合法取值范围及跨字段联动约束，拒绝任何未知或越界参数。

#### Scenario: 提交越界数值或非法采样率
- **WHEN** 用户提交 `sampleRate` 不在 `[0.0, 1.0]`、`batchSize` 不在 `[1, 50]`、`heapThreshold` 不在 `[0.5, 0.98]`、KOOM 分析周期超过 `2_147_483_647` 毫秒或时间间隔非正数的配置
- **THEN** 系统拒绝保存并返回 HTTP 400 及明确的字段级错误说明，不修改已保存配置

#### Scenario: 违反 Jank 采样间隔联动约束
- **WHEN** 用户启用 `jank.enableAsyncSampling` 且提交的 `jank.asyncSampleIntervalMillis` 小于 `jank.minSampleIntervalMillis`
- **THEN** 系统拒绝保存并返回 HTTP 400，提示异步采样间隔不得小于最小采样间隔

#### Scenario: 拒绝当前 KOOM 引擎无法应用的 VSS 阈值字段
- **WHEN** 请求体提交 `memoryLeak.vssSizeThreshold`
- **THEN** 系统返回 HTTP 400，当前配置及版本保持不变

#### Scenario: Crash 模块不允许配置采样率
- **WHEN** 请求体在 `crash` 配置段中包含 `sampleRate` 字段或任何未声明字段
- **THEN** 系统拒绝请求并返回 HTTP 400

### Requirement: 客户端凭据鉴权与缓存协商拉取
系统 SHALL 提供 `GET /ingest/v1/sdk-config` 接口供 Android SDK 异步拉取所属应用的最新配置，MUST 校验 `X-App-Key` 与 `X-Package-Name` 匹配，并通过 `ETag` 与 `If-None-Match` 支持 `304 Not Modified`。

#### Scenario: 客户端首次拉取配置成功
- **WHEN** 客户端携带有效的 `X-App-Key` 与匹配该应用的 `X-Package-Name` 请求 `GET /ingest/v1/sdk-config`
- **THEN** 系统返回 HTTP 200、响应头 `ETag: "<version>"` 及 JSON 配置载荷（含 `version`、`customized` 与各模块配置）

#### Scenario: 客户端携带最新版本号命中 304
- **WHEN** 客户端在 `If-None-Match` 请求头中携带与服务端当前 `version` 一致的 ETag
- **THEN** 系统返回 HTTP 304 Not Modified 且响应体为空

#### Scenario: App Key 无效或包名不匹配
- **WHEN** 客户端缺失 `X-App-Key`、提供无效 App Key，或 `X-Package-Name` 与该 App Key 绑定应用包名不一致
- **THEN** 系统返回 HTTP 401（App Key 无效）或 HTTP 403（包名不匹配），不返回任何配置数据
