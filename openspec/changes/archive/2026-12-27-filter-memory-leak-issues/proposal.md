# 变更提案：内存泄漏问题仅保留 Activity Leak 与 Fragment Leak

## Why

当前 KOOM 上报的内存报告会在 `gcPaths` 中一并包含超过阈值的系统或业务大数组、大图记录（例如 `Primitive Array Size Over Threshold`、`Object Array Size Over Threshold`、`Bitmap Size Over Threshold`）。这类阈值告警大量混入「泄漏问题」列表和趋势中（如 Android 系统 ICU 静态缓存 `CollationRoot` 的 `int[]` 数组），造成显著噪音，干扰开发者聚焦真正的组件内存泄漏。需要在保留完整原始报告与「全部报告」可查能力的前提下，将泄漏问题统计口径收敛到明确的 `Activity Leak` 与 `Fragment Leak` 两类。

## What Changes

- **后端泄漏问题查询口径收敛**：
  - `GET /api/v1/apps/{appId}/memory-leaks/issues`、`GET /api/v1/apps/{appId}/memory-leaks/trend` 以及 `GET /api/v1/apps/{appId}/memory-leaks/issues/{signature}/reports`（含复用的只读 Agent/MCP 入口）在数据库查询和内存验证模式中固定仅匹配 `leakReason` 精确等于 `Activity Leak` 或 `Fragment Leak` 的路径。
  - 历史已入库报告与新上报报告均在查询时自动生效，无需修改 Android SDK、上报协议、入库校验或幂等摘要，也无需回刷存量数据。
- **全部报告与原始报告完整保留**：
  - `GET /api/v1/apps/{appId}/memory-leaks/reports` 与 `GET /api/v1/apps/{appId}/memory-leaks/reports/{eventId}` 保持全量可见，继续返回无引用链报告及含 `Bitmap`、`Primitive Array`、`Object Array` 等全部路径与原始 `report` JSON。
  - 将后端内部「全部报告列表」与「问题下同组报告列表」的路径匹配逻辑解耦，避免在「全部报告」页按 `signature` 或 `keyword` 搜索非 Activity/Fragment 路径时被误过滤。
- **前端展示与跳转闭环收敛**：
  - 「泄漏问题」页及「内存概述」页复用收敛后的问题与趋势接口，在页面说明中标明泄漏问题与趋势仅统计 `Activity Leak` 和 `Fragment Leak`，大对象及其他原始路径可在「全部报告」查看。
  - 独立报告详情页仍完整列出报告中的所有 `paths`，但仅对 `leakReason` 为 `Activity Leak` 或 `Fragment Leak` 的路径展示「查看问题详情」入口，对其他类型路径隐藏跳转并说明其不计入泄漏问题统计，避免跳入问题详情页出现空状态。

## Capabilities

### New Capabilities

（无）

### Modified Capabilities

- `memory-leak-reports-server`: 调整问题聚合、趋势统计与问题下同组报告的路径纳入口径为仅精确匹配 `Activity Leak` 与 `Fragment Leak`，同时明确全部报告列表与单份报告详情继续覆盖完整路径且不改动上报入库语义。
- `memory-leak-reports-frontend`: 调整泄漏问题展示口径说明与独立报告详情页中非 `Activity Leak` / `Fragment Leak` 路径的「查看问题详情」跳转边界，避免产生无效问题跳转。

## Impact

- **后端 (`backend/`)**：`memory` 模块的查询契约实现、ClickHouse SQL 构造、内存验证仓储与参考实现及对应单元/集成测试；`agentquery` 与 `mcp-server` 通过复用 `MemoryLeakQueries` 自动同步口径，无需修改路由或参数白名单。
- **前端 (`frontend/`)**：`MemoryLeakReportsView`、`MemoryOverviewView`、`MemoryReportContent`、`MemoryLeakIssueDetailView` 及相关工具/组件测试。
- **Android (`android/`)**：无代码变更；SDK 仍原样上传完整 KOOM 报告。
- **存储与协议**：无 ClickHouse / PostgreSQL 表结构迁移，无 HTTP 路由或新增查询参数。
