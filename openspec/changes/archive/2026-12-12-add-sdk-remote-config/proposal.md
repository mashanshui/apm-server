# Proposal

## Why

当前 Android APM SDK 的全部采集开关、采样间隔、上报节奏以及 KOOM 内存泄漏检测阈值均在宿主应用发版时写死（部分 KOOM 阈值甚至硬编码在模块内部），线上出现设备兼容性问题、客户端功耗异常或服务端写入洪峰时，无法不发版远程熔断、调频或按比例灰度放量。需要建立端到端的应用级 SDK 远程配置能力，让研发与运维可以在控制台安全地查看、理解并下发客户端运行参数。

## What Changes

- **服务端（Backend + PostgreSQL）**：
  - 新增应用级 SDK 远程配置持久化表（每个应用全局维护一份版本化配置快照），支持查看、校验保存、恢复默认，以及面向 Android 客户端的只读拉取接口。
  - 管理端接口复用现有 Session、CSRF 与应用成员权限（查看需 `requireView`，修改与恢复默认需 `requireEdit`）；客户端拉取接口走 `/ingest/v1/sdk-config`，复用 `X-App-Key` 与 `X-Package-Name` 校验，并支持 `ETag` / `If-None-Match` 返回 `304 Not Modified`。
- **客户端（Android SDK）**：
  - 将 KOOM 实际使用的 7 项监控参数与 `enableHprofDumpAnalysis` 暴露到 `MemoryLeakConfig`，保留 APM 原有默认行为。
  - 为 `ANR`、`Jank`、`FPS`、`Memory`、`MemoryLeak` 模块引入基于持久化 `anonymousDeviceId` 的确定性设备采样率（`sampleRate`，`0.0..1.0`）；`Crash` 模块不引入采样率，仅支持开关与上报节奏配置。
  - 在全量 SDK 初始化流程中支持读取本地原子缓存的远程配置、与宿主传入的本地 `PerformanceConfig` 合并（优先级：远程配置 > 宿主本地配置 > SDK 默认值）后零阻塞初始化；初始化后在后台异步拉取最新配置，经全字段范围校验后原子落盘，缓存按服务地址和 App Key 隔离，**下次冷启动生效**。同时在 `ServiceConfig` 提供本地 `remoteConfigEnabled` 开关用于开发/调试隔离。
- **Web 控制台（Frontend）**：
  - 在应用工作区侧栏新增「SDK 配置」页面，按模块（Crash、ANR、Jank、FPS、内存峰值、内存泄漏 KOOM）分组编辑开关、采样率与参数，展示当前版本号与最后更新时间，支持保存发布与恢复默认。
  - 为有编辑权限的用户提供「测试配置」按钮，一键用高频测试预设替换当前表单的全部参数。填入后可继续编辑，点击「保存并发布」才下发给当前应用的客户端。
  - 为页面中每个配置项标签旁提供问号（`?`）图标按钮，点击弹出悬浮框展示该参数的**作用说明**、**建议取值范围**、允许范围及默认值，降低误配风险。

## Capabilities

### New Capabilities

- `sdk-remote-config-server`: 应用级 SDK 远程配置的 PostgreSQL 版本化存储、严格参数范围与联动校验、管理端读取/更新/恢复默认 HTTP API，以及支持 `X-App-Key`、`X-Package-Name` 与 `ETag`/`304` 协商的客户端拉取 API。
- `android-sdk-remote-config`: Android SDK 的 KOOM 阈值配置化、五模块确定性设备采样、远程配置本地原子缓存与合并优先级、后台异步拉取校验及下次冷启动生效机制。
- `sdk-remote-config-frontend`: Web 控制台应用工作区的 SDK 配置页面，包含模块分组表单、权限只读/可编辑态、填入测试配置、保存发布与恢复默认，以及点击问号图标弹出悬浮框展示参数作用与建议取值范围的交互能力。

### Modified Capabilities

- *(无既有 capability 的外部行为契约变更；现有事件上报协议与既有 SDK 默认行为在未配置远程参数时保持完全兼容。)*

## Impact

- **后端 (`backend/`)**：
  - 新增 Flyway 迁移 `V23__app_sdk_config.sql`（PostgreSQL `app_sdk_config` 表）。
  - 新增业务模块 `com.shanshui.apmserver.sdkconfig`（`api` / `internal`），在 `ArchitectureBaselineTests` 中注册模块依赖白名单（仅依赖 `identity` 与 `platform`）。
  - 确认 `SecurityConfig` 对 `/ingest/v1/sdk-config` 放行并由控制器执行 `AppKeyAuthentication` 与包名校验。
- **Android SDK (`android/`)**：
  - 改动 `performance-leak`（`MemoryLeakConfig` 与 `OOMMonitorInitTask`）、`performance-anr`、`performance-jank`、`performance-metrics`（新增 `sampleRate` 支持）、`performance-sdk`（`ServiceConfig`、`PerformanceSdk`、远程配置拉取/校验/缓存/合并与确定性采样器）。
  - 复用 `performance-core` 的 `PerformanceEventContext.anonymousDeviceId` 与 `AtomicFileWriter`，以及 `performance-transport` 的 `TransportSession`。
- **前端 (`frontend/`)**：
  - 新增路由 `/apps/:appId/sdk-config`、侧栏导航入口（`AppLayout.vue`）、API 客户端模块、集中式参数元数据定义、可复用问号悬浮框组件（`HelpPopover.vue`）及 `SdkConfigView.vue` 页面与单测。
