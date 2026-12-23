# Proposal

## Why

开发者已经能够通过 Crash、ANR 问题详情和版本质量对比定位高频或影响扩大的问题，但平台尚无法记录问题的处理状态、负责人、备注和预计/实际修复版本。先落地 F01a（问题处理状态记录与追溯），为团队日常排障建立按正式问题归组隔离的持久化跟踪记录，并为后续 F01b（版本对比集成与未处理筛选）和 F01c（修复后再现核验）提供统一的数据与契约基础。

## What Changes

- 新增后端独立业务模块 `issuetracking`，基于 PostgreSQL 提供正式归组问题的处理状态持久化、乐观锁并发保护与只追加变更审计记录。
- 支持按 `(appId, module, fingerprintVersion, fingerprint)` 隔离管理正式归组的 JVM Crash（`jvm` / `resolved-v1`）与可靠主线程 ANR（`anr` / `anr-v1`）问题；临时归组、Native 归组和单事件组明确拒绝写入并在界面提示边界。
- 支持记录并更新四种处理状态（`OPEN` 待处理、`IN_PROGRESS` 处理中、`RESOLVED` 已解决、`IGNORED` 已忽略）、负责人（限定为当前应用内活跃可写成员）、备注（最长 2000 字符）及结构化修复版本锚点（`fixedAppVersion`、`fixedVersionCode`、`fixedBuildId`，并在 `RESOLVED` 状态由服务端自动维护 `resolvedAt`），为 F01c 预留先后顺序与构建判定依据。
- 在 `identity` 模块新增应用成员列表查询接口（`GET /api/v1/apps/{appId}/members`）及统一的写权限检查方法（`OWNER / ADMIN / DEVELOPER` 可修改、`VIEWER` 只读、非成员返回 `404`）。
- 在前端 Crash 问题详情页与 ANR 问题详情页嵌入共享的问题处理面板，支持查看/编辑处理状态、负责人、修复版本和备注，一键带入当前样本的版本信息，以及查看有界变更历史；同一正式问题下切换不同上报共享同一条处理记录。

## Capabilities

### New Capabilities
- `issue-tracking`: 面向正式归组 JVM Crash 与 ANR 问题的处理状态跟踪、负责人指派、结构化修复版本记录、权限隔离与变更审计追溯，以及问题详情页交互。

### Modified Capabilities
<!-- 本次不修改既有规格需求；版本对比页集成与修复后再现核验将在后续 F01b / F01c 变更中扩展 `issue-tracking` 与 `version-quality-comparison`。 -->

## Impact

- **后端**：
  - 新增 Flyway 迁移 `V25__issue_tracking.sql`（`issue_tracking` 与 `issue_tracking_audit` 表，包含 F01b 筛选所需的 `(app_id, status, module)` 索引）。
  - 新增 `com.shanshui.apmserver.issuetracking` 模块（`api` 与 `internal`），更新 `ArchitectureBaselineTests` 模块依赖白名单（仅依赖 `identity` 与 `platform`）。
  - 扩展 `identity` 模块：`AppAccessControl` 新增问题管理写权限检查方法；新增 `GET /api/v1/apps/{appId}/members` 及跨模块成员查询公开接口。
  - 新增 Web API：`GET` / `PUT /api/v1/apps/{appId}/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking`。
- **前端**：
  - 新增问题跟踪类型、API 客户端（`issueTrackingApi.ts`）与共享组件（`IssueTrackingPanel.vue`）。
  - 在 `CrashEventDetailView.vue` 与 `AnrEventDetailView.vue` 集成问题处理面板，并同步应用/事件切换与会话失效时的状态清理。
- **范围边界（明确不在本次变更内）**：
  - 不修改 Crash/ANR 问题列表页与版本对比页（留待 F01b）。
  - 不实现修复后再现自动检测与重开提示（留待 F01c，本次仅固定数据锚点字段）。
  - 不改变 ClickHouse 事件表、上报协议或 Android SDK。
