# Proposal

## Why

F01a 已打通 Crash 与 ANR 详情页的问题处理状态记录，但在版本质量对比页中，开发者仍看不到每个回归或新增问题是否已有人跟进、处于什么处理状态，也无法快速筛出尚未处理的问题；同时从版本对比进入同组详情处理完后再返回时，会丢失原版本、时间窗、筛选条件与页码。本次实施 F01b（从版本对比进入处理），把版本质量对比与问题跟踪闭环打通，并为后续 F01c（修复后再现提示）铺平界面与查询通道。

## What Changes

- 在 `issuetracking.api` 暴露只读跨模块端口，支持按 `(appId, keys)` 批量读取当前页正式问题的处理状态、负责人与修复版本摘要，以及按 `(appId, module, statuses)` 有界读取满足筛选条件的正式问题键集合（带硬上限保护）。
- 在 `platform.api.ClickHouseHttpClient` 增加带外部临时表（`multipart/form-data`）的有界查询能力，使版本对比可在 ClickHouse 数据库侧完成跨库处理状态过滤、分类计数联动、全局排序与分页，避免受 `max_query_size` 限制或在 Java 内存中进行全量筛选。
- 扩展 `GET /api/v1/apps/{appId}/versions/compare/issues`：
  - 新增可选参数 `trackingStatus`（默认 `all`，支持 `unhandled`、`OPEN`、`IN_PROGRESS`、`RESOLVED`、`IGNORED`）；在统计分类计算完成后应用过滤，保证分类口径不漂移，且分类计数 `counts` 随处理状态筛选联动；不可跨版本问题（`uncomparable`）不纳入非 `all` 筛选结果，也不关联任何跨版本处理记录。
  - 仅对当前页（最多 20 条）正式问题批量附加 `tracking`（含 `trackable`、`tracked`、`status`、`assignee`、`fixedAppVersion`、`fixedVersionCode`、`fixedBuildId`、`resolvedAt`、`updatedAt`），不可比问题固定返回 `trackable: false`。
- 在前端 `VersionAnalysisView.vue` 主行直接展示每个问题的处理状态、负责人、修复版本（若有）以及「进入处理 / 同组详情」入口（不可比问题标明「不可跨版本跟踪」并保留「查看样本」入口），并新增处理状态筛选控件（默认「全部」，一键切换「未处理」或单态）。
- 在前端新增基于白名单前缀参数的「版本分析返回上下文」机制：从版本对比跳转 Crash / ANR 详情或样本时携带安全返回参数，详情页切换同组上报、编辑状态、调整筛选或刷新后仍可点击「返回版本分析」无损恢复版本、时间窗、模块/分类/处理状态筛选、排序和页码并刷新最新处理状态；切换应用时自动清除。

## Capabilities

### New Capabilities
<!-- 本次不引入新能力，直接扩展版本质量对比与问题复核能力。 -->

### Modified Capabilities
- `version-quality-comparison`: 在版本对比问题列表中展示正式问题的处理状态与负责人，支持按处理状态（含未处理）筛选且联动分类计数，确保不可跨版本事件不关联处理记录仍可查看样本，并在从版本对比进入同组详情或样本后支持返回恢复原版本、时间窗、筛选、排序与页码。

## Impact

- **后端**：
  - `issuetracking`：在 `api` 包新增批量摘要查询与按状态拉取键集合接口，复用 `V25` 已有索引 `issue_tracking_app_status_module_idx`，不新增数据库迁移。
  - `platform`：`ClickHouseHttpClient` 新增带外部临时表（`multipart/form-data`）的有界查询方法。
  - `health`：`VersionComparison` 与 `VersionIssues`、`version-issues.sql` 接入 `trackingStatus` 筛选、外部表过滤、当前页批量补齐 `tracking`；更新 `ArchitectureBaselineTests` 允许 `health` 依赖 `issuetracking`。
- **前端**：
  - 新增白名单版本分析返回上下文工具（如 `frontend/src/utils/versionReturn.ts`）。
  - 更新 `frontend/src/views/versionAnalysis.ts`、`VersionAnalysisView.vue`、`CrashEventDetailView.vue`、`AnrEventDetailView.vue` 及对应测试。
- **范围边界（明确不在本次变更内）**：
  - 不在版本对比页内提供行内状态编辑（进入同组详情页统一编辑）。
  - 不新增按负责人筛选（留待后续需求扩展）。
  - 不实现修复后再现自动判定与重开提示（留待 F01c）。
  - 不修改 Crash/ANR 问题列表页、ClickHouse 表结构或 Android SDK。
