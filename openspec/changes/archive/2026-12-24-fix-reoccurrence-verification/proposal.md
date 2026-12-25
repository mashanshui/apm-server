# Proposal

## Why

F01a 与 F01b 已打通问题处理状态记录与版本对比集成，但当开发者将某个正式问题标为「已解决」并记录修复版本后，平台仍无法自动识别新版本是否再次命中相同正式指纹，也无法把旧版本离线延迟补传与真正的修复后再现区分开来。本次实施 F01c（提示修复后再现），在问题详情与版本对比两个入口基于修复锚点实时核验再现证据，并交由负责人手动确认是否重开，补齐 F01 问题跟踪与修复验证闭环，同时为 F02 总览关注列表提供可复用的再现筛选能力。

## What Changes

- 在 `issuetracking` 模块建立统一的修复后再现实时核验规则与 ClickHouse 聚合查询能力：仅针对 `status = RESOLVED` 的正式归组问题，结合 PostgreSQL 修复锚点（`fixedVersionCode`、`fixedBuildId`、`resolvedAt`）与 ClickHouse 已发布正式事件，按明确优先级区分 `REOCCURRED`（明确再现）、`NEEDS_VERIFICATION`（证据不足待核实）与 `NO_REOCCURRENCE`（核验窗口内未见再现），旧构建（`versionCode < fixedVersionCode`）离线延迟补传始终忽略。
- 扩展问题详情跟踪接口（`GET` / `PUT /api/v1/apps/{appId}/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking`）：在 PostgreSQL 事务完成后，对处于 `RESOLVED` 的问题在近 30 天全应用正式事件范围内实时返回 `fixVerification`（含状态、原因、命中事件/设备数、忽略旧构建数、核验窗口及代表命中样本）；ClickHouse 不可用时返回 `UNAVAILABLE`，不阻塞人工状态读写。
- 扩展版本对比问题接口（`GET /api/v1/apps/{appId}/versions/compare/issues`）：
  - 在 `trackingStatus` 中新增 `reoccurred`（修复后再现）与 `needs_verification`（修复待核实），保持 `unhandled` 仍严格为 `OPEN + IN_PROGRESS`。
  - 通过 ClickHouse 外部临时表 `_resolved_anchors` 在数据库侧、且在统计分类完成之后完成目标版本窗口内的再现过滤、分类计数联动、全局排序与分页；在 `all` / `RESOLVED` 模式下为当前页（≤ 20 条）处于 `RESOLVED` 的正式问题补齐目标窗口内的 `fixVerification`。
- 更新前端问题处理面板（`IssueTrackingPanel.vue`）与版本分析页（`VersionAnalysisView.vue`）：
  - 详情页将人工状态与修复核验结论分开展示，命中再现或待核实证据时提供直达命中样本入口，并为有写权限角色提供「确认重开（转为待处理）」快捷按钮（复用现有 `PUT /tracking` 与乐观锁审计）。
  - 版本分析页将统计分类、人工状态与修复核验提示三者分开展示，支持按「修复后再现」「修复待核实」筛选，点击命中样本可跳转详情并保留 F01b 白名单返回上下文。

## Capabilities

### New Capabilities
<!-- 本次不新增独立能力，直接扩展已有的问题跟踪与版本质量对比规格。 -->

### Modified Capabilities
- `issue-tracking`: 为处于 `RESOLVED` 的正式问题增加基于修复锚点与事件发生时间/构建的实时修复核验规则、详情接口 `fixVerification` 返回与降级语义，以及详情面板的再现/待核实提示、命中样本跳转与手动确认重开交互。
- `version-quality-comparison`: 在版本对比结果中基于目标版本窗口展示已解决正式问题的修复核验提示（与统计分类、人工状态分开展示），新增 `reoccurred` 与 `needs_verification` 筛选且联动分类计数，并支持从再现提示直达命中样本并无损返回。

## Impact

- **后端**：
  - `issuetracking`：新增修复核验模型、统一判定规则与单问题/小批量 ClickHouse 聚合查询适配器；`IssueTrackingReadPort` 扩展按应用读取已解决修复锚点集合（受 `MAX_KEYS = 20_000` 上限约束）及按目标窗口批量核验方法；不新增数据库迁移。
  - `health`：`version-issues.sql`、`VersionIssues.java`、`VersionComparison.java` 接入 `_resolved_anchors` 外部表、`reoccurred` / `needs_verification` 筛选、并发锚点漂移校验及当前页 `fixVerification` 补齐。
- **前端**：
  - 更新 `frontend/src/types/issueTracking.ts`、`IssueTrackingPanel.vue`、`CrashEventDetailView.vue`、`AnrEventDetailView.vue`、`versionAnalysis.ts`、`VersionAnalysisView.vue` 及对应 Vitest 测试。
- **范围边界（明确不在本次变更内）**：
  - 不自动改写人工处理状态（首版始终由负责人确认重开）。
  - 不新增告警通知或应用总览关注列表（留待 F02）。
  - 不修改 PostgreSQL / ClickHouse 表结构、上报协议或 Android SDK。
